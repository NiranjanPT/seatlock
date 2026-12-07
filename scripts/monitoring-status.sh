#!/usr/bin/env bash
# `make monitoring-status` (and the "Monitoring" group of `make status`): the monitoring stack at a glance. Read-only
# and quiet when the cluster is down.
#   ArgoCD apps monitoring/loki/alloy, pods (ready, restarts, memory), Prometheus targets (up/total, the down ones),
#   firing alerts, Loki (ready, lines received in the last 5 min), the Slack notification counters, the Grafana URL.
#   --brief: one line per item, no lists.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROFILE="${MINIKUBE_PROFILE:-minikube}"
MON_NS="${MONITORING_NAMESPACE:-monitoring}"
BRIEF="${1:-}"
PROM="/api/v1/namespaces/${MON_NS}/services/http:prometheus-operated:9090/proxy"
AM="/api/v1/namespaces/${MON_NS}/services/http:alertmanager-operated:9093/proxy"
LOKI="/api/v1/namespaces/${MON_NS}/services/http:loki:3100/proxy"

line() { printf '  %-22s %s\n' "$1" "$2"; }
raw() { kubectl get --request-timeout=10s --raw "$1" 2>/dev/null; }

host_state=$(minikube -p "$PROFILE" status --format '{{.Host}}/{{.APIServer}}' 2>/dev/null || true)
if [[ "$host_state" != "Running/Running" ]]; then
    line "monitoring" "cluster not running (make k8s-up)"
    exit 0
fi
"$ROOT/scripts/argocd-maintenance.sh" state --banner
if ! kubectl get namespace "$MON_NS" >/dev/null 2>&1; then
    line "monitoring" "not installed (seatlock-gitops argocd/apps/monitoring.yaml; secrets: make monitoring-secrets)"
    exit 0
fi

for app in monitoring loki alloy; do
    s=$(kubectl -n argocd get application "$app" -o jsonpath='{.status.sync.status}/{.status.health.status}' 2>/dev/null)
    line "argocd $app" "${s:-not found}"
done

pods=$(kubectl -n "$MON_NS" get pods -o json 2>/dev/null)
total=$(jq '[.items[] | select(.status.phase != "Succeeded")] | length' <<<"$pods")
ready=$(jq '[.items[] | select(.status.phase != "Succeeded") | select(all(.status.containerStatuses[]?; .ready))] | length' <<<"$pods")
restarts=$(jq '[.items[].status.containerStatuses[]?.restartCount] | add // 0' <<<"$pods")
oom=$(jq '[.items[].status.containerStatuses[]? | select(.lastState.terminated.reason == "OOMKilled")] | length' <<<"$pods")
mem=$(kubectl -n "$MON_NS" top pods --no-headers 2>/dev/null | awk '{gsub("Mi","",$3); s+=$3} END {if (s) printf "%d MiB", s; else print "metrics not ready"}')
line "pods" "${ready}/${total} ready, ${restarts} restarts, ${oom} OOMKilled, ${mem} in use"

targets=$(raw "${PROM}/api/v1/targets?state=active")
if [[ -n "$targets" ]]; then
    up=$(jq '[.data.activeTargets[] | select(.health == "up")] | length' <<<"$targets")
    all=$(jq '.data.activeTargets | length' <<<"$targets")
    line "prometheus targets" "${up}/${all} up"
    if [[ "$BRIEF" != --brief ]]; then
        jq -r '.data.activeTargets[] | select(.health != "up") | "    DOWN \(.labels.job) \(.scrapeUrl): \(.lastError)"' <<<"$targets"
    fi
    # Only alerts that page (warning/critical), as the overview dashboard counts them (P15 F19/F23): Watchdog and
    # InfoInhibitor always fire, and info alerts are routed to "null", never to Slack
    firing=$(raw "${PROM}/api/v1/alerts" | jq -r '[.data.alerts[] | select(.state == "firing")
        | select((.labels.severity // "none") | test("^(info|none)$") | not) | .labels.alertname] | unique | join(", ")')
    line "alerts firing" "${firing:-none}"
else
    line "prometheus" "not reachable"
fi

slack=$(raw "${AM}/metrics" | awk '/^alertmanager_notifications_total\{.*integration="slack"/ {s += $NF}
    /^alertmanager_notifications_failed_total\{.*integration="slack"/ {f += $NF} END {printf "%d sent, %d failed", s, f}')
line "slack notifications" "${slack:-alertmanager not reachable} (#seatlock-alerts)"

if [[ "$(raw "${LOKI}/ready")" == ready* ]]; then
    q=$(jq -rn '"sum(count_over_time({namespace=\"seatlock-dev\"}[5m]))" | @uri')
    lines=$(raw "${LOKI}/loki/api/v1/query?query=${q}" | jq -r '.data.result[0].value[1] // "0"')
    line "loki" "ready, ${lines} seatlock-dev lines in the last 5 min"
else
    line "loki" "not ready"
fi
line "grafana" "https://grafana.seatlock.local (admin: kubectl -n ${MON_NS} get secret grafana-admin ...; see monitoring-secrets.sh)"
