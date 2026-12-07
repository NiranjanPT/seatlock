#!/usr/bin/env bash
# Alert drill: messages to the dead-letter topic. `make drill-dlt`
#   1. ArgoCD self-heal paused; Mailpit (the SMTP server) scaled to 0.
#   2. scripts/smoke.sh books and cancels a ticket -> booking.confirmed + booking.cancelled -> notification-service
#      cannot send the emails -> 3 attempts with backoff -> <topic>.DLT -> NotificationDeadLetters fires -> Slack.
#   3. Mailpit back. The alert counts dead letters over 10 minutes, so it resolves ~10 minutes after the last one
#      -> Slack. (The dead-lettered events stay in the DLT topics: that is the point of a DLT; see the runbook.)
#   Always (trap): Mailpit back to 1, self-heal resumed, no drift. smoke.sh cleans up its own catalog data.
source "$(dirname "$0")/lib.sh"
restore() { scale_to mailpit 1; }

[[ -f "$ROOT/.env" ]] || die ".env is missing (smoke.sh needs ADMIN_EMAIL / ADMIN_PASSWORD)"
drill_begin "dead letters (Mailpit down)" restore
dead_before="$(prom_value 'sum(seatlock_notifications_dead_lettered_total)')"
sent="$(slack_counters)"; log "dead-lettered so far: ${dead_before}; slack counters before: ${sent}"

log "ACTION: scale mailpit to 0, then a booking (smoke.sh)"
scale_to mailpit 0
( set -a; . "$ROOT/.env"; set +a
  PATH=/usr/bin:$PATH BASE_URL="${BASE_URL:-https://seatlock.local}" "$ROOT/scripts/smoke.sh" ) \
    > "${DRILL_LOG%.log}-smoke.log" 2>&1 || die "smoke.sh failed (see ${DRILL_LOG%.log}-smoke.log)"
log "  smoke.sh passed; run id: $(grep -m1 -o 'smoke-[0-9]*' "${DRILL_LOG%.log}-smoke.log")"
wait_alert NotificationDeadLetters firing 300
log "  dead-lettered now: $(prom_value 'sum(seatlock_notifications_dead_lettered_total)') (was ${dead_before})"
log "  DLT topic offsets: $(prom_value 'sum(kafka_topic_partition_current_offset{topic=~".*\\.DLT"})')"
wait_slack "$sent" 240

sent="$(slack_counters)"
log "RECOVERY: scale mailpit to 1 (the alert resolves when no dead letter is left in its 10-minute window)"
scale_to mailpit 1
wait_alert NotificationDeadLetters inactive 900
wait_slack "$sent" 300
