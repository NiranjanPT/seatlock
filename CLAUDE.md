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
    5 Dec 2026 (P8).
12. **CI publishes to Nexus; Trivy gates on fixable CRITICAL.** Maven artifacts (snapshots on main, releases on tags
    `vX.Y.Z`) and the six images go to the local Nexus (`localhost:8092/seatlock/<name>:<sha>` + `:main-latest` /
    `:<version>`); ECR follows in P16. Trivy fails the build only on CRITICAL with a fix available (HIGH/unfixed are
    reported), Dependency-Check at CVSS >= 9; ignores/suppressions only with a written reason. Two SonarQube projects
    (`seatlock-backend`, `seatlock-frontend`) on the gate "SeatLock way". Approved 6 Dec 2026 (P13).

## Conventions
- Package root `com.seatlock.<service>`; layers: `api` (controllers, DTOs) / `domain` / `service` / `repository` / `config`.
- REST: `/api/v1/...`; errors via `@RestControllerAdvice` returning RFC 7807 `ProblemDetail`.
- Validate all request DTOs (`@Valid`). Map with MapStruct. No entity leaks through controllers.
- Config from env vars with sensible local defaults (`${DB_URL:jdbc:postgresql://localhost:5432/authdb}`).
  **Never hard-code or commit secrets.** JWT secret via `JWT_SECRET`.
- Every request gets a correlation ID (`X-Correlation-Id`) propagated through gateway, services and Kafka headers; log it.
- Actuator: expose `health`, `info`, `prometheus`; liveness/readiness probes enabled.
- Custom metrics: `seatlock_seat_holds_active`, `seatlock_bookings_total{status}`.
- Write tests with every feature. `./mvnw verify` must pass before every commit.
- Commit in small steps with Conventional Commits (`feat(booking): ...`).

## CI/CD facts (used by Jenkinsfile / Helm / Terraform)
- Dev tools as code in `devtools/` (compose project `seatlock-devtools`, network `seatlock-devtools`; `make devtools-up`;
  one-time secrets: `scripts/ci-bootstrap.md`). Jenkins and Nexus reuse the volumes of the old `~/devops-tools` setup.
- Jenkins `seatlock/jenkins:2.580.3` (127.0.0.1:8090, plugins pinned in `devtools/jenkins/plugins.txt`, JCasC in
  `devtools/jenkins/casc/casc.yaml`, 1 executor) → multibranch job `seatlock` (scan every 2 min, no webhook), Shared
  Library `seatlock-lib` = repo `seatlock-jenkins-lib` (the Jenkinsfile pins a tag, currently `v1.0.0`; upgrade = tag the
  library, bump the pin), job `seatlock-jenkins-lib` tests it.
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
- Jenkins credential IDs: `github-creds`, `nexus-deploy` (Nexus user `seatlock-ci`), `sonar-token` (user
  `jenkins-ci`), `sonar-webhook-secret`, `nvd-api-key`, `slack-token` (channel `#seatlock-ci`); for P16:
  `aws-access-key-id`, `aws-secret-access-key`; unused: `nexus-creds` (Nexus admin), `dockerhub-creds`.
- AWS region **ap-southeast-2**, account 969788248493.
  ECR: `969788248493.dkr.ecr.ap-southeast-2.amazonaws.com/seatlock/{gateway,auth-service,catalog-service,booking-service,notification-service,frontend}`.
  Terraform state bucket `seatlock-tfstate-969788248493`; EC2 key pair `seatlock-key`.
- Pipeline stages (P13): checkout & version → [backend unit tests ∥ frontend] → backend ITs → [SonarQube backend +
  gate, frontend + gate ∥ OWASP Dependency-Check] → publish Maven to Nexus (main/tags) → Docker build → Trivy (fail on
  fixable CRITICAL) → push to Nexus (main/tags) → reports, summary, Slack. Still to come: P14: update the image tag
  in `seatlock-gitops` (main only) + a manual prod approval (`input` inside `timeout`), user `seatlock-pull` as the
  chart's `imagePullSecret`, make `localhost:8092` reachable from minikube (+ `--insecure-registry`), a regular
  base-image bump check (Renovate/Dependabot-style); P16: push the same tags to ECR.
- Kubernetes: local **minikube** (ingress + metrics-server, ArgoCD in `argocd`, kube-prometheus-stack
  release `monitoring` in `monitoring`); AWS: k3s on EC2 (default) and optional EKS, both via Terraform.

## How to work in this repo
- Before large changes, outline a short plan, then implement.
- After each feature: run tests, show a short summary of what changed and **why** (interview-ready),
  then commit.
- Ask before adding a new external service or changing ports/architecture above.
