#!/usr/bin/env bash
# Shared by the alert drills (scripts/drills/*.sh): take one component down on purpose, prove the alert goes
# pending -> firing -> Slack, bring it back, prove it resolves -> Slack, and leave the cluster exactly as git says.
#
# Safety: drill_begin pauses ArgoCD self-heal (scripts/argocd-maintenance.sh) and installs a trap on EXIT/INT/TERM/ERR
# that ALWAYS runs the drill's restore function and then resumes self-heal (with its no-drift check), whether the
# drill passed, failed or was interrupted with Ctrl-C.
#
# Evidence: every step is logged with a UTC timestamp to $DRILL_LOG (default: scratch dir under /tmp), including
# Prometheus' alert state and Alertmanager's Slack notification counters (sent/failed), so "it reached Slack" is
# measured, not assumed. The Slack channel itself shows the messages.
set -Eeuo pipefail
DRILLS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$DRILLS_DIR/../.." && pwd)"
NS="${NAMESPACE:-seatlock-dev}"
MON_NS="${MONITORING_NAMESPACE:-monitoring}"
PROM="/api/v1/namespaces/${MON_NS}/services/http:prometheus-operated:9090/proxy"
AM="/api/v1/namespaces/${MON_NS}/services/http:alertmanager-operated:9093/proxy"
DRILL_LOG="${DRILL_LOG:-${TMPDIR:-/tmp}/seatlock-drill-$(date -u +%Y%m%dT%H%M%SZ).log}"

log() { echo "$(date -u +%FT%TZ) $*" | tee -a "$DRILL_LOG"; }
die() { log "FAILED: $*"; exit 1; }

# alert_state <alertname> [jq filter on .labels, default true] -> inactive | pending | firing
alert_state() {
    kubectl get --raw "${PROM}/api/v1/alerts" | jq -r --arg a "$1" "
        [.data.alerts[] | select(.labels.alertname == \$a) | select(.labels | ${2:-true}) | .state]
        | if index(\"firing\") then \"firing\" elif index(\"pending\") then \"pending\" else \"inactive\" end"
}

# wait_alert <alertname> <firing|pending|inactive> <timeout s> [labels filter]: logs each state change
wait_alert() {
    local name="$1" want="$2" timeout="$3" filter="${4:-true}" last="" s end=$((SECONDS + $3))
    while (( SECONDS < end )); do
        s="$(alert_state "$name" "$filter")"
        [[ "$s" != "$last" ]] && log "  prometheus: ${name} is ${s}" && last="$s"
        [[ "$s" == "$want" ]] && return 0
        sleep 5
    done
    die "${name} did not become ${want} within ${timeout} s"
}

# slack_counters -> "sent=<n> failed=<n>" (Alertmanager's own counters for the slack integration)
slack_counters() {
    kubectl get --raw "${AM}/metrics" | awk '
        /^alertmanager_notifications_total\{.*integration="slack"/ {s += $NF}
        /^alertmanager_notifications_failed_total\{.*integration="slack"/ {f += $NF}
        END {printf "sent=%d failed=%d", s, f}'
}

sent_of() { local s="${1#sent=}"; echo "${s%% *}"; }

# wait_slack <previous "sent=.." value> <timeout s>: waits until Alertmanager has sent more Slack notifications
wait_slack() {
    local before="$1" end=$((SECONDS + $2)) now
    while (( SECONDS < end )); do
        now="$(slack_counters)"
        if (( $(sent_of "$now") > $(sent_of "$before") )); then
            log "  alertmanager -> slack: ${before} -> ${now}"
            [[ "$now" == *"failed=0"* ]] || log "  WARNING: Alertmanager reports failed Slack notifications (${now})"
            return 0
        fi
        sleep 5
    done
    die "no new Slack notification within $2 s (counters still ${before})"
}

am_firing() { # names of the alerts Alertmanager currently holds as active (not inhibited/silenced)
    kubectl get --raw "${AM}/api/v2/alerts?active=true&inhibited=false&silenced=false" \
        | jq -r '[.[].labels.alertname] | unique | join(", ")'
}

# drill_begin "<reason>" <restore function name>
drill_begin() {
    local reason="$1"; RESTORE_FN="$2"
    log "== drill: ${reason} (log: ${DRILL_LOG})"
    [[ "$("$ROOT/scripts/argocd-maintenance.sh" state)" == ACTIVE ]] || die "ArgoCD is already paused: resume first"
    [[ "$(alert_state Watchdog)" == firing ]] || die "Prometheus is not evaluating rules (Watchdog not firing)"
    # EXIT covers a normal end and `set -e`; ERR catches a failing command first; INT/TERM (Ctrl-C) exit, which
    # runs the EXIT trap. drill_end clears the traps, so it runs exactly once.
    trap drill_end EXIT ERR
    trap 'exit 130' INT TERM
    "$ROOT/scripts/argocd-maintenance.sh" pause "drill: ${reason}" | tee -a "$DRILL_LOG"
}

drill_end() {
    local rc=$?
    trap - EXIT ERR INT TERM
    set +e
    log "== restore (exit code ${rc})"
    "$RESTORE_FN" 2>&1 | tee -a "$DRILL_LOG"
    "$ROOT/scripts/argocd-maintenance.sh" resume 2>&1 | tee -a "$DRILL_LOG"
    log "== $( (( rc == 0 )) && echo PASSED || echo "FAILED (exit ${rc})" ); log: ${DRILL_LOG}"
    exit "$rc"
}

# scale_to <deployment> <replicas>: and wait for it (0 = all pods gone)
scale_to() {
    kubectl -n "$NS" scale "deploy/$1" --replicas="$2" >/dev/null
    if (( $2 == 0 )); then
        kubectl -n "$NS" wait --for=delete pod -l "app.kubernetes.io/name=$1" --timeout=120s >/dev/null 2>&1 || true
    else
        kubectl -n "$NS" rollout status "deploy/$1" --timeout=300s >/dev/null
    fi
    log "  deploy/$1 scaled to $2"
}

# prom_value <PromQL> -> the first sample's value (0 when the result is empty)
prom_value() {
    kubectl get --raw "${PROM}/api/v1/query?query=$(jq -rn --arg q "$1" '$q|@uri')" \
        | jq -r '.data.result[0].value[1] // "0"'
}
