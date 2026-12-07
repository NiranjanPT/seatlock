#!/usr/bin/env bash
# Alert drill: Redis down. `make drill-redis`
#   1. ArgoCD self-heal paused (it would scale Redis back within a second); light traffic through the ingress so the
#      gateway's rate limiter (and catalog) keep calling Redis and their circuit breakers see the failures.
#   2. Redis scaled to 0 -> RedisDown and RedisCircuitBreakerOpen (per service) fire -> Slack.
#   3. Redis back -> breakers close on the next calls -> both resolve -> Slack (send_resolved).
#   Always (trap): Redis back to 1, traffic stopped, self-heal resumed, no drift.
source "$(dirname "$0")/lib.sh"
BASE_URL="${BASE_URL:-https://seatlock.local}"
CURL=/usr/bin/curl   # trusts the system CA store (mkcert)

restore() {
    [[ -n "${TRAFFIC_PID:-}" ]] && kill "$TRAFFIC_PID" 2>/dev/null
    scale_to redis 1
}
traffic() {
    while true; do
        "$CURL" -s -o /dev/null "$BASE_URL/api/v1/movies"
        "$CURL" -s -o /dev/null "$BASE_URL/api/v1/theatres"
        sleep 2
    done
}

drill_begin "Redis down" restore
traffic & TRAFFIC_PID=$!
log "traffic: GET /api/v1/movies and /api/v1/theatres every 2 s (pid ${TRAFFIC_PID})"
sent="$(slack_counters)"; log "slack counters before: ${sent}"

log "ACTION: scale redis to 0"
scale_to redis 0
wait_alert RedisDown firing 300
wait_alert RedisCircuitBreakerOpen firing 300
log "  breakers not closed: $(prom_value 'count(resilience4j_circuitbreaker_state{name="redis", state="closed"} == 0)') service(s)"
wait_slack "$sent" 240
log "  alertmanager active (not inhibited): $(am_firing)"

sent="$(slack_counters)"
log "RECOVERY: scale redis to 1"
scale_to redis 1
wait_alert RedisDown inactive 300
wait_alert RedisCircuitBreakerOpen inactive 300
wait_slack "$sent" 300
log "  fail-open requests counted during the outage: $(prom_value 'sum(increase(seatlock_gateway_rate_limit_total{outcome="fail_open"}[15m]))')"
