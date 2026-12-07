#!/usr/bin/env bash
# Read-only: does SonarQube's webhook allow-list still match the dev tools' Docker network? (P15 F14)
#
# SonarQube refuses webhooks to private addresses unless they are allowed (sonar.validateWebhooks.allowedAddresses,
# set to the seatlock-devtools subnet by devtools/sonar/provision.sh). If the network gets another subnet (it is
# pinned in devtools/docker-compose.yml since F14, but a network created elsewhere or by hand would not be), the
# webhook to Jenkins is refused, every quality gate wait times out after 10 minutes and the build is ABORTED.
#
# Reads the setting straight from SonarQube's database over the container's local socket: no token needed.
# Prints one line; exit 0 = match (or the dev tools are not running), 1 = mismatch.
set -uo pipefail
NETWORK="${DEVTOOLS_NETWORK:-seatlock-devtools}"
DB_CONTAINER="${SONAR_DB_CONTAINER:-seatlock-devtools-sonar-db-1}"

subnet="$(docker network inspect "$NETWORK" --format '{{range .IPAM.Config}}{{.Subnet}} {{end}}' 2>/dev/null \
    | tr ' ' '\n' | grep -E '^[0-9.]+/[0-9]+$' | head -1)"
allowed="$(docker exec "$DB_CONTAINER" sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc \
    "SELECT text_value FROM properties WHERE prop_key = '"'"'sonar.validateWebhooks.allowedAddresses'"'"'"' 2>/dev/null)"
if [[ -z "$subnet" || -z "$(docker ps -q --filter "name=^${DB_CONTAINER}$")" ]]; then
    echo "sonar webhook: not checked (dev tools not running)"
    exit 0
fi
if [[ "$allowed" == "$subnet" ]]; then
    echo "sonar webhook: allow-list ${allowed} matches ${NETWORK}"
else
    printf '\033[1;31msonar webhook: allow-list "%s" does NOT match %s (%s): quality gates will time out. Run devtools/sonar/provision.sh\033[0m\n' \
        "${allowed:-unset}" "$NETWORK" "$subnet"
    exit 1
fi
