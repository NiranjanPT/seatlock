#!/usr/bin/env bash
# Alert drill: a service down. `make drill-service S=catalog-service` (default catalog-service)
#   1. ArgoCD self-heal paused; the service scaled to 0 -> no Prometheus target -> SeatlockServiceMissing fires
#      (TargetDown for the same job is inhibited in Alertmanager) -> Slack.
#   2. Scaled back to 1 -> ready -> resolved -> Slack.
#   Always (trap): back to 1 replica, self-heal resumed, no drift.
source "$(dirname "$0")/lib.sh"
SVC="${S:-${1:-catalog-service}}"
[[ "$SVC" =~ ^(gateway|auth-service|catalog-service|notification-service)$ ]] \
    || die "S must be gateway, auth-service, catalog-service or notification-service (booking-service has an HPA)"

restore() { scale_to "$SVC" 1; }

drill_begin "${SVC} down" restore
sent="$(slack_counters)"; log "slack counters before: ${sent}"

log "ACTION: scale ${SVC} to 0"
scale_to "$SVC" 0
wait_alert SeatlockServiceMissing firing 300 ".application == \"${SVC}\""
wait_slack "$sent" 240
log "  alertmanager active (not inhibited): $(am_firing)"

sent="$(slack_counters)"
log "RECOVERY: scale ${SVC} to 1"
scale_to "$SVC" 1
wait_alert SeatlockServiceMissing inactive 300 ".application == \"${SVC}\""
wait_slack "$sent" 300
