#!/usr/bin/env bash
# `make argocd-pause` / `make argocd-resume`: a short, visible maintenance window in which ArgoCD does NOT undo
# changes made by hand in seatlock-dev. Used by the alert drills (scripts/drills/*.sh: Redis to 0, a service down,
# Mailpit down), which must take a component down for a few minutes. With self-heal on, ArgoCD scales it back
# within about a second, because git declares `replicas: 1`.
#
#   argocd-maintenance.sh pause "<reason>"   self-heal off: seatlock-root FIRST (it manages the seatlock-dev
#                                            Application and would revert the second patch), then seatlock-dev; both
#                                            get the annotation seatlock.dev/maintenance="<UTC time> <reason>"
#   argocd-maintenance.sh resume             git is the truth again: root.yaml re-applied (selfHeal on); root then
#                                            restores seatlock-dev's spec from git, and seatlock-dev reverts any drift
#                                            in the namespace. Waits for every app Synced + Healthy, prints the
#                                            out-of-sync resources (none = pass). Idempotent.
#   argocd-maintenance.sh state [--banner]   PAUSED/ACTIVE; --banner prints only a loud line, and only while paused
#                                            (make status, k8s-status, monitoring-status call it)
#
# Auto-sync stays ON while paused (only self-heal is off): a git push is still deployed. Why not just "kubectl
# scale" with self-heal on? ArgoCD reverts it in ~1 s (P14 G6). Why not commit replicas: 0 to git? Six extra commits
# and a 0-3 min polling delay per step; the drills test the alerting, not the GitOps loop (P14 proved that).
#
# A three-way merge detail (P14 F18): `kubectl apply` does not remove an annotation that a patch added (it is not
# in the last-applied configuration), so resume removes the maintenance annotations explicitly.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ARGO_NS=argocd
ANNOTATION=seatlock.dev/maintenance
APPS=(seatlock-root seatlock-dev)   # order matters for pause (root first)

die() { echo "argocd-maintenance: $*" >&2; exit 1; }
app_field() { kubectl --request-timeout=5s -n "$ARGO_NS" get application "$1" -o jsonpath="$2" 2>/dev/null; }

state() {
    local note heal
    note="$(app_field seatlock-root "{.metadata.annotations.seatlock\.dev/maintenance}")" || return 0
    heal="$(app_field seatlock-dev '{.spec.syncPolicy.automated.selfHeal}')/$(app_field seatlock-root '{.spec.syncPolicy.automated.selfHeal}')"
    if [[ -n "$note" || "$heal" != "true/true" ]]; then
        echo "PAUSED${note:+ since $note} (selfHeal dev/root: $heal)"
    else
        echo "ACTIVE"
    fi
}

case "${1:-}" in
    pause)
        reason="${2:?usage: $0 pause \"<reason>\"}"
        note="$(date -u +%FT%TZ) ${reason}"
        for app in "${APPS[@]}"; do
            kubectl -n "$ARGO_NS" patch application "$app" --type merge -p "$(jq -nc --arg a "$ANNOTATION" --arg n "$note" \
                '{metadata: {annotations: {($a): $n}}, spec: {syncPolicy: {automated: {selfHeal: false}}}}')" >/dev/null
            [[ "$(app_field "$app" '{.spec.syncPolicy.automated.selfHeal}')" == false ]] || die "could not pause $app"
            echo "  $app: selfHeal off"
        done
        echo "PAUSED since ${note}: ArgoCD no longer reverts changes in seatlock-dev. Resume: make argocd-resume"
        ;;
    resume)
        GITOPS_DIR="$(cd "${GITOPS_DIR:-$ROOT/../seatlock-gitops}" && pwd)"
        [[ -f "$GITOPS_DIR/argocd/root.yaml" ]] || die "no argocd/root.yaml in $GITOPS_DIR"
        kubectl apply -f "$GITOPS_DIR/argocd/root.yaml" >/dev/null
        for app in "${APPS[@]}"; do
            kubectl -n "$ARGO_NS" annotate application "$app" "${ANNOTATION}-" >/dev/null 2>&1 || true
        done
        # Root's own drift (seatlock-dev's spec) is found at once; the refresh only makes it immediate
        kubectl -n "$ARGO_NS" annotate application seatlock-root argocd.argoproj.io/refresh=normal --overwrite >/dev/null
        for i in $(seq 1 60); do
            [[ "$(app_field seatlock-dev '{.spec.syncPolicy.automated.selfHeal}')" == true ]] && break
            (( i == 60 )) && die "seatlock-dev still has selfHeal off after 120 s (is seatlock-root syncing?)"
            sleep 2
        done
        kubectl -n "$ARGO_NS" annotate application seatlock-dev argocd.argoproj.io/refresh=normal --overwrite >/dev/null
        echo "  selfHeal back on (root re-applied, seatlock-dev restored from git); waiting for Synced + Healthy"
        for i in $(seq 1 90); do
            bad="$(kubectl -n "$ARGO_NS" get applications -o json | jq -r '.items[]
                | select(.status.sync.status != "Synced" or .status.health.status != "Healthy")
                | "\(.metadata.name)=\(.status.sync.status)/\(.status.health.status)"')"
            [[ -z "$bad" ]] && break
            (( i == 90 )) && die "not Synced + Healthy after 300 s: $(tr '\n' ' ' <<<"$bad")"
            sleep 2
        done
        # ArgoCD's health can lag a just-reverted scale by a few seconds: wait for the workloads themselves too
        for kind in deployment statefulset; do
            for w in $(kubectl -n seatlock-dev get "$kind" -o name); do
                kubectl -n seatlock-dev rollout status "$w" --timeout=300s >/dev/null || die "$w did not become ready"
            done
        done
        kubectl -n "$ARGO_NS" get applications \
            -o custom-columns='APP:.metadata.name,SYNC:.status.sync.status,HEALTH:.status.health.status,SELFHEAL:.spec.syncPolicy.automated.selfHeal'
        drift="$(kubectl -n "$ARGO_NS" get applications -o json | jq -r '.items[] | .metadata.name as $a
            | .status.resources[]? | select(.status != "Synced") | "\($a): \(.kind)/\(.name) \(.status)"')"
        if [[ -n "$drift" ]]; then
            echo "$drift"; die "drift left after resume"
        fi
        echo "ACTIVE: no out-of-sync resource in any application (git is the truth again)"
        ;;
    state)
        s="$(state)"
        if [[ "${2:-}" == --banner ]]; then
            # Red and first, so nobody forgets a paused cluster (no output while ACTIVE or without a cluster)
            [[ "$s" == PAUSED* ]] && printf '\033[1;31m!!! ArgoCD self-heal %s: run make argocd-resume !!!\033[0m\n' "$s"
            exit 0
        fi
        echo "${s:-unknown (no cluster or no ArgoCD)}"
        ;;
    *)
        echo "usage: $0 pause \"<reason>\" | resume | state [--banner]" >&2; exit 2 ;;
esac
