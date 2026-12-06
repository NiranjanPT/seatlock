#!/usr/bin/env bash
# Configures Nexus for SeatLock CI through its REST API. Idempotent: safe to run again after any change.
#
#   devtools/nexus/provision.sh          (Nexus must be up: make devtools-up)
#
# It asks for three passwords (never echoed, never written to disk, never on a command line):
#   - the Nexus admin password (the one you set when Nexus was first set up),
#   - the password for `seatlock-ci`   (Jenkins pushes and deploys with it: Jenkins credential `nexus-deploy`),
#   - the password for `seatlock-pull` (read-only Docker pulls: the Kubernetes pull secret in P14).
# An existing user's password is changed to the one you enter, so re-running also rotates it.
#
# What it sets up (and why):
#   - realm "Docker Bearer Token": `docker login` against the Docker connector needs it;
#   - Maven: maven-central (proxy of Maven Central), maven-releases (hosted, deploy once), maven-snapshots (hosted),
#     maven-public (group of all three: the one URL CI resolves everything through);
#   - Docker: seatlock-docker (hosted) with its own HTTP connector on port 8092 (published on 127.0.0.1 only),
#     authentication required for pulls too;
#   - roles + users: seatlock-deployer -> seatlock-ci (Maven deploy + Docker push), seatlock-puller -> seatlock-pull
#     (Docker read only). Jenkins never uses the admin account;
#   - housekeeping tasks (Community Edition has no cleanup policies; disk on this laptop is tight): remove old
#     snapshots daily, Docker garbage collection daily, compact the blob store weekly.
set -euo pipefail

NEXUS_URL="${NEXUS_URL:-http://localhost:8091}"
API="$NEXUS_URL/service/rest/v1"
DOCKER_PORT=8092
# The system Python (standard library only), never whatever python3 comes first on PATH (e.g. anaconda)
PY=/usr/bin/python3
[[ -x "$PY" ]] || { echo "$PY not found (this script needs the system python3)" >&2; exit 1; }

# ---- secrets: kept in a private temp dir for this run only (curl reads them from files, never from argv)
umask 077
WORK="$(mktemp -d)"
cleanup() { rm -f "$WORK"/*; rmdir "$WORK"; }
trap cleanup EXIT

read_secret() { # read_secret <prompt> <var>
  local value
  read -r -s -p "$1: " value; echo
  [[ -n "$value" ]] || { echo "empty value, aborting" >&2; exit 1; }
  printf -v "$2" '%s' "$value"
}

read_secret "Nexus admin password" ADMIN_PW
read_secret "New password for seatlock-ci (Jenkins credential nexus-deploy)" CI_PW
read_secret "New password for seatlock-pull (Kubernetes pull secret, P14)" PULL_PW
# curl config file syntax: backslashes and double quotes inside a quoted value must be escaped
esc="${ADMIN_PW//\\/\\\\}"; esc="${esc//\"/\\\"}"
printf 'user = "admin:%s"\n' "$esc" > "$WORK/curlrc"
unset ADMIN_PW esc

# api <METHOD> <path> [json-body]   -> prints the body; returns non-zero on HTTP >= 400
api() {
  local method="$1" path="$2" body="${3:-}" code
  local args=(-sS -K "$WORK/curlrc" -X "$method" -o "$WORK/out" -w '%{http_code}' -H 'Accept: application/json')
  if [[ -n "$body" ]]; then
    printf '%s' "$body" > "$WORK/body"
    args+=(-H 'Content-Type: application/json' --data-binary "@$WORK/body")
  fi
  code="$(curl "${args[@]}" "$API$path")"
  rm -f "$WORK/body"
  if (( code >= 400 )); then
    echo "  ! $method $path -> HTTP $code: $(head -c 300 "$WORK/out")" >&2
    return 1
  fi
  cat "$WORK/out"
}
exists() { api GET "$1" >/dev/null 2>&1; }
json() { "$PY" -I -c 'import json,sys; print(json.dumps(json.loads(sys.argv[1])))' "$1"; }

echo "== Checking the admin login"
api GET /status/check >/dev/null || { echo "admin login failed (wrong password?)" >&2; exit 1; }
echo "  ok"

echo "== Realms"
active="$(api GET /security/realms/active)"
realms="$("$PY" -I -c '
import json,sys
r=json.loads(sys.argv[1])
for x in ["NexusAuthenticatingRealm","DockerToken"]:
    if x not in r: r.append(x)
print(json.dumps(r))' "$active")"
api PUT /security/realms/active "$realms" >/dev/null
echo "  active: $realms"

# upsert_repo <format> <type> <name> <json>
upsert_repo() {
  if exists "/repositories/$1/$2/$3"; then
    api PUT "/repositories/$1/$2/$3" "$4" >/dev/null && echo "  updated $3 ($1 $2)"
  else
    api POST "/repositories/$1/$2" "$4" >/dev/null && echo "  created $3 ($1 $2)"
  fi
}

echo "== Repositories"
upsert_repo maven proxy maven-central "$(json '{
  "name": "maven-central", "online": true,
  "storage": {"blobStoreName": "default", "strictContentTypeValidation": true},
  "proxy": {"remoteUrl": "https://repo1.maven.org/maven2/", "contentMaxAge": -1, "metadataMaxAge": 1440},
  "negativeCache": {"enabled": true, "timeToLive": 1440},
  "httpClient": {"blocked": false, "autoBlock": true},
  "maven": {"versionPolicy": "RELEASE", "layoutPolicy": "STRICT", "contentDisposition": "INLINE"}}')"
upsert_repo maven hosted maven-releases "$(json '{
  "name": "maven-releases", "online": true,
  "storage": {"blobStoreName": "default", "strictContentTypeValidation": true, "writePolicy": "ALLOW_ONCE"},
  "maven": {"versionPolicy": "RELEASE", "layoutPolicy": "STRICT", "contentDisposition": "INLINE"}}')"
upsert_repo maven hosted maven-snapshots "$(json '{
  "name": "maven-snapshots", "online": true,
  "storage": {"blobStoreName": "default", "strictContentTypeValidation": true, "writePolicy": "ALLOW"},
  "maven": {"versionPolicy": "SNAPSHOT", "layoutPolicy": "STRICT", "contentDisposition": "INLINE"}}')"
upsert_repo maven group maven-public "$(json '{
  "name": "maven-public", "online": true,
  "storage": {"blobStoreName": "default", "strictContentTypeValidation": true},
  "group": {"memberNames": ["maven-releases", "maven-snapshots", "maven-central"]}}')"
upsert_repo docker hosted seatlock-docker "$(json '{
  "name": "seatlock-docker", "online": true,
  "storage": {"blobStoreName": "default", "strictContentTypeValidation": true, "writePolicy": "ALLOW"},
  "docker": {"v1Enabled": false, "forceBasicAuth": true, "httpPort": '"$DOCKER_PORT"'}}')"

# upsert_role <id> <description> <privilege>...
upsert_role() {
  local id="$1" desc="$2"; shift 2
  local body
  body="$("$PY" -I -c '
import json,sys
print(json.dumps({"id":sys.argv[1],"name":sys.argv[1],"description":sys.argv[2],"privileges":sys.argv[3:],"roles":[]}))' \
    "$id" "$desc" "$@")"
  if exists "/security/roles/$id"; then
    api PUT "/security/roles/$id" "$body" >/dev/null && echo "  updated role $id"
  else
    api POST /security/roles "$body" >/dev/null && echo "  created role $id"
  fi
}

echo "== Roles"
upsert_role seatlock-deployer "SeatLock CI: deploy Maven artifacts, push Docker images (no delete, no admin)" \
  nx-repository-view-maven2-maven-public-read nx-repository-view-maven2-maven-public-browse \
  nx-repository-view-maven2-maven-snapshots-add nx-repository-view-maven2-maven-snapshots-edit \
  nx-repository-view-maven2-maven-snapshots-read nx-repository-view-maven2-maven-snapshots-browse \
  nx-repository-view-maven2-maven-releases-add nx-repository-view-maven2-maven-releases-edit \
  nx-repository-view-maven2-maven-releases-read nx-repository-view-maven2-maven-releases-browse \
  nx-repository-view-docker-seatlock-docker-add nx-repository-view-docker-seatlock-docker-edit \
  nx-repository-view-docker-seatlock-docker-read nx-repository-view-docker-seatlock-docker-browse
upsert_role seatlock-puller "SeatLock deployments: pull Docker images only" \
  nx-repository-view-docker-seatlock-docker-read nx-repository-view-docker-seatlock-docker-browse

# upsert_user <id> <first> <last> <role> <password>
upsert_user() {
  local id="$1" first="$2" last="$3" role="$4" pw="$5" users body
  users="$(api GET "/security/users?userId=$id")"
  if "$PY" -I -c 'import json,sys; sys.exit(0 if any(u["userId"]==sys.argv[2] for u in json.loads(sys.argv[1])) else 1)' "$users" "$id"; then
    body="$("$PY" -I -c '
import json,sys
u=[x for x in json.loads(sys.argv[1]) if x["userId"]==sys.argv[2]][0]
u["roles"]=[sys.argv[3]]; u["status"]="active"
print(json.dumps(u))' "$users" "$id" "$role")"
    api PUT "/security/users/$id" "$body" >/dev/null
    # change-password takes the new password as a text/plain body (from a private file, never on argv)
    printf '%s' "$pw" > "$WORK/pw"
    curl -fsS -K "$WORK/curlrc" -X PUT -H 'Content-Type: text/plain' --data-binary "@$WORK/pw" \
      "$API/security/users/$id/change-password" >/dev/null
    rm -f "$WORK/pw"
    echo "  updated user $id (role $role, password set)"
  else
    body="$(PW="$pw" "$PY" -I -c '
import json,os,sys
print(json.dumps({"userId":sys.argv[1],"firstName":sys.argv[2],"lastName":sys.argv[3],
  "emailAddress":sys.argv[1]+"@seatlock.invalid","password":os.environ["PW"],"status":"active","roles":[sys.argv[4]]}))' \
      "$id" "$first" "$last" "$role")"
    api POST /security/users "$body" >/dev/null && echo "  created user $id (role $role)"
  fi
}

echo "== Users"
upsert_user seatlock-ci SeatLock CI seatlock-deployer "$CI_PW"
upsert_user seatlock-pull SeatLock Pull seatlock-puller "$PULL_PW"
unset CI_PW PULL_PW

# upsert_task <name> <type> <cron> <properties-json>
upsert_task() {
  local name="$1" type="$2" cron="$3" props="$4" tasks id body
  tasks="$(api GET "/tasks?type=$type")"
  id="$("$PY" -I -c '
import json,sys
items=json.loads(sys.argv[1]).get("items",[])
print(next((t["id"] for t in items if t["name"]==sys.argv[2]),""))' "$tasks" "$name")"
  body="$("$PY" -I -c '
import json,sys
print(json.dumps({"type":sys.argv[2],"name":sys.argv[1],"enabled":True,"notificationCondition":"FAILURE",
  "frequency":{"schedule":"cron","cronExpression":sys.argv[3]},"properties":json.loads(sys.argv[4])}))' \
    "$name" "$type" "$cron" "$props")"
  if [[ -n "$id" ]]; then
    api PUT "/tasks/$id" "$("$PY" -I -c 'import json,sys; b=json.loads(sys.argv[1]); b.pop("type"); print(json.dumps(b))' "$body")" \
      >/dev/null && echo "  updated task '$name'"
  else
    api POST /tasks "$body" >/dev/null && echo "  created task '$name'"
  fi
}

echo "== Housekeeping tasks"
# Keep at least 2 snapshots per artifact version; remove older ones after 7 days, and all of a version once released
upsert_task "SeatLock: remove old snapshots" repository.maven.remove-snapshots "0 0 2 * * ?" \
  '{"repositoryName":"maven-snapshots","minimumRetained":"2","snapshotRetentionDays":"7","removeIfReleased":"true","gracePeriodInDays":"7"}'
# Docker layers no longer referenced by any image (deployOffset: leave anything younger than 24 h alone)
upsert_task "SeatLock: docker garbage collection" repository.docker.gc "0 30 2 * * ?" \
  '{"repositoryName":"seatlock-docker","deployOffset":"24"}'
# Deleted components only free disk space once the blob store is compacted
upsert_task "SeatLock: compact blob store" blobstore.compact "0 0 3 ? * SUN" \
  '{"blobstoreName":"default"}'

echo
echo "Done. Next (scripts/ci-bootstrap.md): in Jenkins, create/update the credential 'nexus-deploy'"
echo "(Username with password: seatlock-ci / the password you just entered)."
