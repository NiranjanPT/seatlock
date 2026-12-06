#!/usr/bin/env bash
# SeatLock end-to-end smoke test, run against the gateway like any client would.
#
#   ADMIN_EMAIL=... ADMIN_PASSWORD=... scripts/smoke.sh                 # local (http://localhost:8080)
#   BASE_URL=https://seatlock.example.com ADMIN_EMAIL=... ADMIN_PASSWORD=... scripts/smoke.sh   # after a deploy
#
# The system starts empty (CLAUDE.md decision 10), so the run creates its own data and removes it again:
#   1. The admin creates a uniquely named set (SMOKE-<timestamp>): theatre, screen + a 2x5 seat layout, movie, and one
#      show 7 days ahead (outside the 2 h cancel cutoff).
#   2. A fresh user (smoke-<timestamp>@example.invalid) registers, logs in, views the seats, holds two of them, checks
#      out (simulate SUCCESS) with an Idempotency-Key, replays the checkout, finds it in "my bookings", and cancels it.
#   3. Extra checks: no token → 401, /internal → 404, poster presign, admin analytics, token refresh and logout, in
#      both API mode (refresh token in the JSON body) and browser mode (X-Auth-Client: web, HttpOnly cookie).
#   4. Cleanup in an EXIT trap, so it also runs after a failure: the admin deletes show, screen, theatre and movie.
#
# Unavoidable leftovers (there are no delete APIs for them, and test-only endpoints are not worth adding): the smoke
# user, and in bookingdb one CANCELLED booking with its seat hold, seat rows, outbox events and idempotency key.
# Cancelled bookings never count as revenue.
#
# Every request sends X-Correlation-Id: <run>-<step> (printed with each step), so one step can be found in every
# service's log. Needs bash, curl and jq. Exit code 0 = everything passed; 1 = a step failed (or cleanup did).
#
# HTTPS (Kubernetes: BASE_URL=https://seatlock.local, a mkcert certificate): curl must trust the system CA store, where
# `mkcert -install` put its CA. The distribution's /usr/bin/curl does; a curl from Anaconda or another bundle may ship
# its own CA list and fail with "unable to get local issuer certificate": then run with PATH=/usr/bin:$PATH.
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
BASE_URL="${BASE_URL%/}"

die() { echo "smoke: $*" >&2; exit 2; }
command -v curl >/dev/null || die "curl is required"
command -v jq >/dev/null || die "jq is required"
[[ -n "${ADMIN_EMAIL:-}" && -n "${ADMIN_PASSWORD:-}" ]] ||
  die "ADMIN_EMAIL and ADMIN_PASSWORD must be set (locally: set -a; . ./.env; set +a; in CI/K8s from the credentials store)"

RUN="smoke-$(date +%s)"
PREFIX="SMOKE-${RUN#smoke-}"
USER_EMAIL="${RUN}@example.invalid"
USER_PASSWORD="Smoke-${RANDOM}${RANDOM}${RANDOM}"
TMP="$(mktemp -d)"

# ---------------------------------------------------------------- helpers

# call STEP METHOD PATH [JSON_BODY] [extra curl args...]
# Sets STATUS; the body is in $TMP/body, the response headers in $TMP/headers.
call() {
  local step="$1" method="$2" path="$3" body="${4:-}"
  shift 4 2>/dev/null || shift $#
  local args=(-sS -X "$method" -o "$TMP/body" -D "$TMP/headers" -w '%{http_code}'
              -H "X-Correlation-Id: ${RUN}-${step}" --max-time 30)
  if [[ -n "$body" ]]; then
    args+=(-H 'Content-Type: application/json' --data "$body")
  fi
  STATUS="$(curl "${args[@]}" "$@" "${BASE_URL}${path}")" || STATUS="000"
  LAST_STEP="$step"
}

auth() { echo "Authorization: Bearer $1"; }
json() { jq -r "$1" "$TMP/body"; }
header() { grep -i "^$1:" "$TMP/headers" | head -1 | cut -d' ' -f2- | tr -d '\r'; }

pass() { printf '  PASS  %-28s %s  (%s-%s)\n' "$LAST_STEP" "$STATUS" "$RUN" "$LAST_STEP"; }
fail() {
  printf '  FAIL  %-28s %s  (%s-%s)  %s\n' "$LAST_STEP" "$STATUS" "$RUN" "$LAST_STEP" "$1" >&2
  head -c 600 "$TMP/body" >&2 2>/dev/null; echo >&2
  exit 1
}

# expect STATUS [STATUS...]: the last call must have returned one of them
expect() {
  local code
  for code in "$@"; do
    [[ "$STATUS" == "$code" ]] && { pass; return; }
  done
  fail "expected HTTP $*"
}

# check CONDITION_DESCRIPTION JQ_FILTER: the last body must satisfy the jq filter (jq -e)
check() {
  jq -e "$2" "$TMP/body" >/dev/null 2>&1 || fail "$1"
}

# A time N days from now at the full hour, ISO-8601 UTC (GNU date on Linux, BSD date on macOS)
iso_in_days() {
  date -u -d "+$1 days" +%Y-%m-%dT%H:00:00Z 2>/dev/null || date -u -v+"$1"d +%Y-%m-%dT%H:00:00Z
}

THEATRE_ID="" SCREEN_ID="" MOVIE_ID="" SHOW_ID="" ADMIN_TOKEN=""

cleanup() {
  local rc=$?
  set +e
  if [[ -n "$ADMIN_TOKEN" ]]; then
    echo "Cleanup"
    # Foreign keys decide the order: shows reference screens and movies, screens reference theatres
    local ok=1
    [[ -n "$SHOW_ID" ]] && { call cleanup-show DELETE "/api/v1/shows/$SHOW_ID" "" -H "$(auth "$ADMIN_TOKEN")"; [[ "$STATUS" == 204 ]] && pass || { ok=0; echo "  FAIL  cleanup-show $STATUS" >&2; }; }
    [[ -n "$SCREEN_ID" ]] && { call cleanup-screen DELETE "/api/v1/theatres/$THEATRE_ID/screens/$SCREEN_ID" "" -H "$(auth "$ADMIN_TOKEN")"; [[ "$STATUS" == 204 ]] && pass || { ok=0; echo "  FAIL  cleanup-screen $STATUS" >&2; }; }
    [[ -n "$THEATRE_ID" ]] && { call cleanup-theatre DELETE "/api/v1/theatres/$THEATRE_ID" "" -H "$(auth "$ADMIN_TOKEN")"; [[ "$STATUS" == 204 ]] && pass || { ok=0; echo "  FAIL  cleanup-theatre $STATUS" >&2; }; }
    [[ -n "$MOVIE_ID" ]] && { call cleanup-movie DELETE "/api/v1/movies/$MOVIE_ID" "" -H "$(auth "$ADMIN_TOKEN")"; [[ "$STATUS" == 204 ]] && pass || { ok=0; echo "  FAIL  cleanup-movie $STATUS" >&2; }; }
    [[ $ok == 1 ]] || { echo "smoke: cleanup incomplete, delete the ${PREFIX} data by hand" >&2; rc=1; }
  fi
  rm -rf "$TMP"
  if [[ $rc == 0 ]]; then
    echo "SMOKE PASSED (run ${RUN}, ${BASE_URL})"
  else
    echo "SMOKE FAILED (run ${RUN}, ${BASE_URL})" >&2
  fi
  exit "$rc"
}
trap cleanup EXIT

echo "SeatLock smoke test: ${BASE_URL}, run ${RUN}"

# ---------------------------------------------------------------- 1. admin creates the catalog

echo "Admin setup"
call admin-login POST /api/v1/auth/login "$(jq -n --arg e "$ADMIN_EMAIL" --arg p "$ADMIN_PASSWORD" '{email: $e, password: $p}')"
expect 200
ADMIN_TOKEN="$(json .accessToken)"

call create-theatre POST /api/v1/theatres \
  "$(jq -n --arg n "$PREFIX Theatre" '{name: $n, city: "Smoke City", address: "1 Test Street"}')" \
  -H "$(auth "$ADMIN_TOKEN")"
expect 201
THEATRE_ID="$(json .id)"

call create-screen POST "/api/v1/theatres/$THEATRE_ID/screens" "$(jq -n --arg n "$PREFIX Screen" '{name: $n}')" \
  -H "$(auth "$ADMIN_TOKEN")"
expect 201
SCREEN_ID="$(json .id)"

call seat-layout PUT "/api/v1/theatres/$THEATRE_ID/screens/$SCREEN_ID/layout" \
  '{"rows": 2, "cols": 5, "rowCategories": ["SILVER", "GOLD"]}' -H "$(auth "$ADMIN_TOKEN")"
expect 200 201

call create-movie POST /api/v1/movies \
  "$(jq -n --arg t "$PREFIX Movie" '{title: $t, description: "Smoke test movie", language: "English",
     genres: ["Drama"], durationMinutes: 90, rating: "U"}')" -H "$(auth "$ADMIN_TOKEN")"
expect 201
MOVIE_ID="$(json .id)"

# Presigned URL only: its host is environment-specific (MinIO locally, S3 on AWS), so nothing is uploaded here
call poster-presign POST "/api/v1/movies/$MOVIE_ID/poster/upload-url" '{"contentType": "image/png"}' \
  -H "$(auth "$ADMIN_TOKEN")"
expect 200 201
check "a presigned PUT URL" '.uploadUrl | startswith("http")'

SHOW_START="$(iso_in_days 7)"
call create-show POST /api/v1/shows \
  "$(jq -n --arg m "$MOVIE_ID" --arg s "$SCREEN_ID" --arg t "$SHOW_START" \
     '{movieId: $m, screenId: $s, startTime: $t, prices: {SILVER: 150.00, GOLD: 250.00}}')" \
  -H "$(auth "$ADMIN_TOKEN")"
expect 201
SHOW_ID="$(json .id)"

# ---------------------------------------------------------------- 2. a user books and cancels

echo "User flow"
call register POST /api/v1/auth/register \
  "$(jq -n --arg e "$USER_EMAIL" --arg p "$USER_PASSWORD" '{name: "Smoke Tester", email: $e, password: $p}')"
expect 201

call login POST /api/v1/auth/login "$(jq -n --arg e "$USER_EMAIL" --arg p "$USER_PASSWORD" '{email: $e, password: $p}')"
expect 200
USER_TOKEN="$(json .accessToken)"
REFRESH_TOKEN="$(json .refreshToken)"

call browse-movies GET "/api/v1/movies?q=$(jq -rn --arg q "$PREFIX" '$q|@uri')"
expect 200
jq -e --arg id "$MOVIE_ID" '[.content[].id] | index($id) != null' "$TMP/body" >/dev/null || fail "the new movie is listed"

call show-details GET "/api/v1/shows/$SHOW_ID"
expect 200

call seats-no-token GET "/api/v1/shows/$SHOW_ID/seats"
expect 401

call seats GET "/api/v1/shows/$SHOW_ID/seats" "" -H "$(auth "$USER_TOKEN")"
expect 200
check "10 seats, all AVAILABLE" '(.seats | length) == 10 and all(.seats[]; .status == "AVAILABLE")'
SEATS_JSON="$(jq -c '[.seats[].seatId] | sort | .[:2]' "$TMP/body")"

call hold POST "/api/v1/shows/$SHOW_ID/holds" "$(jq -n --argjson s "$SEATS_JSON" '{seatIds: $s}')" \
  -H "$(auth "$USER_TOKEN")"
expect 201
HOLD_ID="$(json .holdId)"

IDEMPOTENCY_KEY="$(cat /proc/sys/kernel/random/uuid 2>/dev/null || uuidgen)"
CHECKOUT_BODY="$(jq -n --arg h "$HOLD_ID" '{holdId: $h, simulate: "SUCCESS"}')"
call checkout POST /api/v1/bookings "$CHECKOUT_BODY" -H "$(auth "$USER_TOKEN")" -H "Idempotency-Key: $IDEMPOTENCY_KEY"
expect 201
check "CONFIRMED with a ticket code" '.status == "CONFIRMED" and (.ticketCode | length) > 0'
BOOKING_ID="$(json .bookingId)"
[[ "$(header Idempotent-Replayed)" == "false" ]] || fail "Idempotent-Replayed: false on the first checkout"

call checkout-replay POST /api/v1/bookings "$CHECKOUT_BODY" -H "$(auth "$USER_TOKEN")" \
  -H "Idempotency-Key: $IDEMPOTENCY_KEY"
expect 201
[[ "$(header Idempotent-Replayed)" == "true" ]] || fail "Idempotent-Replayed: true on the replay"
[[ "$(json .bookingId)" == "$BOOKING_ID" ]] || fail "the replay returns the same booking"

call my-bookings GET /api/v1/bookings/me "" -H "$(auth "$USER_TOKEN")"
expect 200
jq -e --arg id "$BOOKING_ID" '[.content[].bookingId] | index($id) != null' "$TMP/body" >/dev/null ||
  fail "the booking is in my bookings"

call cancel POST "/api/v1/bookings/$BOOKING_ID/cancel" "" -H "$(auth "$USER_TOKEN")"
expect 200
check "CANCELLED" '.status == "CANCELLED"'

call seats-after-cancel GET "/api/v1/shows/$SHOW_ID/seats" "" -H "$(auth "$USER_TOKEN")"
expect 200
check "the seats are available again" 'all(.seats[]; .status == "AVAILABLE")'

# ---------------------------------------------------------------- 3. extra checks

echo "Extra checks"
call internal-hidden GET "/internal/v1/shows/$SHOW_ID" "" -H "$(auth "$USER_TOKEN")"
expect 404

call analytics-user GET /api/v1/analytics/revenue/daily "" -H "$(auth "$USER_TOKEN")"
expect 403

call analytics-admin GET /api/v1/analytics/revenue/daily "" -H "$(auth "$ADMIN_TOKEN")"
expect 200

call refresh POST /api/v1/auth/refresh "$(jq -n --arg r "$REFRESH_TOKEN" '{refreshToken: $r}')"
expect 200
NEW_REFRESH_TOKEN="$(json .refreshToken)"
[[ "$NEW_REFRESH_TOKEN" != "$REFRESH_TOKEN" ]] || fail "refresh rotates the refresh token"

call logout POST /api/v1/auth/logout "$(jq -n --arg r "$NEW_REFRESH_TOKEN" '{refreshToken: $r}')"
expect 204

call refresh-after-logout POST /api/v1/auth/refresh "$(jq -n --arg r "$NEW_REFRESH_TOKEN" '{refreshToken: $r}')"
expect 401

# Browser mode (X-Auth-Client: web), as the React app uses it: the refresh token lives only in an HttpOnly cookie.
# curl's cookie jar plays the browser's.
echo "Browser (cookie) mode"
JAR="$TMP/cookies"
WEB=(-H 'X-Auth-Client: web' -b "$JAR" -c "$JAR")
cookie_value() { header set-cookie | sed -n 's/^seatlock_refresh=\([^;]*\).*/\1/p'; }

call web-login POST /api/v1/auth/login \
  "$(jq -n --arg e "$USER_EMAIL" --arg p "$USER_PASSWORD" '{email: $e, password: $p}')" "${WEB[@]}"
expect 200
check "the body has an access token and no refresh token" '(.accessToken | length > 0) and (has("refreshToken") | not)'
SET_COOKIE="$(header set-cookie)"
for attribute in HttpOnly SameSite=Strict Path=/api/v1/auth; do
  [[ "$SET_COOKIE" == *"$attribute"* ]] || fail "the refresh cookie has $attribute"
done
WEB_COOKIE="$(cookie_value)"
[[ -n "$WEB_COOKIE" ]] || fail "login sets the refresh cookie"

call web-refresh POST /api/v1/auth/refresh "" "${WEB[@]}"
expect 200
check "the body has no refresh token" 'has("refreshToken") | not'
NEW_WEB_COOKIE="$(cookie_value)"
[[ -n "$NEW_WEB_COOKIE" && "$NEW_WEB_COOKIE" != "$WEB_COOKIE" ]] || fail "refresh rotates the cookie"

call web-logout POST /api/v1/auth/logout "" "${WEB[@]}"
expect 204
[[ "$(header set-cookie)" == *Max-Age=0* ]] || fail "logout deletes the cookie"

call web-refresh-after-logout POST /api/v1/auth/refresh "" -H 'X-Auth-Client: web' \
  -b "seatlock_refresh=$NEW_WEB_COOKIE"
expect 401
