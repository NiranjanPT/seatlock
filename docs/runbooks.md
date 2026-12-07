# SeatLock runbooks

One section per alert. Every Slack message in **#seatlock-alerts** links here ("what to do"). The alerts are defined
in seatlock-gitops `charts/seatlock/templates/monitoring/prometheusrule.yaml` and unit-tested there
(`tests/rules/`, `promtool test rules`). Alertmanager config: seatlock-gitops `monitoring/kube-prometheus-stack.yaml`.

**Severity**
- `critical`: users are affected now, or data is at risk. Act now.
- `warning`: degraded or heading for trouble. Act within the hour.
- `info` (kube-prometheus-stack defaults only): never sent to Slack.

**Common tools** (namespace `seatlock-dev` unless noted):

```bash
make status                                  # everything, with a red line if ArgoCD self-heal is paused
make monitoring-status                       # targets up/down, firing alerts, Slack counters, Loki
kubectl -n seatlock-dev get pods             # restarts, readiness
kubectl -n seatlock-dev logs deploy/<svc> --since=15m | jq -c 'select(.level != "INFO")'
kubectl -n monitoring port-forward svc/prometheus-operated 9090     # Prometheus UI (no Ingress on purpose)
kubectl -n monitoring port-forward svc/alertmanager-operated 9093   # Alertmanager UI: silences
```

- **Grafana** (https://grafana.seatlock.local, folder "SeatLock"): Overview (RED), Booking business, JVM, Kafka &
  outbox, Infrastructure, Logs.
- **One request across every service:** the Logs dashboard, by correlationId. That id is the "Ref" in the app's error
  toast and the `X-Correlation-Id` response header.

**Changing something by hand.** ArgoCD's self-heal undoes `kubectl scale/edit` within seconds. For a deliberate
change (an incident, a drill), run `make argocd-pause REASON="..."` first and `make argocd-resume` afterwards; resume
re-applies git and checks that nothing drifted. A real fix goes through git (seatlock-gitops), never through kubectl.

**Silencing** a known, accepted alert (planned work): in the Alertmanager UI, with an end time and a comment. Never
delete or weaken a rule to make it quiet.

---

## SeatlockServiceDown
**Meaning:** a service's pod exists, but Prometheus has not been able to scrape `/actuator/prometheus` for 1 minute.
It is crashed, hung (for example a long GC or a deadlock) or not listening.
**Impact:** the service's requests fail or time out. The gateway answers 503 for its routes.
**First checks:**
- `kubectl -n seatlock-dev get pods -l app.kubernetes.io/name=<svc>`: restarts, readiness.
- `kubectl -n seatlock-dev describe pod <pod>`: events, probe failures.
- Its logs (Grafana Logs, app = `<svc>`, level ERROR/WARN).
- The JVM dashboard: heap at its maximum, GC time near 100 %.

**Likely causes:**
- Out of memory (see PodOOMKilled).
- A dependency failing at startup: database or Kafka.
- A bad image after a deploy.

**Fix:**
- Bad deploy: roll back with `git revert` of the image bump in seatlock-gitops.
- Memory: raise the limit in `values.yaml` (and the JVM follows, MaxRAMPercentage=50).
- Dependency: fix it first.

**Resolves:** when scrapes succeed again.

## SeatlockServiceMissing
**Meaning:** Prometheus has had **no** target for the service for 2 minutes: no pod is running, or the
ServiceMonitor no longer selects its Service.
**Impact:** the whole service is gone (the gateway answers 503 for its routes).
**First checks:**
- `kubectl -n seatlock-dev get deploy,pods -l app.kubernetes.io/name=<svc>`: replicas 0? Pods Pending?
- `make status`: is ArgoCD self-heal paused (red line)? Someone may have scaled it down.
- `kubectl -n argocd get applications`: OutOfSync or Degraded?
- `kubectl -n seatlock-dev get events --sort-by=.lastTimestamp | tail`

**Likely causes:**
- Scaled to 0 (drill or by hand while paused).
- Pods unschedulable (memory).
- An ImagePullBackOff (Nexus down or not attached: `make k8s-up`).
- A label change that broke the ServiceMonitor selector.

**Fix:**
- `make argocd-resume` restores the replica count from git.
- Otherwise, fix the cause from the events.

**Drill:** `make drill-service S=catalog-service`.
**Resolves:** when a target is scraped again.

## RedisDown
**Meaning:** redis-exporter cannot reach Redis (`redis_up == 0` for 1 minute).
**Impact:** degraded, not down. That is the design: every Redis use has a circuit breaker and a fallback.
- **Seat holds** use the database guard only: the `@Version` optimistic lock still prevents double booking, under more
  database load.
- **The catalog** reads the database instead of its cache.
- **The gateway rate limiter fails open:** no limits at all, the login brute-force limit included. RateLimiterFailOpen
  is inhibited while RedisDown fires, because this alert already explains it.
- **Live seat updates** (STOMP fan-out over pub/sub) stop between replicas.

**First checks:**
- `kubectl -n seatlock-dev get pods -l app.kubernetes.io/name=redis`
- `kubectl -n seatlock-dev describe pod <redis pod>`: OOMKilled (maxmemory 96 MB, noeviction), probe failures.
- The Infrastructure dashboard: Redis memory against maxmemory.

**Likely causes:**
- The pod was killed or restarted (no persistence, by design: locks live 5 minutes and the database is the source of
  truth).
- Memory full: noeviction refuses writes.
- The node is out of memory.

**Fix:**
- Get the pod running.
- If memory was full: raise `infra.redis.maxmemory` together with the limit, in git.
- After a restart nothing needs repair: holds are re-checked against the database, and the sweeper expires stale
  holds.

**Drill:** `make drill-redis`.
**Resolves:** when the exporter reaches Redis again.

## RedisCircuitBreakerOpen
**Meaning:** a service's `redis` circuit breaker has not been **closed** for 1 minute, so the service is skipping
Redis.
- **Why "not closed":** while Redis stays down, the breaker cycles open → half-open (after 10 s) → open. An alert on
  `state="open"` alone would keep restarting its 1-minute timer.
- **The other trigger:** the breaker also opens when Redis is **slow** (slow-call threshold: 250 ms in gateway and
  catalog, 1 s in booking) while it is still up.

**Impact:** that service runs on its fallback (see RedisDown).
**First checks:**
- Is RedisDown firing too? Then this is the same incident.
- If not, Redis is up but slow or erroring: check its commands/s and memory on the Infrastructure dashboard, and the
  service's WARN log "Redis circuit breaker redis → OPEN".

**Likely causes:**
- Redis down.
- Redis overloaded or at maxmemory (writes refused).
- Network trouble between the pod and Redis.

**Fix:**
- Fix Redis.
- The breaker closes by itself: after 10 s it lets 2 trial calls through, and closes when they succeed. **A breaker
  with no traffic stays half-open until the next request**, so the alert resolves on the first calls after recovery.

**Resolves:** when the breaker is closed again.

## RateLimiterFailOpen
**Meaning:** in the last 5 minutes the gateway let requests through **without a rate-limit check**, because Redis was
unreachable (`seatlock_gateway_rate_limit_total{outcome="fail_open"}`).
**Impact:** security. Brute force on login and seat hoarding are not limited while this lasts. It is a documented
trade-off: availability over limiting during a Redis outage.
**First checks:**
- RedisDown or RedisCircuitBreakerOpen (gateway).
- On the Overview dashboard, "Rate-limit decisions": who is sending the traffic?

**Fix:**
- Fix Redis.
- If abuse is visible meanwhile, block it at the ingress (an allow/deny list).

**Resolves:** 5 minutes after the last unchecked request.

## SeatlockHigh5xxRatio
**Meaning:** more than 5 % of a service's requests answered 5xx for 5 minutes. It only counts above 3 requests a
minute, so one error in a quiet minute does not page.
**Impact:** users see errors.
**First checks:**
- The Overview dashboard: which service, and since when? Did a deploy happen (ArgoCD history)?
- Grafana Logs: app = that service, level ERROR. Open a line, then follow its correlationId through every service.
- The gateway's 503s: is a backend down (ServiceDown/Missing)?

**Likely causes:**
- A bad deploy.
- A dependency down: the database, catalog for booking, Kafka.
- Timeouts: booking → catalog has connect/read timeouts.

**Fix:**
- A bad deploy: `git revert` the image bump.
- A dependency: fix it first.

**Resolves:** when the ratio drops below 5 %.

## SeatlockHighP95Latency
**Meaning:** a service's 95th-percentile latency has been above 1 s for 10 minutes. It is computed from the shared
SLO buckets: 25 ms … 10 s, `common/src/main/resources/seatlock-metrics.yml`.
**Impact:** a slow app, and timeouts upstream.
**First checks:**
- The JVM dashboard: GC time, heap, CPU (throttled at the 1-CPU limit?), Hikari "waiting".
- Infrastructure: PostgreSQL connections and transactions per second.
- Is the HPA at its maximum (booking)?

**Likely causes:**
- Load beyond capacity.
- Database contention.
- GC pressure from a too-small heap.
- Redis slow (see RedisCircuitBreakerOpen).

**Fix:**
- Scale out, through git: HPA max or replicas.
- Raise memory or CPU limits, through git.
- Fix the slow query.

**Resolves:** below 1 s.

## GatewayHighP95Latency
**Meaning:** the p95 latency of a gateway route, the backend's time included, has been above 1 s for 10 minutes.
- The WebSocket route `booking-ws` is excluded: its "request" lasts the whole session.
- Why per route: the gateway records proxied calls as `uri=UNKNOWN` in `http_server_requests`, so they are measured
  in `spring_cloud_gateway_requests`.

**First checks:**
- Which route maps to which backend? See SeatlockHighP95Latency for that backend.
- If only the gateway is slow, look at its own JVM.

**Resolves:** below 1 s.

## CheckoutSlow
**Meaning:** the checkout saga's p95 has been above 3 s for 10 minutes. The saga is the hold check, the payment and
the confirm (`seatlock_checkout_duration_seconds`, without replays).
**Impact:** holds expire after 5 minutes, so a slow checkout becomes a failed booking.
**First checks:**
- The Booking dashboard: checkout p95 by outcome.
- booking-service logs around checkouts (correlationId).
- Payment latency (the mock's `mock-latency`).
- Database row locks (`@Version` conflicts).

**Resolves:** below 3 s.

## OutboxBacklogOld
**Meaning:** the oldest event waiting in booking-service's transactional outbox is more than 60 s old, for 2 minutes.
Normally it is under 1 s.
**Impact:** confirmation, cancellation and failure emails are delayed. Nothing is lost: the event is in the same
database transaction as the booking, and the relay retries.
**First checks:**
- The Kafka & outbox dashboard: pending count, oldest age, publish failures.
- booking-service logs for `outbox`/Kafka errors.
- Is Kafka up? (Infrastructure dashboard: Kafka brokers.)

**Likely causes:**
- Kafka down or unreachable.
- A topic missing (auto-create is off: the services create their topics at startup).
- One poison event failing every time: the relay stops at the first failure in a batch.

**Fix:**
- Bring Kafka back. The relay catches up by itself (SKIP LOCKED batches, every 500 ms).
- A poison event: inspect `outbox_events.last_error` in bookingdb.

**Resolves:** when the backlog drains.

## NotificationDeadLetters
**Meaning:** notification-service gave up on an event after every retry, and wrote it to `<topic>.DLT` in the last
10 minutes. Retries: 3 attempts with exponential backoff; invalid events are not retried.
**Impact:** those customers got **no email** (for example no ticket confirmation).
**First checks:**
- Grafana Logs: app = notification-service, level WARN, "dead-lettered". The correlationId shows the original
  booking.
- Is Mailpit/SMTP up? The Kafka & outbox dashboard shows "emails failed".

**Likely causes:**
- The SMTP server is down.
- A malformed event (a deserialisation error).
- A template bug.

**Fix:**
- Fix the cause.
- The dead-lettered events stay in the DLT topic: **that is the point of a DLT**, nothing is dropped silently. Replay
  them after the fix by re-publishing to the main topic (the consumer is idempotent by eventId, so a replay never sends
  an email twice). There is no replay tool yet: that is a P18/stretch item.

**Drill:** `make drill-dlt`.
**Resolves:** 10 minutes after the last dead letter. The event itself stays in the DLT until it is replayed.

## KafkaConsumerLag
**Meaning:** the consumer group `notification-service` has had more than 100 unread messages on a topic for
5 minutes. This is the broker's view (kafka-exporter), so it stays visible while the consumer is down.
**Impact:** delayed emails.
**First checks:**
- Is notification-service running (ServiceDown/Missing)?
- Its logs: retries in progress? A stuck partition (an `EventInProgressException` backoff)?
- The Kafka & outbox dashboard: lag by topic, client view against broker view.

**Fix:**
- Restore the consumer. It catches up by itself.
- If the lag keeps growing under normal load, scale it (3 partitions per topic: up to 3 consumers are useful).

**Resolves:** when the lag drops to 100 or below.

## RefundsPending
**Meaning:** a checkout was charged but then failed, and its refund has not completed for 5 minutes
(`seatlock_refunds_pending`).
**Impact:** a customer was charged for nothing. Money is at risk.
**First checks:**
- booking-service logs, "refund" (correlationId).
- `seatlock_refund_failures_total` on the Booking dashboard.

**Fix:** the recovery job retries refunds. If it keeps failing, fix the payment provider or issue the refund by hand,
then mark it done.

**Resolves:** when no refund is pending.

## PodRestarting
**Meaning:** a container in `seatlock-dev` or `monitoring` restarted more than twice in 15 minutes.
**First checks:**
- `kubectl -n <ns> describe pod <pod>`: Last State (the reason and exit code), the probe events.
- `kubectl -n <ns> logs <pod> --previous`: the crash.

**Likely causes:**
- OOMKilled (see below).
- A failing liveness probe: the JVM is hung, or it starts too slowly. The startupProbe allows 3 minutes.
- A dependency missing at startup.

**Resolves:** 15 minutes after the last restart.

## PodOOMKilled
**Meaning:** a container hit its memory limit and the kernel killed it, in the last 15 minutes.
**Impact:** a restart (requests in flight fail). Repeated kills turn into a crash loop.
**First checks:**
- The JVM dashboard, "Container memory vs limit".
- Heap against non-heap: the JVM heap is 50 % of the limit, so the rest is metaspace, threads and buffers.
- The node's memory: the minikube node is capped at 7 GiB (Infrastructure, "Memory per namespace").

**Fix:**
- Raise the container limit in git (the heap follows).
- Or find the leak: a growing old gen after GC.

**Resolves:** 15 minutes after the kill.

## HpaAtMax
**Meaning:** booking-service's HPA has been at its maximum (2 replicas) for 15 minutes.
**Impact:** no headroom: more load means more latency.
**Fix:** check that the load is legitimate (gateway rate limits), then raise `maxReplicas` in git, if the node has
memory for it.

**Resolves:** when replicas drop below the maximum.

## HpaMetricsUnavailable
**Meaning:** the HPA has had no CPU metrics for 10 minutes (ScalingActive=False).
- **The normal case:** for the first minute or two after a rollout, the new pod has no sample yet. ArgoCD shows that
  as Progressing (P14 F15).
- **This alert:** it catches the case that does not heal.

**Impact:** booking-service **will not scale** under load.
**First checks:**
- `kubectl -n kube-system get pods -l k8s-app=metrics-server`
- `kubectl top pods -n seatlock-dev`
- `kubectl -n seatlock-dev describe hpa booking-service`

**Fix:** restore metrics-server (`minikube addons enable metrics-server`).

**Resolves:** when the HPA computes again.

## HostDiskLow
**Meaning:** less than 8 GiB free on the node's `/`. On minikube (docker driver) that is the **host's** disk: this is
the project's 8 GB stop rule as an alert.
**Impact:** minikube's kubelet has disk-pressure eviction switched off, so a full disk breaks things without warning:
image pulls, PostgreSQL, Kafka, Prometheus' TSDB.
**First checks:**
- `df -h /`
- `docker system df`
- `minikube ssh -- sudo du -sh /var/lib/containerd`

**Fix:**
- Remove unused images, by name and with approval (never a global prune).
- Or lower retention (Prometheus `retentionSize`, Loki `retention_period`).

**Resolves:** above 8 GiB.

## PVCFillingUp
**Meaning:** a PersistentVolumeClaim has less than 15 % free.
**Note:** minikube's hostPath provisioner does not report volume stats, so this alert has no data there. It works
with CSI volumes, for example EBS on EKS.
**Fix:**
- Lower the retention of whatever writes there.
- Or expand the PVC, if the StorageClass allows it.

**Resolves:** above 15 %.
