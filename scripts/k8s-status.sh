#!/usr/bin/env bash
# `make k8s-status` (and the "Kubernetes" group of `make status`): the local cluster at a glance. Read-only and
# quiet when the cluster is down.
#   minikube state, node memory/CPU, ArgoCD applications (sync + health), SeatLock pods (ready, restarts, image tag),
#   the HPA, whether Nexus is attached to the minikube network, and free disk (stop rule 8 GB).
set -uo pipefail
PROFILE="${MINIKUBE_PROFILE:-minikube}"
NAMESPACE="${NAMESPACE:-seatlock-dev}"
NEXUS_CONTAINER="${NEXUS_CONTAINER:-seatlock-devtools-nexus-1}"
BRIEF="${1:-}"

line() { printf '  %-22s %s\n' "$1" "$2"; }

host_state=$(minikube -p "$PROFILE" status --format '{{.Host}}/{{.APIServer}}' 2>/dev/null || true)
# Without a cluster minikube prints advice instead of a state
[[ "$host_state" =~ ^[A-Za-z]+/[A-Za-z]+$ ]] || host_state="not created"
free_gb=$(df -BG --output=avail / | tail -1 | tr -dc '0-9')
disk_note=$([[ "$free_gb" -lt 8 ]] && echo " BELOW THE 8 GB STOP RULE" || true)
if [[ "$host_state" != "Running/Running" ]]; then
    line "minikube" "${host_state:-not created} (make k8s-up)"
    line "disk" "${free_gb} GB free on /${disk_note}"
    exit 0
fi
"$(dirname "$0")/argocd-maintenance.sh" state --banner
line "minikube" "running, $(minikube -p "$PROFILE" ip), Kubernetes $(kubectl version -o json 2>/dev/null | jq -r .serverVersion.gitVersion)"
line "node" "$(kubectl top node --no-headers 2>/dev/null | awk '{print "CPU " $2 " (" $3 "), memory " $4 " (" $5 ")"}' || echo 'metrics not ready yet')"
line "sonar webhook" "$("$(dirname "$0")/sonar-webhook-check.sh" | sed 's/^sonar webhook: //')"
if docker inspect -f '{{json .NetworkSettings.Networks}}' "$NEXUS_CONTAINER" 2>/dev/null | grep -q "\"${PROFILE}\""; then
    line "registry" "Nexus attached to the ${PROFILE} network (nexus:8092)"
else
    line "registry" "Nexus NOT attached to the ${PROFILE} network: run make k8s-up"
fi
apps=$(kubectl -n argocd get applications -o jsonpath='{range .items[*]}{.metadata.name}={.status.sync.status}/{.status.health.status}@{.status.sync.revision}{"\n"}{end}' 2>/dev/null)
if [[ -n "$apps" ]]; then
    while IFS='=' read -r name rest; do line "argocd $name" "${rest%@*} (git ${rest#*@})"; done <<<"$apps"
else
    line "argocd" "no applications (make argocd-up)"
fi
pods=$(kubectl -n "$NAMESPACE" get pods -o json 2>/dev/null)
if [[ -n "$pods" ]] && [[ $(jq '.items | length' <<<"$pods") -gt 0 ]]; then
    total=$(jq '[.items[] | select(.status.phase != "Succeeded")] | length' <<<"$pods")
    ready=$(jq '[.items[] | select(.status.phase != "Succeeded") | select(all(.status.containerStatuses[]?; .ready))] | length' <<<"$pods")
    restarts=$(jq '[.items[].status.containerStatuses[]?.restartCount] | add // 0' <<<"$pods")
    oom=$(jq '[.items[].status.containerStatuses[]? | select(.lastState.terminated.reason == "OOMKilled")] | length' <<<"$pods")
    line "pods ($NAMESPACE)" "${ready}/${total} ready, ${restarts} restarts, ${oom} OOMKilled"
    tags=$(jq -r '[.items[].spec.containers[].image | select(test("/seatlock/(gateway|frontend):")) | split(":")[-1]] | unique | join(", ")' <<<"$pods")
    line "app image tag" "${tags:-?}"
    hpa=$(kubectl -n "$NAMESPACE" get hpa booking-service -o jsonpath='{.status.currentReplicas}/{.spec.maxReplicas} replicas, CPU {.status.currentMetrics[0].resource.current.averageUtilization}%' 2>/dev/null)
    [[ -n "$hpa" ]] && line "hpa booking-service" "$hpa"
    if [[ "$BRIEF" != --brief && "$ready" -lt "$total" ]]; then
        kubectl -n "$NAMESPACE" get pods --no-headers | awk '$2 !~ /^([0-9]+)\/\1$/ && $3 != "Completed" {print "    not ready: " $1 " " $2 " " $3}'
    fi
else
    line "pods ($NAMESPACE)" "none"
fi
line "disk" "${free_gb} GB free on /${disk_note}"
