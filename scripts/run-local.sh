#!/usr/bin/env bash
# Runs the five backend services locally from their built JARs, against the docker compose infra.
#
#   make infra-up && make build      # once: infrastructure + JARs
#   scripts/run-local.sh start       # (make run)    start all five, wait until each is ready
#   scripts/run-local.sh status      # (make status) pid + readiness of each
#   scripts/run-local.sh stop        # (make stop)   SIGTERM, i.e. graceful shutdown, like Kubernetes does
#   scripts/run-local.sh running     # exit 0 if any of them runs (`make app-up` refuses then), 1 if none
#
# - Secrets come from .env (exported for the services); any other variable you set is passed through too, e.g.
#   LOG_FORMAT=json scripts/run-local.sh start
# - The JARs are copied to .run/jars first, so `./mvnw clean ...` while they run cannot pull the files from under
#   them (that broke a running gateway in P6). Logs: .run/logs/<service>.log. Everything under .run/ is git-ignored.
# - No Spring profile anywhere: the catalog starts empty (CLAUDE.md decision 10). Create data as the admin, e.g. with
#   the "Admin setup" requests in docs/api.http.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RUN_DIR="$ROOT/.run"
SERVICES=(auth-service catalog-service booking-service notification-service gateway)
declare -A PORTS=([auth-service]=8081 [catalog-service]=8082 [booking-service]=8083 [notification-service]=8084 [gateway]=8080)
JAVA_OPTS="${JAVA_OPTS:--Xms64m -Xmx384m}"

pid_of() { cat "$RUN_DIR/pids/$1.pid" 2>/dev/null || true; }
alive() { local pid; pid="$(pid_of "$1")"; [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; }
ready() { curl -fsS --max-time 2 "http://localhost:${PORTS[$1]}/actuator/health/readiness" >/dev/null 2>&1; }

start() {
  [[ -f "$ROOT/.env" ]] || { echo "No .env: run 'make infra-up' first (it creates .env from .env.example)" >&2; exit 1; }
  mkdir -p "$RUN_DIR/jars" "$RUN_DIR/logs" "$RUN_DIR/pids"
  set -a; # shellcheck disable=SC1091
  . "$ROOT/.env"; set +a

  for svc in "${SERVICES[@]}"; do
    if alive "$svc"; then
      echo "$svc already running (pid $(pid_of "$svc"))"
      continue
    fi
    local jar
    jar="$(ls "$ROOT/$svc"/target/"$svc"-*.jar 2>/dev/null | grep -v -- '-plain' | head -1 || true)"
    [[ -n "$jar" ]] || { echo "No JAR for $svc: run 'make build' first" >&2; exit 1; }
    cp "$jar" "$RUN_DIR/jars/$svc.jar"
    # shellcheck disable=SC2086
    nohup java $JAVA_OPTS -jar "$RUN_DIR/jars/$svc.jar" > "$RUN_DIR/logs/$svc.log" 2>&1 &
    echo $! > "$RUN_DIR/pids/$svc.pid"
    echo -n "Starting $svc (pid $!, port ${PORTS[$svc]}) "
    for _ in $(seq 1 90); do
      if ready "$svc"; then echo " ready"; continue 2; fi
      alive "$svc" || { echo " exited: see $RUN_DIR/logs/$svc.log" >&2; exit 1; }
      echo -n "."; sleep 1
    done
    echo " not ready after 90 s: see $RUN_DIR/logs/$svc.log" >&2
    exit 1
  done
  echo "All services ready. Gateway: http://localhost:8080 (Swagger UI: http://localhost:8080/swagger-ui.html)"
}

stop() {
  # Reverse order: the gateway stops taking traffic first
  for (( i=${#SERVICES[@]}-1; i>=0; i-- )); do
    local svc="${SERVICES[$i]}"
    if ! alive "$svc"; then
      rm -f "$RUN_DIR/pids/$svc.pid"
      continue
    fi
    local pid; pid="$(pid_of "$svc")"
    echo -n "Stopping $svc (pid $pid) "
    kill -TERM "$pid"
    # Graceful shutdown waits up to 20 s for in-flight requests (spring.lifecycle.timeout-per-shutdown-phase)
    for _ in $(seq 1 30); do
      kill -0 "$pid" 2>/dev/null || { echo " stopped"; rm -f "$RUN_DIR/pids/$svc.pid"; continue 2; }
      echo -n "."; sleep 1
    done
    echo " still running after 30 s, killing" >&2
    kill -KILL "$pid" 2>/dev/null || true
    rm -f "$RUN_DIR/pids/$svc.pid"
  done
}

status() {
  for svc in "${SERVICES[@]}"; do
    if alive "$svc"; then
      if ready "$svc"; then state="ready"; else state="NOT READY"; fi
      printf '  %-22s pid %-8s :%s  %s\n' "$svc" "$(pid_of "$svc")" "${PORTS[$svc]}" "$state"
    else
      printf '  %-22s stopped\n' "$svc"
    fi
  done
}

# Exit 0 if at least one local service runs, else 1. The containers (docker-compose.app.yml) use the same databases,
# Redis and Kafka consumer groups, so both copies must never run at once.
running() {
  for svc in "${SERVICES[@]}"; do
    if alive "$svc"; then return 0; fi
  done
  return 1
}

case "${1:-}" in
  start) start ;;
  stop) stop ;;
  status) status ;;
  running) running ;;
  *) echo "usage: $0 start|stop|status|running" >&2; exit 2 ;;
esac
