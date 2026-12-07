#!/usr/bin/env bash
# `make status`: everything SeatLock runs on this machine, in five groups.
#   1. infra containers (docker-compose.yml) with their health
#   2. app containers (docker-compose.app.yml) with their health, if any exist
#   3. the local JVMs started by `make run` (scripts/run-local.sh)
#   4. the dev tools (devtools/docker-compose.yml: Jenkins, SonarQube, Nexus) with their health
#   5. Kubernetes (minikube, ArgoCD, the seatlock-dev pods; scripts/k8s-status.sh)
#   6. Monitoring (kube-prometheus-stack, Loki, Alloy; scripts/monitoring-status.sh)
# A red line comes first while ArgoCD self-heal is paused for a drill (scripts/argocd-maintenance.sh).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

if [[ "$(minikube status --format '{{.APIServer}}' 2>/dev/null)" == Running ]]; then
  scripts/argocd-maintenance.sh state --banner
fi

COMPOSE=(docker compose -f docker-compose.yml -f docker-compose.app.yml)
DEVTOOLS_COMPOSE=(docker compose -f devtools/docker-compose.yml)
INFRA=(postgres redis kafka kafka-ui mailpit minio)
APP=(gateway auth-service catalog-service booking-service notification-service web)
DEVTOOLS=(jenkins sonarqube sonar-db nexus)

# One line per service: name, state and health (e.g. "running (healthy)"), and the published port if any
# show <compose-array-name> <service>...
show() {
  local -n compose="$1"; shift
  local found=0 svc line
  for svc in "$@"; do
    line="$("${compose[@]}" ps -a --format '{{.State}}|{{.Health}}|{{.Ports}}' "$svc" 2>/dev/null | head -1 || true)"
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
show COMPOSE "${INFRA[@]}"
echo
echo "App containers (docker-compose.app.yml)"
show COMPOSE "${APP[@]}"
echo
echo "Local JVMs (make run)"
scripts/run-local.sh status
echo
echo "Dev tools (devtools/docker-compose.yml)"
show DEVTOOLS_COMPOSE "${DEVTOOLS[@]}"
# Service names on the network (P16: lost once after a network recreate; make devtools-up repairs them)
printf '  %s\n' "$(scripts/devtools-network-check.sh)"
echo
echo "Kubernetes (minikube, ArgoCD: make k8s-status)"
scripts/k8s-status.sh --brief
echo
echo "Monitoring (Prometheus, Alertmanager, Grafana, Loki: make monitoring-status)"
scripts/monitoring-status.sh --brief
