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

Local credentials live in `.env` (git-ignored, created from `.env.example`).

## How double-booking is prevented

*TODO: two-layer locking (Redis `SET NX EX` + JPA optimistic locking), the 100-thread concurrency test.*

## CI/CD

*TODO: Jenkins pipeline → SonarQube → OWASP → Nexus → Trivy → ECR → GitOps (ArgoCD).*

## Deployment

*TODO: minikube with ArgoCD; AWS (k3s on EC2) with Terraform and Ansible.*

## Monitoring

*TODO: Prometheus, Grafana dashboards, alerting, Loki logs.*
