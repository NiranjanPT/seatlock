#!/usr/bin/env bash
# `make status`: everything SeatLock runs on this machine, in three groups.
#   1. infra containers (docker-compose.yml) with their health
#   2. app containers (docker-compose.app.yml) with their health, if any exist
#   3. the local JVMs started by `make run` (scripts/run-local.sh)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

COMPOSE=(docker compose -f docker-compose.yml -f docker-compose.app.yml)
INFRA=(postgres redis kafka kafka-ui mailpit minio)
APP=(gateway auth-service catalog-service booking-service notification-service web)

# One line per service: name, state and health (e.g. "running (healthy)"), and the published port if any
show() {
  local found=0 svc line
  for svc in "$@"; do
    line="$("${COMPOSE[@]}" ps -a --format '{{.State}}|{{.Health}}|{{.Ports}}' "$svc" 2>/dev/null | head -1 || true)"
    if [[ -z "$line" ]]; then
      continue
    fi
    found=1
    IFS='|' read -r state health ports <<<"$line"
    printf '  %-22s %-10s %-10s %s\n' "$svc" "$state" "${health:--}" "$ports"
  done
  [[ $found == 1 ]] || echo "  (none)"
}

echo "Infra containers (docker-compose.yml)"
show "${INFRA[@]}"
echo
echo "App containers (docker-compose.app.yml)"
show "${APP[@]}"
echo
echo "Local JVMs (make run)"
scripts/run-local.sh status
