#!/usr/bin/env bash
# Do the dev tools still find each other by name? (P16, 7 Dec 2026)
#
# Jenkins' build agents reach Nexus as `nexus`, SonarQube reaches its database as `sonar-db` and sends its webhook to
# `jenkins`: compose service names, which Docker's embedded DNS answers only for containers attached to the network
# WITH that alias. On 7 Dec the seatlock-devtools network was recreated and three containers were re-attached without
# their aliases (only container name and id): `sonar-db` stopped resolving, SonarQube crash-looped 182 times, and
# every agent would have failed on `nexus`. Compose itself always sets the alias, but nothing re-checked it.
#
#   scripts/devtools-network-check.sh          read-only: one line, exit 1 if a service name is missing (make status)
#   scripts/devtools-network-check.sh --fix    re-attach such a container with its alias, same IP, no restart
#                                              (make devtools-up runs this after `up --wait`)
set -uo pipefail
NETWORK="${DEVTOOLS_NETWORK:-seatlock-devtools}"
PROJECT="${DEVTOOLS_PROJECT:-seatlock-devtools}"
SERVICES=(jenkins nexus sonar-db sonarqube)
fix=false
[[ "${1:-}" == "--fix" ]] && fix=true

if ! docker network inspect "$NETWORK" >/dev/null 2>&1; then
    echo "devtools network: not checked ($NETWORK does not exist)"
    exit 0
fi

missing=()
for svc in "${SERVICES[@]}"; do
    c="${PROJECT}-${svc}-1"
    [[ -n "$(docker ps -q --filter "name=^${c}$")" ]] || continue
    names="$(docker inspect "$c" --format "{{with index .NetworkSettings.Networks \"$NETWORK\"}}{{range .DNSNames}}{{.}} {{end}}{{end}}")"
    if [[ " $names " == *" $svc "* ]]; then
        continue
    fi
    if $fix; then
        ip="$(docker inspect "$c" --format "{{with index .NetworkSettings.Networks \"$NETWORK\"}}{{.IPAddress}}{{end}}")"
        ipArgs=()
        [[ -n "$ip" ]] && ipArgs=(--ip "$ip")
        docker network disconnect "$NETWORK" "$c" >/dev/null 2>&1 || true
        if docker network connect "${ipArgs[@]}" --alias "$svc" --alias "$c" "$NETWORK" "$c"; then
            echo "devtools network: re-attached $c with its service name '$svc'${ip:+ (IP $ip kept)}"
        else
            missing+=("$svc")
        fi
    else
        missing+=("$svc")
    fi
done

if ((${#missing[@]})); then
    printf '\033[1;31mdevtools network: %s not resolvable on %s: run make devtools-up (or %s --fix)\033[0m\n' \
        "${missing[*]}" "$NETWORK" "$0"
    exit 1
fi
echo "devtools network: ${SERVICES[*]} resolve on $NETWORK"
