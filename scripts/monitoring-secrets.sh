#!/usr/bin/env bash
# `make monitoring-secrets`: the Secrets the monitoring stack (seatlock-gitops: monitoring/*.yaml) and the
# postgres-exporter refer to. Like k8s-secrets.sh: git only ever names these Secrets, never holds their values.
#
#   monitoring/grafana-admin         admin-user, admin-password   Grafana's only login (anonymous + sign-up are off).
#                                                                 Generated once; never overwritten (rotate: delete it,
#                                                                 re-run, restart Grafana).
#   monitoring/grafana-metrics       username, password           Basic auth on Grafana's own /metrics (it is behind
#                                                                 the public Ingress; without it the exact version
#                                                                 and user counts were readable, P15 F21). Prometheus
#                                                                 scrapes with it (ServiceMonitor basicAuth).
#                                                                 Generated once; never overwritten.
#   monitoring/alertmanager-slack    token                        The Slack app's bot token (xoxb-), posting to
#                                    (or webhook_url)             #seatlock-alerts through chat.postMessage. Checked
#                                                                 BEFORE it is stored (see below).
#   seatlock-dev/seatlock-db-monitor DATA_SOURCE_USER/_PASS       postgres-exporter's read-only role seatlock_monitor
#                                                                 (pg_monitor only, infra/postgres/init.sql); this
#                                                                 script also sets that password in PostgreSQL.
#
# Nothing is printed or passed as a command-line argument (visible in `ps`): values reach kubectl, curl and psql
# through stdin. Read the Grafana password with:
#   kubectl -n monitoring get secret grafana-admin -o jsonpath='{.data.admin-password}' | base64 -d; echo
#
# Slack, checked before storing (the token never reaches the cluster unless it works):
#   1. auth.test: the token is valid and a BOT token (xoxb-) with the chat:write scope (x-oauth-scopes header);
#   2. chat.postMessage: one test message to the channel (the app must be invited: /invite @<app> in the channel).
# Any failure stops the script with the reason. The agreed fallback is an incoming webhook for the same channel:
# paste its URL at the same prompt; it is tested with one message and stored as key webhook_url. Alertmanager then
# needs `api_url_file` instead of `app_token_file` (seatlock-gitops monitoring/kube-prometheus-stack.yaml).
#
#   SLACK_ALERTS_TOKEN=...   skip the prompt (CI-free local use; the env of this shell only)
#   SLACK_ALERTS_CHANNEL     default #seatlock-alerts
#
# Same honesty as k8s-secrets.sh: Secrets are base64 on minikube, not encrypted at rest. These stay local: monitoring is
# off on AWS, so P17 (SSM Parameter Store + External Secrets) has no parameters for them.
set -euo pipefail
MON_NS="${MONITORING_NAMESPACE:-monitoring}"
APP_NS="${NAMESPACE:-seatlock-dev}"
CHANNEL="${SLACK_ALERTS_CHANNEL:-#seatlock-alerts}"
CURL=/usr/bin/curl   # the system curl (system CA store), not a conda one; see scripts/smoke.sh

die() { echo "monitoring-secrets: $*" >&2; exit 1; }
command -v jq >/dev/null || die "jq is required"
command -v openssl >/dev/null || die "openssl is required"

# apply_secret <namespace> <name>: a generic Secret from KEY=value lines on stdin, created or updated in place
apply_secret() {
    kubectl create secret generic "$2" -n "$1" --from-env-file=/dev/stdin --dry-run=client -o yaml \
        | kubectl label --local -f - -o yaml app.kubernetes.io/part-of=seatlock \
            app.kubernetes.io/managed-by=monitoring-secrets.sh \
        | kubectl apply -f - >/dev/null
    echo "  secret/$2 applied in $1"
}
secret_exists() { kubectl -n "$1" get secret "$2" >/dev/null 2>&1; }
secret_value() { kubectl -n "$1" get secret "$2" -o jsonpath="{.data.$3}" | base64 -d; }
random_password() { openssl rand -base64 33 | tr -dc 'A-Za-z0-9' | head -c 32; }

for ns in "$MON_NS" "$APP_NS"; do
    kubectl create namespace "$ns" --dry-run=client -o yaml | kubectl apply -f - >/dev/null
done

# ---- Grafana admin: generated once
if secret_exists "$MON_NS" grafana-admin; then
    echo "  secret/grafana-admin exists in $MON_NS (kept)"
else
    printf 'admin-user=admin\nadmin-password=%s\n' "$(random_password)" | apply_secret "$MON_NS" grafana-admin
fi

# ---- Grafana's /metrics: basic auth, generated once (Grafana and Prometheus' ServiceMonitor read the same Secret)
if secret_exists "$MON_NS" grafana-metrics; then
    echo "  secret/grafana-metrics exists in $MON_NS (kept)"
else
    printf 'username=prometheus\npassword=%s\n' "$(random_password)" | apply_secret "$MON_NS" grafana-metrics
fi

# ---- postgres-exporter: the read-only role's password, in the Secret and in PostgreSQL
if secret_exists "$APP_NS" seatlock-db-monitor; then
    MONITOR_PASSWORD="$(secret_value "$APP_NS" seatlock-db-monitor DATA_SOURCE_PASS)"
else
    MONITOR_PASSWORD="$(random_password)"
fi
[[ "$MONITOR_PASSWORD" =~ ^[A-Za-z0-9]{24,}$ ]] || die "unexpected seatlock_monitor password format in the Secret"
kubectl -n "$APP_NS" wait --for=condition=Ready pod/postgres-0 --timeout=120s >/dev/null \
    || die "postgres-0 is not ready in $APP_NS (is the app synced?)"
# The same idempotent statements as init.sql (a volume created before P15 has no role yet), then the password. psql
# connects over the pod's local socket as the superuser from the pod's own environment; the SQL goes through stdin.
kubectl -n "$APP_NS" exec -i postgres-0 -- sh -c 'psql -q -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres -f -' \
    >/dev/null <<SQL
SET client_min_messages = warning;
DO \$\$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'seatlock_monitor') THEN
        CREATE ROLE seatlock_monitor LOGIN;
    END IF;
END
\$\$;
GRANT pg_monitor TO seatlock_monitor;
GRANT CONNECT ON DATABASE authdb, catalogdb, bookingdb TO seatlock_monitor;
ALTER ROLE seatlock_monitor PASSWORD '${MONITOR_PASSWORD}';
SQL
echo "  role seatlock_monitor (pg_monitor, read-only) has its password in PostgreSQL"
printf 'DATA_SOURCE_USER=seatlock_monitor\nDATA_SOURCE_PASS=%s\n' "$MONITOR_PASSWORD" \
    | apply_secret "$APP_NS" seatlock-db-monitor
unset MONITOR_PASSWORD

# ---- Slack: test first, store only what works
slack_api() { # slack_api <method> <json body or empty> <header-dump file>; token on fd 3
    local cfg
    cfg="$(printf 'header = "Authorization: Bearer %s"\n' "$(cat <&3)")"
    printf '%s\n' "$cfg" | "$CURL" -sS --max-time 15 --config - -D "$3" \
        -H 'Content-Type: application/json; charset=utf-8' ${2:+--data "$2"} "https://slack.com/api/$1"
}
TEST_TEXT=":white_check_mark: SeatLock alerting connected (make monitoring-secrets, $(date -u +%FT%TZ)). Alerts from Alertmanager arrive in this channel, FIRING and RESOLVED."

if [[ -z "${SLACK_ALERTS_TOKEN:-}" ]]; then
    hint=""
    secret_exists "$MON_NS" alertmanager-slack && hint=" (Enter keeps the stored one)"
    read -r -s -p "Slack bot token (xoxb-...) or incoming-webhook URL for ${CHANNEL}${hint}: " SLACK_ALERTS_TOKEN; echo
fi
if [[ -z "$SLACK_ALERTS_TOKEN" ]]; then
    secret_exists "$MON_NS" alertmanager-slack || die "no Slack credential given and none stored"
    echo "  secret/alertmanager-slack exists in $MON_NS (kept)"
    exit 0
fi

headers="$(mktemp)"; trap 'rm -f "$headers"' EXIT
case "$SLACK_ALERTS_TOKEN" in
    xoxb-*)
        auth="$(slack_api auth.test "" "$headers" 3<<<"$SLACK_ALERTS_TOKEN")"
        [[ "$(jq -r .ok <<<"$auth")" == true ]] || die "Slack auth.test failed: $(jq -r .error <<<"$auth"). Not stored."
        scopes="$(grep -i '^x-oauth-scopes:' "$headers" | cut -d: -f2- | tr -d ' \r')"
        [[ ",$scopes," == *",chat:write,"* ]] \
            || die "the bot token lacks the chat:write scope (has: ${scopes:-none}). Not stored. Fallback: a webhook."
        echo "  Slack: bot token OK (team $(jq -r .team <<<"$auth"), bot user $(jq -r .user <<<"$auth"), chat:write)"
        body="$(jq -nc --arg c "$CHANNEL" --arg t "$TEST_TEXT" '{channel: $c, text: $t}')"
        post="$(slack_api chat.postMessage "$body" "$headers" 3<<<"$SLACK_ALERTS_TOKEN")"
        if [[ "$(jq -r .ok <<<"$post")" != true ]]; then
            err="$(jq -r .error <<<"$post")"
            [[ "$err" == not_in_channel ]] && err="not_in_channel: invite the app in ${CHANNEL} (/invite @<app>)"
            die "chat.postMessage to ${CHANNEL} failed: ${err}. Not stored."
        fi
        echo "  Slack: test message posted to ${CHANNEL}"
        printf 'token=%s\n' "$SLACK_ALERTS_TOKEN" | apply_secret "$MON_NS" alertmanager-slack
        ;;
    https://hooks.slack.com/*)
        body="$(jq -nc --arg t "$TEST_TEXT" '{text: $t}')"
        printf 'url = "%s"\n' "$SLACK_ALERTS_TOKEN" | "$CURL" -sS --max-time 15 --config - -o /dev/null \
            -w '%{http_code}\n' -H 'Content-Type: application/json' --data "$body" | grep -qx 200 \
            || die "the webhook did not accept the test message. Not stored."
        echo "  Slack: webhook OK, test message posted"
        printf 'webhook_url=%s\n' "$SLACK_ALERTS_TOKEN" | apply_secret "$MON_NS" alertmanager-slack
        echo "  NOTE: a webhook needs api_url_file in monitoring/kube-prometheus-stack.yaml (fallback mode)"
        ;;
    xoxp-* | xoxa-* | xapp-*)
        die "that is not a bot token (xoxb-): user/app-level tokens are not used. Not stored." ;;
    *)
        die "unrecognised credential (expected xoxb-... or https://hooks.slack.com/...). Not stored." ;;
esac
unset SLACK_ALERTS_TOKEN
