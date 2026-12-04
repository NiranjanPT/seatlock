# SeatLock

Distributed movie/event ticket booking platform: Spring Boot microservices, React, Kafka, Redis, Jenkins,
Kubernetes and AWS. Users pick seats on a live seat map, hold them for 5 minutes and check out. The system
guarantees a seat can never be sold twice, even under heavy concurrent load.

> 🚧 Work in progress. This README is a skeleton and will be completed as features land.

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

## Modules

| Module | Port | Responsibility |
|---|---|---|
| `common` | – | Shared DTOs, Kafka event records, error model, JWT utilities (framework-neutral) |
| `gateway` | 8080 | Routing, JWT validation, rate limiting, CORS, correlation IDs |
| `auth-service` | 8081 | Users, login, access/refresh tokens |
| `catalog-service` | 8082 | Movies, theatres, screens, shows, seat layouts, posters |
| `booking-service` | 8083 | Seat holds, checkout saga, live seat updates |
| `notification-service` | 8084 | Booking emails from Kafka events |
| `frontend` | 5173 | React SPA *(coming soon)* |

## Local quick start

Prerequisites: JDK 25, Docker with Compose v2, GNU Make.

```bash
make infra-up        # start local infrastructure and wait until it is healthy
./mvnw verify        # build and run all tests
make help            # list all shortcuts
```

The first `make infra-up` builds the MinIO image from source (a few minutes) and then reuses it.

| Local service | URL |
|---|---|
| PostgreSQL | `localhost:5432` (databases `authdb`, `catalogdb`, `bookingdb`) |
| Redis | `localhost:6379` |
| Kafka | `localhost:9092` |
| Kafka UI | http://localhost:8086 |
| Mailpit (inbox) | http://localhost:8025 (SMTP on 1025) |
| MinIO S3 API / console | http://localhost:9002 / http://localhost:9003 |

Local credentials live in `.env` (git-ignored, created from `.env.example`). If your `.env` predates a new
variable in `.env.example`, copy the new lines across: `make` never overwrites an existing `.env`.

### Run a service locally

Services read secrets (`DB_PASSWORD`, `JWT_SECRET`, `ADMIN_PASSWORD`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`) only from
environment variables. They have no defaults, and a service refuses to start (or, for S3, to talk to storage) without
them. Export `.env`, then run the service:

```bash
set -a; . ./.env; set +a
./mvnw -pl common install -DskipTests     # once, so the service can resolve the shared module
./mvnw -pl auth-service spring-boot:run
SPRING_PROFILES_ACTIVE=demo ./mvnw -pl catalog-service spring-boot:run   # "demo" seeds movies, theatres, shows
./mvnw -pl booking-service spring-boot:run                               # needs catalog-service running
```

| Service | Swagger UI | OpenAPI JSON |
|---|---|---|
| auth-service | http://localhost:8081/swagger-ui.html | http://localhost:8081/v3/api-docs |
| catalog-service | http://localhost:8082/swagger-ui.html | http://localhost:8082/v3/api-docs |
| booking-service | http://localhost:8083/swagger-ui.html | http://localhost:8083/v3/api-docs |

catalog-service also reads `REDIS_HOST`/`REDIS_PORT` (default `localhost:6379`), `S3_ENDPOINT` (default
`http://localhost:9002`, MinIO), `S3_BUCKET` (`posters`), `S3_REGION` (`us-east-1`), `S3_PATH_STYLE` (`true`) and
`CATALOG_TIME_ZONE` (`Asia/Kolkata`).

booking-service also reads `REDIS_HOST`/`REDIS_PORT`, `CATALOG_URL` (default `http://localhost:8082`, catalog-service
directly, not the gateway), `HOLD_TTL` (`5m`), `MAX_SEATS_PER_HOLD` (`10`) and `CATALOG_CACHE_TTL` (`60s`).

## Authentication

- `POST /api/v1/auth/register` creates a USER. Then `POST /api/v1/auth/login` returns a **15-minute access token**
  (HS256 JWT with `sub`, `email`, `name`, `role`) and a **7-day refresh token** (opaque).
- Send the access token as `Authorization: Bearer <token>`, for example to `GET /api/v1/users/me`.
- `POST /api/v1/auth/refresh` exchanges a refresh token for a new pair. Refresh tokens **rotate** (single use), and
  reusing an old one revokes the whole session, because that is how a stolen token shows itself.
- `POST /api/v1/auth/logout` revokes the session's refresh tokens. Access tokens already issued stay valid until
  they expire (at most 15 minutes): that is the trade-off for stateless verification.
- Every error is an RFC 7807 `application/problem+json` body; clients branch on its `type`.

## Catalog

- **Browse without a token:** `GET /api/v1/movies` (filters `q`, `city`, `genre`, `language`, `date`; `page`,
  `size` ≤ 50), `/api/v1/movies/{id}`, `/api/v1/movies/{id}/shows?city=&date=` (grouped by theatre),
  `/api/v1/shows/{id}` (seat map with seat ids such as `A7`, and the price per category), `/api/v1/theatres`.
- **Admin (ADMIN token)** creates movies, theatres, screens and shows on the same paths with `POST`/`PUT`/`DELETE`.
  `PUT /api/v1/theatres/{t}/screens/{s}/layout` builds a seat map from rows, columns, a category per row, aisles
  and gaps.
- **Posters** go straight from the browser to S3/MinIO: request a presigned upload URL, `PUT` the image, confirm
  the key. `GET /api/v1/movies/{id}/poster` redirects to a short-lived download URL.
- Reads are cached in Redis as JSON, and admin writes evict the affected entries.

## Booking

Every booking endpoint needs an access token.

- `GET /api/v1/shows/{showId}/seats`: every seat of the show with its state (`AVAILABLE`, `HELD`, `BOOKED`) in
  layout order; `heldUntil` for held seats.
- `POST /api/v1/shows/{showId}/holds` `{"seatIds": ["A1", "A2"]}`: holds up to 10 seats for 5 minutes, all or
  none. `409 seats-unavailable` lists the seats that are taken. One active hold per user per show
  (`409 active-hold-exists` returns its `holdId`).
- `GET` / `DELETE /api/v1/shows/{showId}/holds/{holdId}`: your hold / release it (idempotent). Someone else's hold
  gives 403.
- Holds that run out are released by a sweeper every 10 s.
- Metrics: `seatlock_seat_holds_active`, `seatlock_hold_requests_total{outcome}`,
  `seatlock_holds_closed_total{reason}`, `seatlock_hold_redis_fallbacks_total`.

## How double-booking is prevented

Two independent guards; either one alone stops a second holder.

1. **Redis lock per seat:** `SET seat:{showId}:{seatId} <holdId> NX EX 300`. One Lua script locks all seats of a
   request or none, so 99 of 100 people clicking the same seat are turned away in Redis without touching the
   database. Locks are released only by a Lua compare-and-delete (`if GET == holdId then DEL`), so a late release
   can never free a lock that now belongs to another hold. The show id sits in literal braces (a Redis Cluster hash
   tag), so all of a show's keys live in one slot.
2. **PostgreSQL conditional update:** `UPDATE show_seats SET status = 'HELD', … , version = version + 1 WHERE
   … AND status = 'AVAILABLE'` in the same transaction as the new `seat_holds` row. Row locks serialise racing
   transactions; if fewer seats were updated than requested, everything rolls back. This is the source of truth, so
   it stays correct if Redis loses a key or is down (holds then fall back to this guard alone). Hold state changes
   (release, expiry, checkout) use JPA `@Version` so racing replicas cannot both win.

Redis is never called inside a database transaction, and if the database refuses after Redis said yes, the Redis
locks are given back. Expiry order is safe both ways: a seat whose lock has gone but whose DB hold hasn't expired
yet is refused by the DB, and a seat whose DB hold has expired but whose lock is still there is refused by Redis.

`HoldConcurrencyIT` fires 100 parallel requests at one seat and asserts exactly one 201, 99 × 409 ProblemDetail,
and that PostgreSQL and Redis agree on the winner afterwards. It also covers overlapping multi-seat holds (A1+A2 vs
A2+A3) and a lost Redis key. Design notes and failure modes: [docs/interview-notes.md](docs/interview-notes.md#p3--booking-core).

## Live seat updates

Clients see seats change in real time over STOMP on a plain WebSocket (no SockJS) at `ws://<booking>/ws`.

- **Connect:** send `Authorization: Bearer <access token>` as a header of the STOMP `CONNECT` frame. No token or a
  bad token gets an `ERROR` frame and the socket is closed. Browser origins are checked against
  `WS_ALLOWED_ORIGINS` (default `http://localhost:5173`).
- **Subscribe** to `/topic/shows/{showId}/seats`; no other destination is allowed, and clients cannot `SEND`.
- **Messages:** `{eventId, showId, seatIds, status, holdId, heldUntil, occurredAt}` with `status` one of `HELD`,
  `RELEASED`, `EXPIRED` (both mean available again) or `BOOKED`. No user data.
- Updates are published **after the database commit** to the Redis channel `seat-events`. Every booking replica
  subscribes and forwards to its own clients, so it doesn't matter which replica a browser is connected to.
- Heart-beats every 10 s both ways. Metrics: `seatlock_websocket_sessions_active`,
  `seatlock_seat_events_published_total{status}`, `seatlock_seat_events_publish_failures_total`.

Design notes: [docs/interview-notes.md](docs/interview-notes.md#p4--live-seat-updates).

## CI/CD

*TODO: Jenkins pipeline → SonarQube → OWASP → Nexus → Trivy → ECR → GitOps (ArgoCD).*

## Deployment

*TODO: minikube with ArgoCD; AWS (k3s on EC2) with Terraform and Ansible.*

## Monitoring

*TODO: Prometheus, Grafana dashboards, alerting, Loki logs.*
