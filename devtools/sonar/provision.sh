#!/usr/bin/env bash
# Configures SonarQube for SeatLock CI through its Web API. Idempotent: every step checks what exists and only adds
# what is missing, so it is safe to run again; a re-run also rotates the CI token and the webhook secret.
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
#   - user jenkins-ci with only "Execute Analysis" + "Create Projects" (for those branch keys), and a USER token for
#     it (see the token step for why not a global analysis token);
#   - webhook "jenkins" -> http://jenkins:8080/sonarqube-webhook/ with a secret, for waitForQualityGate.
#
# Output: devtools/.secrets/sonar-token and devtools/.secrets/sonar-webhook-secret (git-ignored, mode 600).
# Put them into the Jenkins credentials `sonar-token` and `sonar-webhook-secret` (Secret text), then delete the files:
#   shred -u devtools/.secrets/sonar-token devtools/.secrets/sonar-webhook-secret
set -euo pipefail

SONAR_URL="${SONAR_URL:-http://localhost:9000}"
GATE="SeatLock way"
CI_USER="jenkins-ci"
TOKEN_PREFIX="jenkins-ci-"
TOKEN_NAME="${TOKEN_PREFIX}$(date +%Y%m%d-%H%M%S)"
WEBHOOK_NAME="jenkins"
WEBHOOK_URL="http://jenkins:8080/sonarqube-webhook/"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SECRETS="$ROOT/devtools/.secrets"
# The system Python (standard library only), never whatever python3 comes first on PATH (e.g. anaconda)
PY=/usr/bin/python3

die() { echo "ERROR: $*" >&2; exit 1; }
[[ -x "$PY" ]] || die "$PY not found (this script needs the system python3)"

# The secrets directory must be git-ignored before anything is written into it
mkdir -p "$SECRETS"
chmod 700 "$SECRETS"
git -C "$ROOT" check-ignore -q "$SECRETS/sonar-token" \
  || die "devtools/.secrets/ is not git-ignored; refusing to write tokens there"

umask 077
WORK="$(mktemp -d)"
cleanup() { rm -f "$WORK"/*; rmdir "$WORK"; }
trap cleanup EXIT

read -r -s -p "SonarQube admin password or admin token (squ_...): " SECRET; echo
[[ -n "$SECRET" ]] || die "empty value"
esc="${SECRET//\\/\\\\}"; esc="${esc//\"/\\\"}"
if [[ "$SECRET" == squ_* ]]; then
  printf 'header = "Authorization: Bearer %s"\n' "$esc" > "$WORK/curlrc"
else
  printf 'user = "admin:%s"\n' "$esc" > "$WORK/curlrc"
fi
unset SECRET esc

# api <METHOD> <path> [curl args...]
#   On HTTP < 400: prints the response body, returns 0.
#   On HTTP >= 400: prints "METHOD path -> HTTP n: <body>" to stderr, returns 1. The body is never parsed then.
# Always call it as `x="$(api ...)" || ...`, never piped into a parser.
api() {
  local method="$1" path="$2" code; shift 2
  code="$(curl -sS -K "$WORK/curlrc" -X "$method" -o "$WORK/out" -w '%{http_code}' "$@" "$SONAR_URL$path")" \
    || { echo "  ! $method $path -> no response from $SONAR_URL" >&2; return 1; }
  if (( code >= 400 )); then
    echo "  ! $method $path -> HTTP $code: $(head -c 300 "$WORK/out")" >&2
    return 1
  fi
  cat "$WORK/out"
}

# json <what> <python expression over `d`> : evaluates the expression on the JSON read from stdin and prints it.
# A body that is not the expected JSON ends the script with a clear message, never a traceback.
json() {
  "$PY" -I -c '
import json, sys
what, expr = sys.argv[1], sys.argv[2]
raw = sys.stdin.read()
try:
    d = json.loads(raw)
    result = eval(expr, {"__builtins__": {"any": any, "next": next, "len": len, "str": str}}, {"d": d})
except Exception as e:
    sys.stderr.write("ERROR: unexpected response for %s (%s): %s\n" % (what, type(e).__name__, raw[:300]))
    sys.exit(1)
if isinstance(result, bool):
    sys.exit(0 if result else 3)
if result is not None:
    sys.stdout.write(str(result))
' "$1" "$2"
}

echo "== Checking the admin login"
current="$(api GET /api/users/current)" || die "login failed (wrong password or token?)"
json "the current user" '"admin" in d.get("permissions", {}).get("global", [])' <<<"$current" \
  || die "this account is not a SonarQube administrator"
echo "  ok"

echo "== Quality gate '$GATE'"
if api GET /api/qualitygates/show --get --data-urlencode "name=$GATE" >/dev/null 2>&1; then
  echo "  exists"
else
  api POST /api/qualitygates/copy --data-urlencode "sourceName=Sonar way" --data-urlencode "name=$GATE" >/dev/null \
    || die "could not copy 'Sonar way'"
  echo "  created as a copy of 'Sonar way'"
fi
show="$(api GET /api/qualitygates/show --get --data-urlencode "name=$GATE")" || die "could not read the gate"
# Standard Experience vs Multi-Quality Rule mode use different rating metrics; follow whatever Sonar way uses
if json "the gate" 'any(c["metric"].startswith("new_software_quality_") for c in d["conditions"])' <<<"$show"; then
  metrics=(software_quality_reliability_rating software_quality_security_rating)
else
  metrics=(reliability_rating security_rating)
fi
for metric in "${metrics[@]}"; do
  if json "the gate" "any(c['metric'] == '$metric' for c in d['conditions'])" <<<"$show"; then
    echo "  condition on overall $metric exists"
  else
    # rating 1 = A; "greater than 1" = anything worse than A fails the gate
    api POST /api/qualitygates/create_condition --data-urlencode "gateName=$GATE" \
      --data-urlencode "metric=$metric" --data-urlencode "op=GT" --data-urlencode "error=1" >/dev/null \
      || die "could not add the condition on $metric"
    echo "  added: overall $metric must be A"
  fi
done
api POST /api/qualitygates/set_as_default --data-urlencode "name=$GATE" >/dev/null || die "could not set the default gate"
show="$(api GET /api/qualitygates/show --get --data-urlencode "name=$GATE")" || die "could not read the gate"
echo "  default gate. Conditions:"
json "the gate" '"\n".join("    - %s %s %s" % (c["metric"], c["op"], c["error"]) for c in d["conditions"])' <<<"$show" \
  || true
echo

echo "== Projects"
for key in seatlock-backend seatlock-frontend; do
  found="$(api GET /api/projects/search --get --data-urlencode "projects=$key")" || die "could not search projects"
  if json "the project search" 'len(d["components"]) > 0' <<<"$found"; then
    echo "  $key exists"
  else
    api POST /api/projects/create --data-urlencode "project=$key" --data-urlencode "name=SeatLock ${key#seatlock-}" \
      --data-urlencode "mainBranch=main" >/dev/null || die "could not create $key"
    echo "  created $key"
  fi
done

echo "== CI user '$CI_USER'"
users="$(api GET /api/v2/users-management/users --get --data-urlencode "q=$CI_USER")" || die "could not search users"
if json "the user search" "any(u['login'] == '$CI_USER' for u in d['users'])" <<<"$users"; then
  echo "  exists"
else
  # A random password nobody needs (the account only ever uses its token); generated and dropped in this process
  PW="$(openssl rand -base64 33)" "$PY" -I -c '
import json, os, sys
print(json.dumps({"login": sys.argv[1], "name": "Jenkins CI", "password": os.environ["PW"], "local": True}))' \
    "$CI_USER" > "$WORK/user.json"
  api POST /api/v2/users-management/users -H 'Content-Type: application/json' --data-binary "@$WORK/user.json" \
    >/dev/null || die "could not create $CI_USER"
  rm -f "$WORK/user.json"
  echo "  created"
fi
# Granting a permission the user already has is normally a no-op; if SonarQube ever refuses it, accept the refusal
# only when the permission is really there
for perm in scan provisioning; do
  if ! api POST /api/permissions/add_user --data-urlencode "login=$CI_USER" --data-urlencode "permission=$perm" \
      >/dev/null 2>"$WORK/err"; then
    holders="$(api GET /api/permissions/users --get --data-urlencode "permission=$perm" \
      --data-urlencode "q=$CI_USER")" || { cat "$WORK/err" >&2; die "could not grant $perm to $CI_USER"; }
    json "the permission list" "any(u['login'] == '$CI_USER' for u in d['users'])" <<<"$holders" \
      || { cat "$WORK/err" >&2; die "could not grant $perm to $CI_USER"; }
  fi
done
echo "  global permissions: Execute Analysis (scan), Create Projects (provisioning)"

# Token: a USER token of jenkins-ci, generated by the admin.
# Why not a GLOBAL_ANALYSIS_TOKEN: SonarQube only lets a user create that type for himself ("A Global Analysis Token
# cannot be generated for another user"), so the script would have to log in AS jenkins-ci, i.e. know and keep its
# password: one more secret. A user token carries exactly the user's permissions, and jenkins-ci only has Execute
# Analysis + Create Projects, so its scope is the same, and the admin can rotate it without that password.
echo "== Token for Jenkins (user token of $CI_USER)"
tokens="$(api GET /api/user_tokens/search --get --data-urlencode "login=$CI_USER")" || die "could not list tokens"
old="$(json "the token list" "'\n'.join(t['name'] for t in d['userTokens'] if t['name'].startswith('$TOKEN_PREFIX'))" <<<"$tokens")" \
  || die "could not read the token list"
while IFS= read -r name; do
  [[ -n "$name" ]] || continue
  api POST /api/user_tokens/revoke --data-urlencode "login=$CI_USER" --data-urlencode "name=$name" >/dev/null \
    || die "could not revoke the old token $name"
  echo "  revoked old token $name"
done <<<"$old"
generated="$(api POST /api/user_tokens/generate --data-urlencode "login=$CI_USER" --data-urlencode "name=$TOKEN_NAME" \
  --data-urlencode "type=USER_TOKEN")" || die "could not generate the token"
json "the new token" 'd["token"]' <<<"$generated" > "$SECRETS/sonar-token" || die "no token in the response"
unset generated
[[ -s "$SECRETS/sonar-token" ]] || die "the token file is empty"
chmod 600 "$SECRETS/sonar-token"
echo "  $TOKEN_NAME written to devtools/.secrets/sonar-token -> Jenkins credential 'sonar-token' (Secret text)"

echo "== Webhook '$WEBHOOK_NAME' -> $WEBHOOK_URL"
openssl rand -hex 32 | tr -d '\n' > "$SECRETS/sonar-webhook-secret"
chmod 600 "$SECRETS/sonar-webhook-secret"
hooks="$(api GET /api/webhooks/list)" || die "could not list webhooks"
key="$(json "the webhook list" "next((w['key'] for w in d['webhooks'] if w['name'] == '$WEBHOOK_NAME'), '')" <<<"$hooks")" \
  || die "could not read the webhook list"
if [[ -n "$key" ]]; then
  api POST /api/webhooks/update --data-urlencode "webhook=$key" --data-urlencode "name=$WEBHOOK_NAME" \
    --data-urlencode "url=$WEBHOOK_URL" --data-urlencode "secret@$SECRETS/sonar-webhook-secret" >/dev/null \
    || die "could not update the webhook"
  echo "  updated (new secret)"
else
  api POST /api/webhooks/create --data-urlencode "name=$WEBHOOK_NAME" --data-urlencode "url=$WEBHOOK_URL" \
    --data-urlencode "secret@$SECRETS/sonar-webhook-secret" >/dev/null || die "could not create the webhook"
  echo "  created"
fi
echo "  secret written to devtools/.secrets/sonar-webhook-secret -> Jenkins credential 'sonar-webhook-secret' (Secret text)"

echo
echo "Done. Paste both files into Jenkins (scripts/ci-bootstrap.md), then:"
echo "  shred -u devtools/.secrets/sonar-token devtools/.secrets/sonar-webhook-secret"
