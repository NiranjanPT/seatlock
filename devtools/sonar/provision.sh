#!/usr/bin/env bash
# Configures SonarQube for SeatLock CI through its Web API. Idempotent: safe to run again (it also rotates the CI
# token and the webhook secret).
#
#   devtools/sonar/provision.sh          (SonarQube must be up: make devtools-up)
#
# Before the first run: log in at http://localhost:9000 as admin/admin; SonarQube forces a new password.
# The script asks for the admin password, or an admin user token (squ_...). Nothing is echoed or put on a command line.
#
# What it sets up (and why):
#   - quality gate "SeatLock way", the default for every project: a copy of the built-in "Sonar way" (new code:
#     coverage >= 80 %, duplicated lines <= 3 %, reliability/security/maintainability rating A, hotspots reviewed) plus
#     two conditions on OVERALL code: reliability rating A and security rating A (0 bugs, 0 vulnerabilities).
#     The overall conditions also hold on a project's first analysis, when SonarQube ignores the new-code ones;
#   - projects seatlock-backend (Maven scanner) and seatlock-frontend (sonar-scanner CLI). Community Edition analyses
#     one branch per project, so CI sends other branches to their own throwaway keys (seatlock-backend-<branch>);
#   - user jenkins-ci with "Execute Analysis" + "Create Projects" (for those branch keys) and a global analysis token;
#   - webhook "jenkins" -> http://jenkins:8080/sonarqube-webhook/ with a secret, for waitForQualityGate.
#
# Output: devtools/.secrets/sonar-token and devtools/.secrets/sonar-webhook-secret (git-ignored, mode 600).
# Put them into the Jenkins credentials `sonar-token` and `sonar-webhook-secret` (Secret text), then delete the files:
#   shred -u devtools/.secrets/sonar-token devtools/.secrets/sonar-webhook-secret
set -euo pipefail

SONAR_URL="${SONAR_URL:-http://localhost:9000}"
GATE="SeatLock way"
CI_USER="jenkins-ci"
WEBHOOK_URL="http://jenkins:8080/sonarqube-webhook/"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SECRETS="$ROOT/devtools/.secrets"

umask 077
WORK="$(mktemp -d)"
cleanup() { rm -f "$WORK"/*; rmdir "$WORK"; }
trap cleanup EXIT

read -r -s -p "SonarQube admin password or admin token (squ_...): " SECRET; echo
[[ -n "$SECRET" ]] || { echo "empty value, aborting" >&2; exit 1; }
esc="${SECRET//\\/\\\\}"; esc="${esc//\"/\\\"}"
if [[ "$SECRET" == squ_* ]]; then
  printf 'header = "Authorization: Bearer %s"\n' "$esc" > "$WORK/curlrc"
else
  printf 'user = "admin:%s"\n' "$esc" > "$WORK/curlrc"
fi
unset SECRET esc

# api <METHOD> <path> [curl data args...]   -> prints the body; non-zero on HTTP >= 400
api() {
  local method="$1" path="$2" code; shift 2
  code="$(curl -sS -K "$WORK/curlrc" -X "$method" -o "$WORK/out" -w '%{http_code}' "$@" "$SONAR_URL$path")"
  if (( code >= 400 )); then
    echo "  ! $method $path -> HTTP $code: $(head -c 300 "$WORK/out")" >&2
    return 1
  fi
  cat "$WORK/out"
}
py() { python3 -I -c "$@"; }

echo "== Checking the admin login"
current="$(api GET /api/users/current)" || { echo "login failed" >&2; exit 1; }
py 'import json,sys; u=json.loads(sys.argv[1]); sys.exit(0 if "admin" in u.get("permissions",{}).get("global",[]) else 1)' "$current" \
  || { echo "this account is not a SonarQube administrator" >&2; exit 1; }
echo "  ok"

echo "== Quality gate '$GATE'"
if api GET /api/qualitygates/show --get --data-urlencode "name=$GATE" >/dev/null 2>&1; then
  echo "  exists"
else
  api POST /api/qualitygates/copy --data-urlencode "sourceName=Sonar way" --data-urlencode "name=$GATE" >/dev/null
  echo "  created as a copy of 'Sonar way'"
fi
show="$(api GET /api/qualitygates/show --get --data-urlencode "name=$GATE")"
# Standard Experience vs Multi-Quality Rule mode use different rating metrics; follow whatever Sonar way uses
read -r rel_metric sec_metric < <(py '
import json,sys
conds=json.loads(sys.argv[1])["conditions"]
mqr=any(c["metric"].startswith("new_software_quality_") for c in conds)
print("software_quality_reliability_rating software_quality_security_rating" if mqr else "reliability_rating security_rating")' "$show")
for metric in "$rel_metric" "$sec_metric"; do
  if py 'import json,sys; sys.exit(0 if any(c["metric"]==sys.argv[2] for c in json.loads(sys.argv[1])["conditions"]) else 1)' "$show" "$metric"; then
    echo "  condition on overall $metric exists"
  else
    # rating 1 = A; "greater than 1" = anything worse than A fails the gate
    api POST /api/qualitygates/create_condition --data-urlencode "gateName=$GATE" \
      --data-urlencode "metric=$metric" --data-urlencode "op=GT" --data-urlencode "error=1" >/dev/null
    echo "  added: overall $metric must be A"
  fi
done
api POST /api/qualitygates/set_as_default --data-urlencode "name=$GATE" >/dev/null
echo "  set as default. Conditions:"
api GET /api/qualitygates/show --get --data-urlencode "name=$GATE" \
  | py 'import json,sys; [print("    -", c["metric"], c["op"], c["error"]) for c in json.load(sys.stdin)["conditions"]]'

echo "== Projects"
for key in seatlock-backend seatlock-frontend; do
  found="$(api GET /api/projects/search --get --data-urlencode "projects=$key")"
  if py 'import json,sys; sys.exit(0 if json.loads(sys.argv[1])["components"] else 1)' "$found"; then
    echo "  $key exists"
  else
    name="SeatLock ${key#seatlock-}"
    api POST /api/projects/create --data-urlencode "project=$key" --data-urlencode "name=$name" \
      --data-urlencode "mainBranch=main" >/dev/null
    echo "  created $key"
  fi
done

echo "== CI user '$CI_USER'"
users="$(api GET /api/v2/users-management/users --get --data-urlencode "q=$CI_USER")"
if py 'import json,sys; sys.exit(0 if any(u["login"]==sys.argv[2] for u in json.loads(sys.argv[1])["users"]) else 1)' "$users" "$CI_USER"; then
  echo "  exists"
else
  # A random password nobody needs (the account only ever uses its token); generated and dropped in this process
  PW="$(openssl rand -base64 33)" py '
import json,os,sys
print(json.dumps({"login":sys.argv[1],"name":"Jenkins CI","password":os.environ["PW"],"local":True}))' "$CI_USER" > "$WORK/user.json"
  api POST /api/v2/users-management/users -H 'Content-Type: application/json' --data-binary "@$WORK/user.json" >/dev/null
  rm -f "$WORK/user.json"
  echo "  created"
fi
for perm in scan provisioning; do
  api POST /api/permissions/add_user --data-urlencode "login=$CI_USER" --data-urlencode "permission=$perm" >/dev/null
done
echo "  global permissions: Execute Analysis (scan), Create Projects (provisioning)"

mkdir -p "$SECRETS"; chmod 700 "$SECRETS"

echo "== Token for Jenkins (global analysis token of $CI_USER)"
api POST /api/user_tokens/revoke --data-urlencode "login=$CI_USER" --data-urlencode "name=jenkins" >/dev/null 2>&1 || true
api POST /api/user_tokens/generate --data-urlencode "login=$CI_USER" --data-urlencode "name=jenkins" \
  --data-urlencode "type=GLOBAL_ANALYSIS_TOKEN" \
  | py 'import json,sys; sys.stdout.write(json.load(sys.stdin)["token"])' > "$SECRETS/sonar-token"
echo "  written to devtools/.secrets/sonar-token -> Jenkins credential 'sonar-token' (Secret text)"

echo "== Webhook 'jenkins' -> $WEBHOOK_URL"
openssl rand -hex 32 | tr -d '\n' > "$SECRETS/sonar-webhook-secret"
hooks="$(api GET /api/webhooks/list)"
key="$(py 'import json,sys; print(next((w["key"] for w in json.loads(sys.argv[1])["webhooks"] if w["name"]=="jenkins"),""))' "$hooks")"
if [[ -n "$key" ]]; then
  api POST /api/webhooks/update --data-urlencode "webhook=$key" --data-urlencode "name=jenkins" \
    --data-urlencode "url=$WEBHOOK_URL" --data-urlencode "secret@$SECRETS/sonar-webhook-secret" >/dev/null
  echo "  updated (new secret)"
else
  api POST /api/webhooks/create --data-urlencode "name=jenkins" --data-urlencode "url=$WEBHOOK_URL" \
    --data-urlencode "secret@$SECRETS/sonar-webhook-secret" >/dev/null
  echo "  created"
fi
echo "  secret written to devtools/.secrets/sonar-webhook-secret -> Jenkins credential 'sonar-webhook-secret' (Secret text)"

echo
echo "Done. Paste both files into Jenkins (scripts/ci-bootstrap.md), then:"
echo "  shred -u devtools/.secrets/sonar-token devtools/.secrets/sonar-webhook-secret"
