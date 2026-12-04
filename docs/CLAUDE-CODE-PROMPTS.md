# SeatLock — Claude Code build playbook (4–7 Dec)

## How to use this playbook
1. Put `CLAUDE.md` in the root of `~/projects/seatlock` and commit it first — Claude Code reads it
   automatically every session, so every prompt below already knows the architecture, ports and rules.
2. Start Claude Code inside the repo: `cd ~/projects/seatlock && claude`
3. Run the prompts **in order**. For big prompts switch to **plan mode** first (Shift+Tab), read the plan,
   then let it implement.
4. After each prompt: check `./mvnw verify` (or `npm test`) passes, skim the diff, commit, then `/clear`
   before the next prompt (CLAUDE.md stays loaded; the chat history doesn't need to).
5. After each backend prompt, also run the **"Explain it" prompt** at the bottom — it turns the code into
   interview answers. Don't skip this: you'll be asked *why*, not just *what*.
6. RAM rule: while coding, keep Jenkins/SonarQube/Nexus and minikube **stopped**; only run
   `docker compose up -d` (local infra) + IntelliJ.

---

## Day 1 — 4 Dec: Backend

### P0 · Scaffold the monorepo (≈45 min)
```
Read CLAUDE.md. Scaffold the monorepo:
- Maven multi-module project with Maven Wrapper: parent POM (Java 25, Spring Boot 4.x, compatible Spring Cloud
  BOM, Testcontainers BOM, MapStruct, springdoc) and modules: common, gateway, auth-service, catalog-service,
  booking-service, notification-service. Each service: Spring Boot app class, application.yml using the ports
  in CLAUDE.md, Actuator health/prometheus exposed, a trivial passing test.
- docker-compose.yml at repo root for local infra: PostgreSQL (init script creating authdb, catalogdb,
  bookingdb), Redis, Kafka (KRaft single node), Kafka UI, Mailpit, MinIO (+ bucket "posters" created on start).
  Add healthchecks and memory limits.
- .gitignore (Java, Node, IntelliJ, VS Code, .env, *.csv, terraform state, .terraform/), .editorconfig,
  a README.md skeleton with the architecture diagram from CLAUDE.md, and a Makefile with targets:
  infra-up, infra-down, build, test.
Verify: ./mvnw verify passes and docker compose up -d makes all infra containers healthy. Then commit.
```

### P1 · auth-service (≈1 h)
```
Implement auth-service per CLAUDE.md:
- User entity (id, name, email unique, password BCrypt, role USER/ADMIN, timestamps), Flyway V1 migration,
  seed one ADMIN user from env vars ADMIN_EMAIL / ADMIN_PASSWORD on startup if missing.
- Endpoints: POST /api/v1/auth/register, POST /api/v1/auth/login (returns access token 15 min + refresh token 7 days),
  POST /api/v1/auth/refresh (rotating refresh tokens stored hashed in DB), POST /api/v1/auth/logout, GET /api/v1/users/me.
- JWT creation/validation utilities live in the common module so gateway and services reuse them; secret from JWT_SECRET.
- Validation, ProblemDetail errors, OpenAPI docs.
- Tests: unit tests for token service, Testcontainers PostgreSQL integration tests for register/login/refresh/logout.
Run ./mvnw -pl auth-service -am verify, then commit.
```

### P2 · catalog-service (≈1.5 h)
```
Implement catalog-service per CLAUDE.md:
- Entities + Flyway: Movie (title, description, language, genres, duration, rating, posterKey, releaseDate),
  Theatre (name, city, address), Screen (theatre, name), SeatLayout (screen, rows, cols, seats with row/number/
  category SILVER/GOLD/RECLINER), CategoryPrice per show, Show (movie, screen, startTime, endTime, prices).
- Public endpoints: list/search movies (filters city, genre, language, date; pagination), movie details,
  shows for a movie grouped by theatre, show details incl. seat layout and prices.
- Admin endpoints (ROLE_ADMIN): CRUD for movies/theatres/screens/shows, seat-layout builder endpoint
  (rows, cols, category per row, gaps), poster upload via presigned PUT URL (S3 SDK v2, MinIO locally,
  endpoint/bucket/credentials from env).
- Redis @Cacheable for movie lists/details with eviction on admin writes.
- Seed realistic demo data (10 movies, 3 cities, 4 theatres, shows for the next 7 days) via a "demo" Spring profile.
- Tests: Testcontainers PostgreSQL + Redis integration tests, MapStruct mapper tests, security tests for admin endpoints.
Verify and commit.
```

### P3 · booking-service core — seat holds & locking (≈2 h) ⭐ the interview centrepiece
```
Implement booking-service core per CLAUDE.md domain rules:
- Entities + Flyway: ShowSeat (showId, seatId, status AVAILABLE/HELD/BOOKED, heldBy, holdExpiresAt, @Version),
  Booking (id, userId, showId, seats, amount, status PENDING/CONFIRMED/FAILED/CANCELLED, payment reference,
  timestamps, @Version). Initialise ShowSeat rows for a show via an internal endpoint or by calling catalog-service.
- POST /api/v1/shows/{showId}/holds  (seatIds) → acquire Redis locks SET NX EX 300 for every seat (all-or-nothing,
  release on partial failure), then update ShowSeat rows with optimistic locking; return hold with expiry time.
- DELETE /api/v1/holds/{holdId} releases; GET /api/v1/shows/{showId}/seats returns current seat states.
- Scheduled sweeper releases expired holds (and handles Redis keys that expired).
- Micrometer gauge seatlock_seat_holds_active.
- Tests: unit tests for the hold service; Testcontainers (PostgreSQL + Redis) integration tests; and the
  CONCURRENCY TEST: 100 threads try to hold the same seat at the same time → assert exactly 1 success and
  99 conflicts (HTTP 409 with ProblemDetail). Print the timing in the test output.
Verify and commit.
```

### P4 · Live seat updates over WebSocket (≈1 h)
```
Add real-time seat updates to booking-service:
- STOMP over WebSocket endpoint /ws (SockJS fallback off), JWT validated on CONNECT.
- On every seat state change publish to Redis channel "seat-events"; every booking-service replica subscribes
  and forwards to STOMP topic /topic/shows/{showId}/seats, so updates reach clients connected to any replica.
- Message payload: showId, seatIds, newStatus, heldUntil.
- Tests: integration test with a STOMP client receiving an update after a hold; test that two app contexts
  (simulated replicas) both forward an event published by one.
Verify and commit.
```

### P5 · Saga + Kafka + notification-service (≈1.5 h)
```
Implement checkout as an orchestrated Saga in booking-service and the notification-service:
- POST /api/v1/bookings/checkout {holdId, simulate: SUCCESS|FAILURE} → create Booking PENDING → call mock payment
  component → on success mark seats BOOKED + booking CONFIRMED; on failure compensate (release seats + Redis locks,
  booking FAILED). Make each step idempotent. POST /api/v1/bookings/{id}/cancel releases seats (CANCELLED).
- GET /api/v1/bookings/me (paginated history), GET /api/v1/bookings/{id} (includes a ticket code for the QR).
- Publish Kafka events (records in common module) booking.confirmed / booking.cancelled / booking.failed with
  correlation ID header; use a transactional outbox table to avoid lost events.
- Admin analytics endpoints: bookings per day, revenue per show, occupancy % per show.
- notification-service: Kafka consumers send HTML emails (Thymeleaf templates) via SMTP (Mailpit locally);
  retry with backoff then dead-letter topic *.DLT; log failures.
- Tests: Testcontainers Kafka for publish/consume, a saga success test, a saga failure/compensation test,
  and a DLT test.
Verify and commit.
```

### P6 · Gateway (≈45 min)
```
Implement the gateway (Spring Cloud Gateway) per CLAUDE.md:
- Routes /api/v1/auth/**, /api/v1/users/** → auth-service; /api/v1/movies/**, /api/v1/theatres/**, /api/v1/shows/**
  (catalog parts) → catalog-service; /api/v1/bookings/**, /api/v1/holds/**, seats endpoints and /ws/** (WebSocket)
  → booking-service. Service URLs from env vars.
- JWT validation filter (public paths: auth, GET catalog), forward user id + roles as headers.
- Redis-backed rate limiting (e.g. 20 req/s per user, stricter on /holds), CORS for http://localhost:5173,
  correlation ID filter.
- Tests for routing, auth filter and rate limiting.
Verify and commit.
```

### P7 · Cross-cutting polish (≈45 min)
```
Across all services: structured JSON logging with correlation ID, consistent ProblemDetail errors, OpenAPI docs
aggregated at the gateway (/swagger-ui.html), readiness/liveness probes, graceful shutdown, Micrometer counter
seatlock_bookings_total{status}. Add a docs/api.http file with example requests for the whole user flow
(register → login → browse → hold → checkout → my bookings). Run everything locally against docker compose
and walk the flow end to end; fix anything broken. Verify and commit.
```

---

## Day 2 — 5 Dec: Frontend + CI

### P8 · Frontend scaffold + auth (≈1 h)
```
Create frontend/ with React + TypeScript + Vite per CLAUDE.md stack. Set up Tailwind, React Router, TanStack
Query, Zustand auth store, Axios instance with JWT refresh interceptor (queue requests while refreshing),
protected routes (USER/ADMIN), layout with navbar. Pages: Login, Register. Vitest + RTL tests for auth store and
login form. Dev proxy /api and /ws to the gateway on :8080. npm run test and npm run build must pass. Commit.
```

### P9 · Browse & details (≈1 h)
```
Frontend pages: Home/Browse (filters city/genre/language/date, search, infinite scroll, poster images),
Movie Details (info + show times grouped by theatre and date). Loading/empty/error states, responsive design.
Tests for the filter logic. Commit.
```

### P10 · Seat selection, checkout, tickets (≈2 h) ⭐
```
Frontend booking flow:
- Seat Selection page: render seat grid from the layout (categories with colours, legend, prices), subscribe to
  /topic/shows/{showId}/seats with @stomp/stompjs and update seats live; select seats → hold → 5-minute countdown;
  on expiry release + toast.
- Checkout page: summary + "Pay (success)" / "Pay (simulate failure)" buttons to demonstrate the saga.
- Confirmation page with ticket details and QR code (qrcode.react).
- My Bookings page: upcoming/past, cancel button.
Tests for the seat grid component and countdown hook. Commit.
```

### P11 · Admin area (≈1.5 h)
```
Admin pages (ADMIN role only): manage movies (with poster upload via presigned URL), theatres, screens, shows;
seat-layout builder (rows/cols grid, click to set category or gap, preview); analytics dashboard with Recharts
(bookings per day line, revenue per show bar, occupancy % table). Tests for the layout builder. Commit.
```

### P12 · Containers (≈45 min)
```
Add production Dockerfiles: one multi-stage Dockerfile per Spring service (Maven build stage with dependency
caching → eclipse-temurin:25-jre runtime, non-root user, JVM container flags, HEALTHCHECK) and the frontend
(node build → nginx:alpine with SPA routing and /api,/ws proxy config via env). Add docker-compose.app.yml that runs
all 6 app containers against the infra compose. Add .dockerignore files. Verify the whole app runs with
docker compose -f docker-compose.yml -f docker-compose.app.yml up --build and the full user flow works. Commit.
```

### P13 · Jenkins pipeline (≈2 h)
```
Read CLAUDE.md CI/CD facts. In ~/projects/seatlock-jenkins-lib create a Jenkins Shared Library:
vars/mavenBuild.groovy, sonarScan.groovy, owaspScan.groovy, publishNexus.groovy, dockerBuildScanPush.groovy
(build, Trivy via aquasec/trivy container failing on CRITICAL, ECR login with the AWS credentials, push with tag
<build>-<shortSha>), updateGitops.groovy (clone seatlock-gitops with github-creds, bump image tags in
values-dev.yaml with yq, commit and push), notifySlack.groovy. Document each step in the README.
In this repo add ci/settings.xml (Nexus mirror + servers from env NEXUS_USER/NEXUS_PASS) and a Jenkinsfile that
uses @Library('seatlock-lib') and runs: checkout → backend build & tests (maven:3-eclipse-temurin-25 agent,
Testcontainers via the Docker socket) → frontend lint/test/build (node:24 agent) → SonarQube + waitForQualityGate
→ OWASP Dependency-Check with nvd-api-key → publish JARs to Nexus → build/scan/push all 6 images → update gitops →
input step for prod on main → Slack notification in post{}. Use parallel stages where it helps.
Commit and push both repos, then help me debug the first Jenkins runs until the pipeline is green.
```

---

## Day 3 — 6 Dec: Deploy + Monitor

### P14 · Helm + ArgoCD on minikube (≈2 h)
```
In ~/projects/seatlock-gitops create a Helm chart charts/seatlock: Deployments + Services for the 5 services and
frontend, infra (PostgreSQL, Redis, Kafka) via Bitnami-free simple StatefulSets or official images,
ConfigMaps, Secrets (placeholders, values from env), Ingress for seatlock.local (/ → frontend, /api and /ws →
gateway with WebSocket annotations), HPA on booking-service, liveness/readiness probes on Actuator,
ServiceMonitors for kube-prometheus-stack (release label "monitoring"). values.yaml + values-dev.yaml (minikube,
images from ECR ap-southeast-2) + values-aws.yaml. Add an ECR image-pull secret refresh solution for minikube
(CronJob or minikube registry-creds instructions). Create an ArgoCD Application manifest (auto-sync, self-heal)
pointing at values-dev.yaml. Give me the exact commands to apply it, add seatlock.local to /etc/hosts and verify
the full flow in the browser. Commit and push.
```

### P15 · Monitoring, logging, alerting (≈1.5 h)
```
Add observability on minikube: Grafana dashboard JSON (provisioned via ConfigMap with the grafana_dashboard label)
showing request rate, p95 latency per service, JVM heap, active seat holds, bookings by status, Kafka consumer lag;
PrometheusRules for high p95 latency, pod restarts, DLT messages; Alertmanager → Slack (#seatlock-ci, using a
Kubernetes secret, never commit the token); Loki + promtail (or Grafana Alloy) via Helm for central logs searchable
by correlation ID. Commit, push, and give me verification steps.
```

### P16 · AWS with Terraform + Ansible (≈2.5 h)
```
In seatlock/infra create:
- terraform/: S3 backend (bucket seatlock-tfstate-969788248493, ap-southeast-2, use_lockfile), modules vpc
  (public subnets only, NO NAT gateway), ec2-k3s (t3.medium, Ubuntu 24.04, key pair seatlock-key, SG allowing
  22 from my IP only + 80/443, IAM instance profile with ECR read-only), ecr (import existing repos), and an
  OPTIONAL eks module behind a variable enable_eks=false (2 x t3.medium managed node group). envs/dev.
  Outputs: public IP, ssh command, kubeconfig instructions.
- ansible/: inventory generated from Terraform output, roles common (updates, swap), k3s (install, kubeconfig
  copy), argocd (install ArgoCD + apply the Application with values-aws.yaml) or helm deploy.
Then guide me: terraform init/plan/apply → ansible-playbook → verify app on http://<public-ip>.nip.io →
screenshots → terraform destroy. Add a Jenkins stage "terraform plan" for PRs touching infra/. Commit.
```

### P17 · Secrets the industry way (≈45 min)
```
Add External Secrets Operator: on AWS read DB password, JWT secret and Slack webhook from AWS Secrets Manager
(ap-southeast-2) via the EC2 instance profile; on minikube fall back to a local Kubernetes Secret. Update the
chart and Terraform (secrets + IAM policy). Document it. Commit.
```

---

## Day 4 — 7 Dec: Prove it + present it

### P18 · Load & E2E tests (≈1.5 h)
```
Add tests/k6/: a browse scenario and a booking-rush scenario (many virtual users holding seats on one show) with
thresholds (p95 < 500 ms, error rate < 1%), runnable via docker. Add frontend/e2e Playwright tests for
register → book → confirm → cancel. Add an optional Jenkins stage "e2e-smoke" after deploy. Run them, and write
the results (numbers!) into docs/results.md.
```

### P19 · README & resume (≈1.5 h)
```
Rewrite README.md for recruiters: one-paragraph pitch, architecture diagram (Mermaid), tech stack badges, feature
list, "How double-booking is prevented" section, CI/CD pipeline diagram, deployment section (minikube + AWS),
monitoring section, test results from docs/results.md, screenshot placeholders (Jenkins stage view, SonarQube,
ArgoCD tree, Grafana dashboard, app pages), local quick-start, and "Future work". Also produce 4 resume bullets
using only the real measured numbers.
```

Then **destroy AWS resources**: `cd infra/terraform/envs/dev && terraform destroy`, and check Console Home →
Cost and usage.

---

## "Explain it" prompt (run after every backend prompt)
```
Explain what you just built as if preparing me for a Java backend interview: the 5 most important design decisions
and why, what could go wrong in production and how the code handles it, and 5 likely interview questions about
this module with short model answers. Don't change any code.
```

## If something breaks
```
The command `<paste command>` fails with: <paste error>. Find the root cause, explain it briefly, fix it, and
re-run until it passes.
```
