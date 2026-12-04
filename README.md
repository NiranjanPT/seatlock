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
```

| Service | Swagger UI | OpenAPI JSON |
|---|---|---|
| auth-service | http://localhost:8081/swagger-ui.html | http://localhost:8081/v3/api-docs |
| catalog-service | http://localhost:8082/swagger-ui.html | http://localhost:8082/v3/api-docs |

catalog-service also reads `REDIS_HOST`/`REDIS_PORT` (default `localhost:6379`), `S3_ENDPOINT` (default
`http://localhost:9002`, MinIO), `S3_BUCKET` (`posters`), `S3_REGION` (`us-east-1`), `S3_PATH_STYLE` (`true`) and
`CATALOG_TIME_ZONE` (`Asia/Kolkata`).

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

## How double-booking is prevented

*TODO: two-layer locking (Redis `SET NX EX` + JPA optimistic locking), the 100-thread concurrency test.*

## CI/CD

*TODO: Jenkins pipeline → SonarQube → OWASP → Nexus → Trivy → ECR → GitOps (ArgoCD).*

## Deployment

*TODO: minikube with ArgoCD; AWS (k3s on EC2) with Terraform and Ansible.*

## Monitoring

*TODO: Prometheus, Grafana dashboards, alerting, Loki logs.*
