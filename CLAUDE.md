# SeatLock — project context for Claude Code

SeatLock is a distributed movie/event ticket booking platform built as a portfolio project
to demonstrate industry-level **Java + DevOps** skills. The owner (Niranjan, B.Tech CSE student)
must be able to explain every design decision in interviews — prefer clear, conventional,
well-commented code over clever code. Deadline: 7 Dec 2026.

## Repositories (all under github.com/NiranjanPT)
| Repo | Purpose | Local path |
|---|---|---|
| `seatlock` | Application monorepo (this repo) | `~/projects/seatlock` |
| `seatlock-gitops` | Helm chart + per-env values watched by ArgoCD | `~/projects/seatlock-gitops` |
| `seatlock-jenkins-lib` | Jenkins Shared Library (`vars/*.groovy`) | `~/projects/seatlock-jenkins-lib` |

## Architecture
```
React (Vite+TS) ──► Spring Cloud Gateway (JWT, rate limit, CORS) ──► auth-service
                                                                 ├─► catalog-service
                                                                 ├─► booking-service (REST + STOMP WebSocket)
                                                                 └─► (notification-service has no public API)
booking-service ──REST (internal, direct)──► catalog-service   (seat layout + prices, cached)
booking-service ──Kafka──► notification-service ──SMTP──► Mailpit (local)
Redis: seat locks (SET NX EX), catalog cache, gateway rate limit, WebSocket fan-out (pub/sub)
PostgreSQL: one instance, one database per service (authdb, catalogdb, bookingdb)
Object storage: MinIO locally, AWS S3 in the cloud (movie posters)
```

## Stack (use these; pick latest mutually compatible patch versions)
- **Java 25**, **Spring Boot 4.x**, Spring Cloud release train compatible with Boot 4.x (verify!)
- Maven multi-module with **Maven Wrapper** (`./mvnw`), parent POM manages versions
- Spring Web, Spring Security 6/7 + JWT (jjwt or nimbus), Spring Data JPA, Flyway, Validation,
  Spring Kafka, Spring Data Redis, Spring WebSocket (STOMP), Actuator + Micrometer Prometheus,
  springdoc-openapi, MapStruct, Lombok (optional — keep usage light)
- Tests: JUnit 5, Mockito, AssertJ, **Testcontainers** (PostgreSQL, Redis, Kafka)
- Frontend: React + TypeScript + Vite, Tailwind CSS, React Router, TanStack Query, Zustand,
  Axios (JWT refresh interceptor), React Hook Form + Zod, @stomp/stompjs, Recharts, qrcode.react,
  Vitest + React Testing Library, Playwright

## Modules & ports
| Module | Port | DB |
|---|---|---|
| `common` (shared DTOs, Kafka event records, error model, JWT utils) | — | — |
| `gateway` | 8080 | — |
| `auth-service` | 8081 | authdb |
| `catalog-service` | 8082 | catalogdb |
| `booking-service` | 8083 | bookingdb |
| `notification-service` | 8084 | — |
| `frontend` | 5173 (dev) / 8080 in the nginx container, published on 127.0.0.1:8088 (`make app-up`) | — |

Local infra (`docker-compose.yml` at repo root): PostgreSQL 5432, Redis 6379, Kafka 9092 (KRaft, single node),
Kafka UI 8086, Mailpit SMTP 1025 / UI 8025, MinIO 9002 (API) / 9003 (console).
**Do not use ports 8090, 8091, 8092, 9000** (Jenkins, Nexus UI, Nexus Docker registry, SonarQube run there). The host has 16 GB RAM — keep
container memory modest.

## Domain rules (must be implemented exactly)
- Seat states: AVAILABLE → HELD (5 min) → BOOKED, or HELD → AVAILABLE on expiry/cancel/payment failure.
- **Double-booking prevention, two layers:** Redis lock `SET seat:{showId}:{seatId} {holdId} NX EX 300`
  + JPA `@Version` optimistic locking on the seat/booking row. Release and sweep delete the key only via a
  Lua compare-and-delete (`if GET == holdId then DEL`), so a hold can never free another hold's lock.
  Include a test firing 100 parallel hold requests at one seat → exactly 1 success.
- Expired holds release automatically (scheduled sweeper; Redis keyspace events optional).
- Every seat state change is broadcast over STOMP topic `/topic/shows/{showId}/seats`; with multiple
  booking-service replicas, fan out through Redis pub/sub so all clients get every update.
- Checkout is a **Saga**: hold → mock payment (success/failure chosen by request) → confirm; on failure
  compensate (release seats, booking = FAILED). Publish Kafka events `booking.confirmed`,
  `booking.cancelled`, `booking.failed`; notification-service consumes, sends email, retries, then DLT.
- Roles: USER, ADMIN. Admin: CRUD movies/theatres/screens/shows, seat-layout builder with categories
  (SILVER/GOLD/RECLINER + price), poster upload (presigned URL), analytics (bookings/day, revenue/show, occupancy %).

## Decisions (approved 4 Dec 2026 — follow these)
1. **Gateway routes:** RESTful nested paths. Booking routes `/api/v1/shows/*/seats/**` and `/api/v1/shows/*/holds/**`
   have higher priority (lower `order`) than catalog's `/api/v1/shows/**`; a gateway test proves each path's target.
2. **`seat_hold` table:** id, userId, showId, expiresAt, status `ACTIVE|RELEASED|EXPIRED|CONVERTED`, createdAt, version;
   `ShowSeat.holdId` references it.
3. **Redis lock value is `{holdId}`** (not userId), `SET NX EX 300`; release/sweep use Lua compare-and-delete.
   Key = `seat:{<showId>}:<seatId>` with **literal braces** around the show id (Redis Cluster hash tag: one slot per
   show, so the multi-seat Lua scripts stay cluster-safe). Approved 4 Dec 2026 (P3).
4. **booking → catalog over REST:** `RestClient` to catalog's internal endpoints directly (not via gateway), base URL
   from env var, connect/read timeouts, layout + prices cached.
5. **JWT access token carries `email` and `name` claims;** booking copies them into Kafka events. notification never calls auth.
6. **Defence in depth:** gateway validates JWT (+ rate limits) and every service re-validates it with the shared
   `JWT_SECRET` (HS256); `X-User-*` headers are never trusted alone. `common` stays framework-neutral
   (pure JWT parse/verify, DTOs, constants — no Spring Web/WebFlux dependencies).
7. **Gateway = Spring Cloud Gateway WebFlux variant** with `RedisRateLimiter`.
8. **MinIO is built from source** (`infra/minio/Dockerfile`, tag `RELEASE.2025-10-15T17-29-55Z` → image `seatlock/minio:2025-10-15`)
   because upstream images are no longer pullable; Testcontainers uses this same image via `GenericContainer`, never `minio/minio`.
9. **Versioned cache names:** every Redis cache name carries a schema version, `<name>:v<N>` (e.g. `show-seating:v2` →
   keys `catalog::show-seating:v2::<id>`). Bump N in the same commit that changes the cached type's JSON shape (field
   added/removed/renamed/retyped): new code then never reads entries written by old code, and old entries just expire
   by TTL. No "flush Redis on deploy" step. In-process caches (booking's Caffeine) need no version. Approved 4 Dec 2026 (P7).
10. **No seed/demo data in any environment, including local.** Every environment starts empty except the bootstrap admin
    (`ADMIN_EMAIL`/`ADMIN_PASSWORD`), who creates theatre → screen + seat layout → movie + poster → show via the API.
    Tests, `scripts/smoke.sh`, Playwright and k6 create their own data via the API and clean it up. Approved 4 Dec 2026 (P7).
11. **Browser auth = HttpOnly refresh cookie + in-memory access token, same origin.** With header `X-Auth-Client: web`,
    auth's login/refresh set the refresh token as cookie `seatlock_refresh` (HttpOnly, SameSite=Strict,
    Path=/api/v1/auth, Max-Age = refresh TTL, `Secure` from `REFRESH_COOKIE_SECURE`) and leave it out of the body;
    refresh/logout read the cookie. Without the header (API mode) nothing changes and cookies are ignored. The SPA keeps
    the access token in memory only, refreshes single-flight (one shared promise per tab + Web Locks across tabs) and is
    served from the API's origin (Vite proxy locally, nginx in containers: relative `/api` URLs, no CORS). Approved
    5 Dec 2026 (P8). Rotation keeps reuse detection, with a **reuse grace**: a just-rotated token is accepted ONCE within
    `REFRESH_REUSE_GRACE` (10s; 0s = off) via an atomic SQL compare-and-set, answered with a fresh successor in the same
    family (only hashes are stored); a second or later reuse revokes the family. Approved 10 Dec 2026 (P16 F-J1).
12. **CI publishes to Nexus; Trivy gates on fixable CRITICAL.** Maven artifacts (snapshots on main, releases on tags
    `vX.Y.Z`) and the six images go to the local Nexus (`localhost:8092/seatlock/<name>:<sha>` + `:main-latest` /
    `:<version>`) and, since P16, to ECR. Trivy fails the build only on CRITICAL with a fix available (HIGH/unfixed are
    reported), Dependency-Check at CVSS >= 9; ignores/suppressions only with a written reason. Two SonarQube projects
    (`seatlock-backend`, `seatlock-frontend`) on the gate "SeatLock way". Approved 6 Dec 2026 (P13).
13. **Kubernetes = GitOps.** The chart `charts/seatlock` lives in `seatlock-gitops`; ArgoCD (app-of-apps
    `seatlock-root` → `seatlock-dev`, auto-sync, prune, self-heal) deploys it; nobody runs `kubectl apply`/`helm install`
    for the app. CI's "Deploy dev (gitops)" commits the image tag (a sha, never `main-latest`) to `values-dev.yaml`;
    rollback = `git revert`. The prod approval (`input`, 15 min, `agent none`): approved = tag `prod-<sha>` in ECR + commit
    the sha to `values-aws.yaml` (ArgoCD app `seatlock-prod`); rejected/timed out = recorded, nothing deployed. AWS = k3s on
    one EC2 node only (EKS dropped, P16 F2). Secrets never in git: the chart names existing Secrets (`make k8s-secrets`/`k8s-tls` on minikube; External
    Secrets on AWS, Decision 14). Dev images from Nexus as `nexus:8092` (Nexus joins the minikube network; `--insecure-registry` for that name
    only); TLS by mkcert on `seatlock.local` (+ `s3.`, `argocd.`, `mail.`); ingress-nginx addon on minikube despite its
    March 2026 retirement (local only; Traefik on k3s in P16). NetworkPolicies in the chart, off on minikube (kindnet
    does not enforce them), on for k3s. Renovate opens PRs; `renovate/*` branches are built in Jenkins by hand only.
    Approved 6 Dec 2026 (P14).
14. **Secrets on AWS = SSM Parameter Store + External Secrets Operator** (not Secrets Manager: standard parameters are
    free). `/seatlock/prod/{jwt-secret,db-username,db-password,admin-email,admin-password}` (SecureString, key
    `aws/ssm`), written by Terraform `stacks/secrets` (own state) with write-only `value_wo` + ephemeral variables, so no
    value is in any state or plan; rotation = new value in `~/.config/seatlock/aws/` + `secret_versions` + 1 (a commit
    without the value), `make aws-secrets-apply` → `aws-secrets-sync` → `secrets.<name>.revision` + 1 in
    `values-aws.yaml` (ArgoCD rolls only that Secret's consumers; no Reloader). ESO 2.15.0 (ArgoCD app
    `external-secrets`, one pod, no webhook) reads with the instance profile; ClusterSecretStore `aws-parameter-store`
    limited to `seatlock-prod`; the node role reads `/seatlock/prod/*` only and only from the Elastic IP
    (`aws:SourceIp`). ExternalSecrets render the unchanged `seatlock-{jwt,db,admin}` (`creationPolicy: Owner`,
    `deletionPolicy: Retain`, ArgoCD `Prune=false`, refresh 1h). auth syncs a changed `ADMIN_PASSWORD` to the bootstrap
    admin at startup and ends the admin's sessions. Ansible writes no app Secret (fallback `seatlock_secrets_from_ansible`).
    minikube keeps `make k8s-secrets`. `make aws-secrets-check` prints OK/FAIL only. Approved 16 Dec 2026 (P17).

## Conventions
- Package root `com.seatlock.<service>`; layers: `api` (controllers, DTOs) / `domain` / `service` / `repository` / `config`.
- REST: `/api/v1/...`; errors via `@RestControllerAdvice` returning RFC 7807 `ProblemDetail`.
- Validate all request DTOs (`@Valid`). Map with MapStruct. No entity leaks through controllers.
- Config from env vars with sensible local defaults (`${DB_URL:jdbc:postgresql://localhost:5432/authdb}`).
  **Never hard-code or commit secrets.** JWT secret via `JWT_SECRET`.
- Every request gets a correlation ID (`X-Correlation-Id`) propagated through gateway, services and Kafka headers; log it.
- Actuator: expose `health`, `info`, `prometheus`; liveness/readiness probes enabled.
- Custom metrics: `seatlock_seat_holds_active`, `seatlock_bookings_total{status}` (+ P15: outbox oldest-event age,
  `seatlock_gateway_rate_limit_total{policy,outcome}`; latency histograms with 9 shared SLO buckets,
  `common/.../seatlock-metrics.yml`). Labels only from closed sets: never user/seat/hold/request ids.
- Write tests with every feature. `./mvnw verify` must pass before every commit.
- Commit in small steps with Conventional Commits (`feat(booking): ...`).

## CI/CD facts (used by Jenkinsfile / Helm / Terraform)
- Dev tools as code in `devtools/` (compose project `seatlock-devtools`, network `seatlock-devtools` pinned to 172.20.0.0/16 =
  SonarQube's webhook allow-list, checked by `scripts/sonar-webhook-check.sh` in `make status` (P15 F14); `make devtools-up`;
  one-time secrets: `scripts/ci-bootstrap.md`). Jenkins and Nexus reuse the volumes of the old `~/devops-tools` setup.
- Jenkins `seatlock/jenkins:2.580.3` (127.0.0.1:8090, plugins pinned in `devtools/jenkins/plugins.txt`, JCasC in
  `devtools/jenkins/casc/casc.yaml`, 1 executor) → multibranch jobs `seatlock` and `seatlock-gitops` (scan every 2 min,
  no webhook; `renovate/*` branches discovered but built by hand only: plugin basic-branch-build-strategies), Shared
  Library `seatlock-lib` = repo `seatlock-jenkins-lib` (the Jenkinsfile pins a tag, currently `v1.2.2`; upgrade = tag the
  library, bump the pin), job `seatlock-jenkins-lib` tests it (main only). A job created by JCasC at startup may need
  one Jenkins restart before its periodic scan runs (P14 F20).
- Build agents (containers on the controller, docker.sock): `maven:3.9.16-eclipse-temurin-25`,
  `node:24.23.0-alpine3.25`, `sonarsource/sonar-scanner-cli:12.5.0.4351_8.5.0`, Trivy `aquasec/trivy:0.76.2` by digest.
  Jenkins container has Docker CLI + AWS CLI.
- Inside the network: SonarQube `http://sonarqube:9000` (server name `sonar`, Community 26.12 on PostgreSQL), Nexus
  `http://nexus:8081` (`maven-releases`, `maven-snapshots`, `maven-central`, `maven-public`; Docker hosted
  `seatlock-docker` on `localhost:8092`). Maven settings = Jenkins managed config file `seatlock-maven-settings`
  (mirror → maven-public, credentials injected from `nexus-deploy`; no settings.xml with passwords in git).
  Nexus resolves Maven Central through public DNS (`dns: 1.1.1.1, 8.8.8.8` in the devtools compose).
- Frontend image base: official `nginx:<stable>-alpine` pinned by tag **and** digest, made unprivileged in
  `frontend/Dockerfile` (uid 101, port 8080). Skipping tests needs `-DskipTests -DskipITs` (Failsafe 3.6.x ignores
  `-DskipTests`).
- Jenkins credential IDs: `github-creds` (read), `github-gitops-push` (fine-grained, seatlock-gitops only, Contents
  read+write: gitopsBump), `nexus-deploy` (Nexus user `seatlock-ci`), `sonar-token` (user
  `jenkins-ci`), `sonar-webhook-secret`, `nvd-api-key`, `slack-token` (channel `#seatlock-ci`), `aws-access-key-id` /
  `aws-secret-access-key` (IAM user `jenkins-ci`, only policy `seatlock-ci-ecr-push`; PowerUser detached 14 Dec); unused: `nexus-creds` (Nexus admin), `dockerhub-creds`.
- AWS region **ap-southeast-2**, account 969788248493.
  ECR: `969788248493.dkr.ecr.ap-southeast-2.amazonaws.com/seatlock/{gateway,auth-service,catalog-service,booking-service,notification-service,frontend}`.
  Terraform state bucket `seatlock-tfstate-969788248493`; EC2 key pair `seatlock-aws` (= `~/.ssh/seatlock-aws_ed25519`;
  the old `seatlock-key` is the user's personal key, unused).
- Pipeline (P13 + P14 + P16), top level `agent none`, timeout 150 min: stage **CI** (`agent any`): checkout & version →
  [backend unit tests ∥ frontend ∥ Infra checks (only if `infra/**` changed: terraform fmt/validate, ansible syntax)] → backend ITs → [SonarQube backend + gate, frontend + gate ∥ OWASP Dependency-Check] → publish Maven
  (main/tags) → Docker build → Trivy (fail on fixable CRITICAL) → push to Nexus **and ECR** (main/tags; one image at a time, 5 attempts, ECR blob
  mounting) → **Deploy dev (gitops)**
  (main: yq `mikefarah/yq:4.54.3` by digest sets `.global.image.tag` in `charts/seatlock/values-dev.yaml`, commit
  `chore(dev): seatlock <sha>`, push, 3 attempts) → post: reports, summary, Slack (with the gitops commit). Then stage
  **Prod approval** (main, `agent none`, 15 min, approver `niranjan03`; approved/rejected/timed out are recorded, the
  build stays green); "approved" tags `prod-<sha>` in ECR and bumps `values-aws.yaml`. Per build ~4 GB disk headroom
  (Trivy tarballs + image tags): keep >= 8 GB free.
- Kubernetes (P14): local **minikube** v1.39.0, K8s v1.37.0, containerd, 4 CPU / 7 GB (raised live with `docker update`
  in P15), addons ingress (ingress-nginx v1.15.1, HSTS off in the addon) + metrics-server; node IP 192.168.49.2 in
  /etc/hosts for `seatlock.local`, `s3.`, `argocd.`, `mail.`, `grafana.`. `make k8s-up | k8s-secrets | k8s-tls | k8s-push-minio | argocd-up | k8s-status | k8s-down`.
  ArgoCD chart 10.20.4 (v3.6.4, pinned in `seatlock-gitops/bootstrap/argocd/versions.env`) in `argocd`, with an HPA
  health override (no metrics yet = Progressing). Namespace `seatlock-dev`; Secrets `seatlock-{jwt,db,s3,admin,
  registry,tls}`. Infra in the chart (`infra.enabled`): PostgreSQL, Redis, Kafka (topics by the services), MinIO
  (`nexus:8092/seatlock/minio:2025-10-15`, bucket by a PostSync hook), Mailpit.
- Monitoring (P15): namespace `monitoring`, ArgoCD apps `monitoring` (kube-prometheus-stack 94.5.0, release `monitoring`),
  `loki` (21.6.6, grafana-community, monolithic, 48 h) and `alloy` (1.16.0, non-root, tails logs via the API), charts
  pinned in `seatlock-gitops/argocd/apps/`, values in `monitoring/`. The seatlock chart ships ServiceMonitors (apps +
  postgres/redis/kafka exporters, `infra.exporters`), PrometheusRule `seatlock` (23 alerts, `runbook_url` →
  `docs/runbooks.md`, promtool tests in `tests/rules/`) and 6 dashboards (`charts/seatlock/dashboards/*.json`).
  Grafana https://grafana.seatlock.local (no anonymous/sign-up; /metrics basic auth); Prometheus/Alertmanager: no
  Ingress. Alertmanager → Slack **#seatlock-alerts** (bot token, FIRING + RESOLVED). Secrets by
  `make monitoring-secrets`: `grafana-admin`, `grafana-metrics`, `alertmanager-slack` (monitoring), `seatlock-db-monitor`
  (read-only role `seatlock_monitor`). Drills: `make drill-redis|drill-service|drill-dlt` (pause ArgoCD self-heal with a
  trap that always resumes; `make argocd-pause/argocd-resume`). ArgoCD controller limit 1 Gi (F22). No tracing yet.
- AWS prod (P16, docs: README "Deployment on AWS", `infra/terraform/README.md`, `docs/progress/P16.md`): Terraform stacks
  `infra/terraform/stacks/{shared,prod}` (shared: ECR + lifecycle + blob mounting, CI policy, budget `seatlock-monthly`
  $5/$10 actual + $20 forecast, credits not subtracted; prod: VPC 10.60/16 no NAT, S3 gateway endpoint, EC2
  **m7i-flex.large** `i-07b6d3b1d26d82825` (Free plan; 30 GB gp3 encrypted, IMDSv2 hop 2), Elastic IP 54.253.95.49 →
  **https://54-253-95-49.sslip.io**, bucket `seatlock-posters-969788248493` (`uploads/` expires in 1 day), auto-stop =
  scheduler 01:30 Asia/Kolkata + CloudWatch alarm CPU < 20 % for 60 min). Ansible `infra/ansible` (k3s v1.37.3+k3s1,
  secrets encryption, ECR pulls by instance role, Traefik + Let's Encrypt `le` (staging→prod runbook in P16.md),
  ArgoCD `seatlock-root-aws` → `seatlock-prod`, namespace `seatlock-prod`; app Secrets from SSM via ESO, Decision 14;
  `~/.config/seatlock/aws/` = the operator's copy, Terraform's input; `make aws-ansible` runs `~/.local/bin/ansible-playbook`).
  Monitoring and MinIO off on AWS; Mailpit by port-forward. `make aws-*` via `scripts/aws.sh` (guarded applies, real-state
  sync, IP check). **Every session: `timedatectl` synced, then `make aws-myip`** (`aws-hotspot` = Jio 152.56.0.0/14 for
  SSH/kubectl, F-N1), `aws-start` (waits for the page, then the APIs, ~4-5 min: F-S1); `aws-autostop-pause` for a session past 01:30 and ALWAYS `aws-autostop-resume` +
  `aws-stop` before leaving; never leave it running with the schedule paused. kubeconfig `~/.kube/seatlock-aws`, SSH via
  `make aws-ssh` (known_hosts `~/.ssh/known_hosts_seatlock_aws`). Default state: STOPPED, SG /32, admin-only data.

## How to work in this repo
- Before large changes, outline a short plan, then implement.
- After each feature: run tests, show a short summary of what changed and **why** (interview-ready),
  then commit.
- Ask before adding a new external service or changing ports/architecture above.
