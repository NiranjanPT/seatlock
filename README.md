# SeatLock

Distributed movie/event ticket booking platform: Spring Boot microservices, React, Kafka, Redis, Jenkins,
Kubernetes and AWS. Users pick seats on a live seat map, hold them for 5 minutes and check out. The system
guarantees a seat can never be sold twice, even under heavy concurrent load.

## Backend complete (P0–P7)

The five backend services are done, tested (about 700 tests, Testcontainers for PostgreSQL, Redis, Kafka, MinIO and
Mailpit) and operable. The React frontend ([below](#frontend)) covers authentication, browsing, live seat selection,
checkout and tickets, and the admin area that fills an empty system (P8–P11). The whole stack runs in Docker behind
nginx (P12). Every commit is built, tested, analysed, scanned and published by Jenkins (P13, [CI/CD](#cicd));
deployment follows (P14+).

```
client ──► gateway :8080  JWT check, rate limits (Redis), CORS, security headers, correlation ids, Swagger UI
             ├─► auth-service :8081         users, login, rotating refresh tokens          (PostgreSQL authdb)
             ├─► catalog-service :8082      movies, theatres, seat layouts, shows, posters (catalogdb, Redis cache, S3/MinIO)
             └─► booking-service :8083      seat holds (Redis lock + DB guard), checkout saga, live seats (STOMP)
                   ├─REST (internal)──► catalog-service
                   └─outbox → Kafka ──► notification-service :8084 ──SMTP──► Mailpit
```

- **No double booking:** an atomic Redis lock per seat, plus a conditional database update with optimistic locking.
  The 100-thread race test gets exactly 1 success.
- **Checkout saga:** hold → mock payment → confirm, or compensate. Idempotency keys; a transactional outbox to Kafka;
  emails with retries and a dead-letter topic.
- **Operable:**
  - JSON logs (`LOG_FORMAT=json`).
  - One correlation id across gateway → services → Kafka.
  - Liveness/readiness probes, graceful shutdown.
  - Prometheus metrics, and a Redis circuit breaker.
- **The system starts empty:** only the bootstrap admin exists. The admin creates theatre → screen → movie → show.

**Run it locally (3 commands)**, with JDK 25, Docker and GNU Make:

```bash
make infra-up    # PostgreSQL, Redis, Kafka, Mailpit, MinIO (creates .env from .env.example the first time)
make build       # package the five services
make run         # start them (logs in .run/logs; `make stop` to stop)
```

Then:
- **API explorer:** http://localhost:8080/swagger-ui.html (auth, catalog and booking in one Swagger UI; "Authorize"
  with an access token).
- **Walkthrough:** [`docs/api.http`](docs/api.http), for VS Code REST Client. Admin setup (theatre, screen + layout,
  movie + poster, show), then the user flow (register → book → cancel), analytics and tokens.
- **End-to-end check:** `make smoke` ([`scripts/smoke.sh`](scripts/smoke.sh)). It creates its own data, books and
  cancels, then cleans up; exit code 0 means everything passed.
- **The web app:** `make fe-install` once, then `make fe-dev` → http://localhost:5173 (needs Node 24).

**Or everything in Docker (no JDK or Node needed):** `make app-up` → http://localhost:8088. See
[Run with Docker](#run-with-docker).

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
| `frontend` | 5173 / 8088 | React SPA: Vite dev server on 5173, or the nginx container on 127.0.0.1:8088 ([Run with Docker](#run-with-docker)); both proxy `/api` and `/ws` to the gateway |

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
./mvnw -pl catalog-service spring-boot:run                               # starts EMPTY: see below
./mvnw -pl booking-service spring-boot:run                               # needs catalog-service running
./mvnw -pl gateway spring-boot:run                                       # the public entry point, :8080
```

**The system starts empty** (CLAUDE.md decision 10): there is no demo or seed data anywhere, only the bootstrap admin
from `ADMIN_EMAIL`/`ADMIN_PASSWORD`. Log in as the admin and create the catalog in this order: theatre → screen + seat
layout → movie + poster → show (with category prices). The "Admin setup" section of `docs/api.http` does exactly that.

All services together: `make run` / `make stop` / `make status` (`scripts/run-local.sh`). It runs the built JARs, with
logs in `.run/logs/<service>.log`.

**Logs:** plain text locally, `LOG_FORMAT=json` for one JSON object per line. The fields are `timestamp`, `level`,
`service`, `correlationId`, `logger`, `message` and `exception`; the format comes from the shared files
`common/src/main/resources/seatlock-logging-*.yml`. Find one request everywhere:
`jq -cR 'fromjson? | select(.correlationId=="<id>")' .run/logs/*.log`.

**API docs:** the gateway's http://localhost:8080/swagger-ui.html lists all three APIs. Each service also serves its
own (below). `SPRINGDOC_ENABLED=false` (AWS) turns the docs, the UI and the gateway's `/api-docs/*` routes off.

| Service | Swagger UI | OpenAPI JSON |
|---|---|---|
| gateway (all three) | http://localhost:8080/swagger-ui.html | http://localhost:8080/api-docs/{auth,catalog,booking} |
| auth-service | http://localhost:8081/swagger-ui.html | http://localhost:8081/v3/api-docs |
| catalog-service | http://localhost:8082/swagger-ui.html | http://localhost:8082/v3/api-docs |
| booking-service | http://localhost:8083/swagger-ui.html | http://localhost:8083/v3/api-docs |

catalog-service also reads `REDIS_HOST`/`REDIS_PORT` (default `localhost:6379`), `S3_ENDPOINT` (default
`http://localhost:9002`, MinIO), `S3_PUBLIC_ENDPOINT` (the browser-facing S3 URL for presigned poster URLs; empty =
`S3_ENDPOINT`, set it when catalog runs in a container), `S3_BUCKET` (`posters`), `S3_REGION` (`us-east-1`),
`S3_PATH_STYLE` (`true`), `CATALOG_TIME_ZONE` (`Asia/Kolkata`) and `DB_LOCK_TIMEOUT` (`3s`, PostgreSQL
`lock_timeout`: how long scheduling waits for a screen row another request has locked before answering 409).

booking-service also reads `REDIS_HOST`/`REDIS_PORT`, `CATALOG_URL` (default `http://localhost:8082`, catalog-service
directly, not the gateway), `HOLD_TTL` (`5m`), `MAX_SEATS_PER_HOLD` (`10`), `CATALOG_CACHE_TTL` (`60s`),
`KAFKA_BOOTSTRAP_SERVERS` (`localhost:9092`), `CANCEL_CUTOFF` (`2h`), `PAYMENT_SIMULATION_ENABLED` (`true`),
`PAYMENT_MOCK_LATENCY` (`300ms`), `OUTBOX_RELAY_INTERVAL` (`500ms`), `KAFKA_TOPIC_REPLICAS` (`1`),
`ANALYTICS_ZONE` (`Asia/Kolkata`) and `REDIS_BREAKER_WAIT` (`10s`): how long the Redis circuit breaker skips Redis
once it has opened. The other settings are under `seatlock.redis.circuit-breaker.*`.

Every service reads `LOG_FORMAT` (`plain`; `json` in containers) and, except notification, `SPRINGDOC_ENABLED`
(`true`).

notification-service (`./mvnw -pl notification-service spring-boot:run`) reads `KAFKA_BOOTSTRAP_SERVERS`,
`REDIS_HOST`/`REDIS_PORT`, `MAIL_HOST`/`MAIL_PORT` (default `localhost:1025`, Mailpit; the inbox is at
http://localhost:8025), `MAIL_FROM` and `MAIL_DISPLAY_ZONE` (`Asia/Kolkata`).

## Run with Docker

The whole stack in containers: the infrastructure above plus the five services and nginx, as one compose project
(`docker-compose.yml` + [`docker-compose.app.yml`](docker-compose.app.yml)). Needs Docker with Compose v2 and GNU Make.

```bash
make app-up      # infra-up + build the six images + start them; waits until every container is healthy (~30 s)
                 # → http://localhost:8088   (the SPA, /api and /ws on one origin)
make status      # infra containers, app containers (with health) and local JVMs
make app-logs    # follow the app logs (one service: make app-logs S=booking-service); JSON lines
make app-down    # remove the app containers only; the infra keeps running, no volume is removed
BASE_URL=http://localhost:8088 make smoke   # the end-to-end smoke test through nginx
```

- **One entry point:** only nginx is published, on `127.0.0.1:${WEB_PORT}` (default 8088). It serves the SPA and
  proxies `/api` and `/ws` to the gateway, so the browser needs no CORS and the HttpOnly refresh cookie stays
  first-party. The services' ports stay inside the compose network.
- **The system starts empty**, as above: log in as the admin from `.env` and create the catalog.
- **Images:** `make images` builds `seatlock/<name>:local` and `:<git sha>` (`-dirty` with uncommitted changes). The
  five services share [`docker/spring-service.Dockerfile`](docker/spring-service.Dockerfile) (build args `MODULE`,
  `PORT`); the SPA has [`frontend/Dockerfile`](frontend/Dockerfile) and its nginx config in
  [`frontend/nginx/`](frontend/nginx). Tests are not run inside the image build (`make test`, CI). The first build
  downloads the Maven and npm dependencies into BuildKit caches (a few minutes); after that a code change rebuilds in
  seconds.
- **Posters:** catalog calls MinIO as `minio:9000`, but signs presigned URLs for the browser's host,
  `S3_PUBLIC_ENDPOINT` (default `http://localhost:9002`). MinIO's CORS allows the nginx origin.
- **Configuration** (`.env`, see `.env.example`): `WEB_PORT`, `S3_PUBLIC_ENDPOINT` and a memory limit per container
  (`GATEWAY_MEMORY`, `AUTH_MEMORY`, `CATALOG_MEMORY`, `BOOKING_MEMORY`, `NOTIFICATION_MEMORY`, `WEB_MEMORY`). The JVM
  heap is 50 % of the limit. The app containers use about 1.6 GB together.
- **Hardened:** non-root users, read-only root filesystems for the Java services (only `/tmp` is writable),
  `no-new-privileges`, no Linux capabilities, a strict Content-Security-Policy, healthchecks on the readiness
  endpoints, graceful shutdown on `docker stop`, rotated logs.
- **Do not run both:** `make app-up` refuses while `make run` JVMs are running (they would share the databases and
  Kafka consumer groups). `make stop` first.

Design notes: [docs/interview-notes.md](docs/interview-notes.md#p12--containers).

## Frontend

React 19 + TypeScript (strict) + Vite, in [`frontend/`](frontend). Node 24 (`frontend/.nvmrc`).

```bash
make fe-install   # npm ci: the exact tree from package-lock.json
make fe-dev       # http://localhost:5173 (with `make run` for the backend)
make fe-lint      # ESLint (incl. jsx-a11y), Prettier check, TypeScript type check
make fe-test      # Vitest + React Testing Library + MSW, coverage in frontend/coverage/lcov.info
make fe-build     # production bundle in frontend/dist
```

- **Same origin, no CORS:** the app only calls relative `/api/...` URLs. Vite forwards `/api` and `/ws` to the
  gateway on :8080, keeping the browser's `Host`, so the gateway sees a same-origin request. nginx does the same in
  containers (P12). An ESLint rule rejects absolute `http://localhost` URLs in the code.
- **Auth in the browser:**
  - The refresh token is an HttpOnly cookie (see [Authentication](#authentication)).
  - The access token lives only in memory (Zustand), never in localStorage.
  - On load, one silent refresh restores the session.
  - On a 401 the Axios interceptor refreshes **single-flight**: one refresh for all concurrent requests in a tab, and
    across tabs serialised with the Web Locks API, so two tabs never present the same rotated token. It then retries
    the request once.
  - A logout is broadcast to the other tabs (BroadcastChannel).
- **Errors:** ProblemDetail `errors` go to the form fields, anything else to a toast showing `detail` and the
  request's correlation id.
- **Starts empty** (decision 10): the movie and booking pages show empty states. Admins see the first-run order.
- **Browse (`/`):** a 1–4 column grid of movie cards with city, genre and language filters (options from
  `GET /api/v1/movies/filters`), a title search (debounced 300 ms) and 24 movies per page. The whole state is in the
  URL (`/?q=dune&city=Pune&page=2`): shareable, kept on reload, and Back/Forward step through filter changes. Two
  empty states: "No movies yet" (a new system; admins get a link to the admin area) and "No movies match these
  filters" (with a reset).
- **Movie details (`/movies/:id`):** poster (a placeholder when there is none or it fails to load), facts and
  showtimes for 7 days. Dates and times are always India's (Asia/Kolkata, the catalog's zone), whatever the browser's
  time zone. Showtimes are grouped theatre → screen, each with "from ₹<cheapest seat>", and link to `/shows/:id`
  (the seat page from P10).
- **Seat page (`/shows/:id`):** the show is public; the live seat map needs a login ("Log in to choose your seats"
  comes back to the show). The map is drawn from the catalog layout (aisles and gaps stay empty) and kept live over
  STOMP (`@stomp/stompjs`, same-origin `/ws`, a fresh token on every reconnect): subscribe first, then fetch the
  snapshot, buffer updates that arrive meanwhile, and fetch a new snapshot after every reconnect. A badge shows
  "Live" / "Reconnecting…"; losing the network or sleeping the laptop reconnects at once when it comes back. A seat
  you selected that someone else takes is dropped with a notice. Hold → a countdown on the **server's** clock (from
  the HTTP `Date` header), Release, and "Your hold expired" at 0; a reload restores the hold (`holds/me`).
  Accessible: an ARIA grid with one Tab stop, arrow keys, labels like "Row A, seat 7, Gold, ₹250.00, available", and
  colour always paired with a shape, symbol or pattern.
- **Checkout (`/shows/:id/checkout`):** summary, the countdown and a clearly labelled **demo payment** (Pay / Decline
  simulate the mock provider). One `Idempotency-Key` per attempt, kept in sessionStorage under the hold id, so a
  double click, a retry or a reload mid-payment replays instead of charging twice.
- **Tickets:** `/bookings/:id` shows the ticket code and a QR code (`qrcode.react`); a pending payment is polled for
  up to 60 s. `/bookings` lists your bookings (paged, status badges) and cancels upcoming ones after a confirmation
  dialog; past the cut-off the server's rule is shown.
- **Admin area (`/admin/**`, ADMIN only):** lazy-loaded, every page its own chunk, so users never download it.
  - **Home:** the first-run checklist (theatre → screen + seat layout → movie + poster → show), ticked from
    `/admin/overview`; quick stats once everything is set up.
  - **Theatres and screens:** CRUD, with each screen's layout state.
  - **Seat-layout builder:** rows × columns, a category per row, aisle columns, gap cells, keyboard-operable. The live
    preview is the seat map itself in read-only mode, numbered exactly like the server does. Read-only once the
    screen has shows.
  - **Movies:** genre tags; the duration locks once the movie has shows. Posters are checked in the browser, then
    PUT straight to S3/MinIO with a progress bar, then confirmed; replace and remove.
  - **Shows:** date and time typed in IST and sent as UTC; price fields for exactly the layout's categories; the
    overlap 409 names the show in the way.
  - **Analytics (Recharts, its own chunk):** revenue per day and per movie, each with a data-table view, and occupancy
    per show for an IST date range.
  - Every write invalidates the catalog (and, for shows, booking) query keys, so the public pages show it at once.
- **Data layer:** one `catalogApi.ts` with types mirroring the backend DTOs, TanStack Query keys under `['catalog']` (`bookingApi.ts` / `['booking']` likewise),
  minutes of `staleTime` for rarely changing data, and one error toast (with the correlation Ref) per failed query.
- **Stack:** Tailwind CSS 4, React Router 8, TanStack Query 5, Zustand 5, Axios, React Hook Form + Zod,
  @stomp/stompjs 7, qrcode.react 4, Recharts 3 (admin analytics only).
- **Bundle:** the main chunk is 658.8 kB (206.4 kB gzip). The admin pages are small chunks of their own; Recharts
  (422 kB) is only in the analytics chunk.
- **Tooling notes:**
  - Versions are exact. TypeScript stays on 6.0 until typescript-eslint supports 7.
  - Node ≥ 24.15 (jsdom 31 needs it); the lock file is written by the npm that comes with it (11.21.3).

## API gateway

Clients talk only to the gateway on **:8080** (Spring Cloud Gateway, WebFlux). It routes by path and never exposes a
service's internal API:

| Path | Service | Token needed |
|---|---|---|
| `/api/v1/auth/**` | auth | no (register, login, refresh, logout) |
| `/api/v1/users/**` | auth | yes |
| `/api/v1/shows/*/seats/**`, `/api/v1/shows/*/holds/**` (matched **before** catalog's `/api/v1/shows/**`) | booking | yes |
| `/api/v1/bookings/**`, `/api/v1/analytics/**` | booking | yes |
| `/api/v1/movies/**`, `/api/v1/theatres/**`, `/api/v1/shows/**` | catalog | GET/HEAD: no; writes: yes |
| `/api/v1/admin/**` (admin-only reads, route `catalog-admin`) | catalog | yes, also for GET (catalog checks ADMIN) |
| `/ws` (WebSocket upgrade) | booking | checked by booking at STOMP `CONNECT` |
| `/api-docs/auth`, `/api-docs/catalog`, `/api-docs/booking` | the service's `/v3/api-docs` (only while `SPRINGDOC_ENABLED`) | no |
| `/internal/**` | never routed | 404 |

- **JWT:** validated at the gateway with the shared `JWT_SECRET` (401 ProblemDetail when missing or invalid). The
  `Authorization` header is forwarded unchanged and every service validates it again. Client-sent `X-User-*` headers
  are removed; `X-User-Id` and `X-User-Roles` are set from the verified token.
- **Rate limits** (Redis token buckets, per user id, or per client IP when anonymous): 20 req/s by default;
  `POST` login/register 10/min per IP; `POST` holds and checkout 2/s per user. Over the limit → 429 ProblemDetail
  with `Retry-After`; `X-RateLimit-Remaining` on every response.
- **CORS** for `CORS_ALLOWED_ORIGINS` (default `http://localhost:5173`, keep it equal to booking's
  `WS_ALLOWED_ORIGINS`), without credentials. The SPA itself needs no CORS: it is served from the API's origin.
  `X-Auth-Client` is deliberately not an allowed header, so other sites can never use the refresh cookie endpoints.
  Request bodies are limited to 1 MB (413). Every response, including the gateway's own 401/404/413/429/503/504,
  carries `X-Content-Type-Options`, `X-Frame-Options`, a CSP and friends.
- **Errors** are `application/problem+json`: a backend that is down → 503, one that is too slow → 504.
- **`X-Correlation-Id`:** kept if the client sends a valid one, otherwise generated, then forwarded, returned and
  logged.

Environment: `AUTH_SERVICE_URL`, `CATALOG_SERVICE_URL`, `BOOKING_SERVICE_URL` (default `http://localhost:808x`),
`REDIS_HOST`/`REDIS_PORT`, `CORS_ALLOWED_ORIGINS`, `TRUSTED_PROXIES` (0; 1 behind an ingress), `MAX_REQUEST_SIZE`
(`1MB`), `BACKEND_CONNECT_TIMEOUT_MS` (2000), `BACKEND_RESPONSE_TIMEOUT` (`10s`), `RATE_LIMIT_*` and `JWT_SECRET`.
Metrics: `spring_cloud_gateway_requests_seconds{routeId, httpStatusCode}`. Design notes:
[docs/interview-notes.md](docs/interview-notes.md#p6--api-gateway).

## Authentication

- `POST /api/v1/auth/register` creates a USER. Then `POST /api/v1/auth/login` returns a **15-minute access token**
  (HS256 JWT with `sub`, `email`, `name`, `role`) and a **7-day refresh token** (opaque).
- Send the access token as `Authorization: Bearer <token>`, for example to `GET /api/v1/users/me`.
- `POST /api/v1/auth/refresh` exchanges a refresh token for a new pair. Refresh tokens **rotate** (single use), and
  reusing an old one revokes the whole session, because that is how a stolen token shows itself.
- `POST /api/v1/auth/logout` revokes the session's refresh tokens. Access tokens already issued stay valid until
  they expire (at most 15 minutes): that is the trade-off for stateless verification.
- Every error is an RFC 7807 `application/problem+json` body; clients branch on its `type`.

**Two client modes** on the same endpoints (CLAUDE.md decision 11):

| | API mode (default: curl, scripts, `docs/api.http`) | Browser mode (`X-Auth-Client: web`, the React app) |
|---|---|---|
| login / refresh answer | `accessToken` **and** `refreshToken` in the JSON body | `accessToken` only; the refresh token is set as a cookie |
| refresh / logout read the token from | the JSON body `{"refreshToken": …}` | the cookie (no body) |
| logout | revokes | revokes and deletes the cookie (`Max-Age=0`) |

The browser cookie: `seatlock_refresh`, `HttpOnly; SameSite=Strict; Path=/api/v1/auth; Max-Age=604800`, plus `Secure`
when `REFRESH_COOKIE_SECURE=true` (default `false` for plain http://localhost; set it wherever the site uses TLS).
Without the header, a cookie is ignored. That and `SameSite=Strict` make the cookie useless for CSRF.

## Catalog

- **Browse without a token:** `GET /api/v1/movies` (filters `q`, `city`, `genre`, `language`, `date`; `page`,
  `size` ≤ 50), `/api/v1/movies/{id}`, `/api/v1/movies/{id}/shows?city=&date=` (grouped by theatre),
  `/api/v1/shows/{id}` (seat map with seat ids such as `A7`, and the price per category), `/api/v1/theatres`.
- **Filter options:** `GET /api/v1/movies/filters` returns the distinct theatre cities, movie genres and languages
  (sorted, one spelling per value ignoring case), so the browse page hard-codes no list. Cached under one key and
  evicted by movie and theatre writes.
- **Admin (ADMIN token)** creates movies, theatres, screens and shows on the same paths with `POST`/`PUT`/`DELETE`.
  `PUT /api/v1/theatres/{t}/screens/{s}/layout` builds a seat map from rows, columns, a category per row, aisles
  and gaps.
  - **Admin-only reads** (never cached; the gateway wants a token even for these GETs):
    `GET /api/v1/admin/overview` (counts for the first-run checklist: theatres, screens with a layout, movies with a
    poster, shows, upcoming shows) and `GET /api/v1/admin/shows?movieId=&theatreId=&screenId=&from=&to=&page=&size=`
    (every show, past ones included, with movie/theatre/screen names; `from`/`to` are inclusive IST dates). The UI
    asks `?screenId=…&size=1` / `?movieId=…&size=1` to know whether a layout or a duration is locked.
  - **Locks, all 409:** a movie's duration once it has shows (`duration-locked`), a screen's layout once it has shows
    (`layout-locked`), a show's movie and screen (`show-locked`), a started show (`show-started`), deleting anything
    still referenced (`resource-in-use`). Past shows count.
  - **`409 show-overlap`** carries the show in the way:
    `"conflictingShow": {"id": "…", "movieTitle": "…", "startTime": "…Z", "endTime": "…Z"}` (absent only when the
    database's exclusion constraint caught a concurrent scheduling).
- **Posters** go straight from the browser to S3/MinIO: request a presigned upload URL, `PUT` the image, confirm
  the key. `GET /api/v1/movies/{id}/poster` redirects to a short-lived download URL. The browser's `PUT` is a
  cross-origin request, so the S3 API needs CORS for the app's origin: locally `MINIO_CORS_ALLOW_ORIGIN` in `.env`
  (default `http://localhost:5173,http://localhost:4173`; MinIO's own default would allow any site).
  `DELETE /api/v1/movies/{id}/poster` removes it; the object is deleted after commit. `posterUrl` is
  `/api/v1/movies/{id}/poster?v=<object id>`, so a replaced poster gets a new URL and browsers do not show the old
  one from their 5-minute cached redirect.
- Reads are cached in Redis as JSON, and admin writes evict the affected entries.

## Booking

Every booking endpoint needs an access token.

- `GET /api/v1/shows/{showId}/seats`: every seat of the show with its state (`AVAILABLE`, `HELD`, `BOOKED`) in
  layout order; `heldUntil` for held seats; `maxSeatsPerHold` (`MAX_SEATS_PER_HOLD`), so the UI never hard-codes it.
- `POST /api/v1/shows/{showId}/holds` `{"seatIds": ["A1", "A2"]}`: holds up to 10 seats for 5 minutes, all or
  none. `409 seats-unavailable` lists the seats that are taken. One active hold per user per show
  (`409 active-hold-exists` returns its `holdId`).
- `GET` / `DELETE /api/v1/shows/{showId}/holds/{holdId}`: your hold / release it (idempotent). Someone else's hold
  gives 403.
- `GET /api/v1/shows/{showId}/holds/me`: your running hold for the show (200), or 204 when there is none (an expired,
  not yet swept hold counts as none). The seat page restores a hold from it after a reload.
- Holds that run out are released by a sweeper every 10 s.
- Metrics: `seatlock_seat_holds_active`, `seatlock_hold_requests_total{outcome}`,
  `seatlock_holds_closed_total{reason}`, `seatlock_hold_redis_fallbacks_total`.

## Checkout and notifications

- `POST /api/v1/bookings` `{"holdId": "…", "simulate": "SUCCESS" | "FAILURE"}` with an **`Idempotency-Key`** header
  (a fresh UUID per checkout attempt) pays for a hold and books its seats.
  - `201` gives the booking with its `ticketCode` (for the QR code).
  - Failures are problems with `bookingId`: `402 payment-declined`, `502 payment-error`, `409 hold-lost` (the hold
    ended during payment; refunded) or `409 checkout-abandoned`. In every failure the seats are released.
  - Retrying with the same key returns the first response again (`Idempotent-Replayed: true`) and never charges
    twice. The same key with a different body gives 422.
  - `simulate` drives the mock payment provider. It is ignored when `PAYMENT_SIMULATION_ENABLED=false`.
- `GET /api/v1/bookings/me?page=&size=` lists your bookings, newest first. `GET /api/v1/bookings/{id}` returns one
  booking to its owner or an ADMIN. `POST /api/v1/bookings/{id}/cancel` works until 2 h before the show; the seats go
  back on sale and the amount is refunded.
- **Admin analytics** (`/api/v1/analytics/…`, ADMIN; dates are inclusive Asia/Kolkata days, at most 366):
  `revenue/daily?from=&to=` and `revenue/movies?from=&to=` (confirmed bookings, by confirmation day),
  `occupancy?from=&to=&limit=` (shows *starting* in the period) or `occupancy?showId=`. Without `from`/`to`,
  occupancy lists the latest `limit` shows (default 50, at most 200), as before P11. A show's title and start time
  come from `show_snapshots`, upserted whenever booking fetches the show from catalog (seat map, hold, checkout), so
  shows with holds or views but no booking are listed too.
- **How it works:**
  - Checkout is an **orchestrated saga** of local transactions: begin → charge (outside any transaction) → confirm or
    compensate.
  - JPA `@Version` decides races with the hold sweeper and the recovery job.
  - Events are written to a **transactional outbox** in the same transaction as the state change. A relay
    (`SELECT … FOR UPDATE SKIP LOCKED`, safe on every replica) publishes them to Kafka: `booking.confirmed`,
    `booking.cancelled`, `booking.failed`, keyed by booking id, at least once.
- **notification-service** consumes those topics and sends HTML emails (Thymeleaf) via SMTP.
  - It deduplicates by `eventId` in Redis.
  - Failures are retried with exponential backoff (3 attempts), then go to `<topic>.DLT`; poison and invalid
    messages go there at once.
  - See emails in Mailpit (http://localhost:8025) and topics in Kafka UI (http://localhost:8086).
- **Metrics:**
  - `seatlock_bookings_total{status}`, `seatlock_refunds_pending`
  - `seatlock_outbox_pending`, `seatlock_outbox_publish_failures_total`
  - `seatlock_emails_sent_total{type}`, `seatlock_emails_failed_total{type}`,
    `seatlock_notifications_dead_lettered_total{topic}`
- Design notes and failure modes: [docs/interview-notes.md](docs/interview-notes.md#p5--checkout-saga--events).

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

Clients see seats change in real time over STOMP on a plain WebSocket (no SockJS) at `ws://localhost:8080/ws`
(through the gateway; `ws://<booking>/ws` directly).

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

Design notes: [docs/interview-notes.md](docs/interview-notes.md#p4--live-seat-updates); the browser side in
[P10](docs/interview-notes.md#p10--live-seat-selection--checkout).

## CI/CD

Jenkins builds every commit of every branch: tests, SonarQube, OWASP Dependency-Check, Trivy, and on `main` it
publishes the Maven artifacts and the six images to Nexus. The dev tools are code in [`devtools/`](devtools) (compose
project `seatlock-devtools`: Jenkins with JCasC and pinned plugins, SonarQube on PostgreSQL, Nexus); the one-time
secrets are in [`scripts/ci-bootstrap.md`](scripts/ci-bootstrap.md).

```bash
make devtools-up       # Jenkins 127.0.0.1:8090, SonarQube :9000, Nexus :8091 (+ Docker registry :8092)
make devtools-status
```

**Pipeline** ([`Jenkinsfile`](Jenkinsfile); the steps live in the shared library
[seatlock-jenkins-lib](https://github.com/NiranjanPT/seatlock-jenkins-lib), pinned by tag, with its own tests):

| Stage | What it does | Fails the build when |
|---|---|---|
| Checkout & version | short SHA, POM version, image tags | a release tag differs from the POM version |
| Backend unit tests ∥ Frontend ∥ Infra checks | `mvn test` (JaCoCo) ∥ `npm ci`, lint, format, typecheck, Vitest + coverage, build, `npm audit` ∥ when `infra/**` changed: `terraform fmt -check` + `validate` (no AWS credentials), `ansible-playbook --syntax-check` | a test or check fails, a critical npm advisory |
| Backend integration tests | `mvn verify -DskipUTs`, Testcontainers (Postgres, Redis, Kafka, MinIO, Mailpit) | an IT fails |
| SonarQube ∥ Dependency-Check | backend + frontend analysis, each followed by its quality gate "SeatLock way" ∥ NVD update (3 attempts) + aggregate scan | a gate is not OK; a dependency CVE with CVSS ≥ 9 |
| Publish Maven | `deploy -DskipTests -DskipITs` to Nexus (main: snapshots, tags: releases) | the upload fails |
| Docker build | the six images, `localhost:8092/seatlock/<name>:<sha>` | a build fails |
| Trivy | every image, scanned from a `docker save` tarball (no Docker socket) | a CRITICAL with a fix available |
| Push images | to Nexus **and ECR**, one image after another, 5 attempts with growing pauses; main: `:<sha>` + `:main-latest`; tag `vX.Y.Z`: `:<sha>` + `:X.Y.Z` | the push fails |
| Deploy dev (gitops) | main: commits the new tag to `seatlock-gitops` `values-dev.yaml` (ArgoCD rolls it out) | the push to seatlock-gitops fails (3 attempts) |
| Prod approval | main, **no agent**: "Promote <sha> to prod?" for 15 min. **Approved:** tag `prod-<sha>` in ECR and commit the sha to `values-aws.yaml` (ArgoCD rolls prod, on the next start if the instance is stopped). Rejected / no answer: recorded, nothing deployed | never (only an aborted build ends ABORTED) |

- **Branches:** every branch runs everything up to Trivy; only `main` and release tags publish. Each branch gets its
  own Sonar projects (`seatlock-backend-<branch>`), so main's results are never overwritten.
- **Triggers:** the multibranch job scans GitHub every 2 minutes (GitHub cannot reach this laptop, so no webhook).
- **Results:** `build-summary.md` (stage times, tests, coverage, gates, CVE counts, pushed images and digests), JUnit
  and coverage reports, the Dependency-Check view, Trivy reports, and a Slack message in `#seatlock-ci` for
  failures, "back to normal" and green `main` builds, naming the failing stage.
- **Status badge:** the embeddable-build-status plugin serves
  `http://localhost:8090/buildStatus/icon?job=seatlock%2Fmain`; it is not embedded here because GitHub cannot reach
  this laptop's Jenkins.
- **Typical times:** about 10 minutes for a `main` build with warm caches (the first run also downloads the NVD and
  the Trivy database once).

Design and the findings of the first runs: [docs/progress/P13.md](docs/progress/P13.md) and
[docs/interview-notes.md](docs/interview-notes.md#p13--ci-jenkins-sonarqube-nexus-dependency-check-trivy).

## Run on Kubernetes (minikube + ArgoCD, GitOps)

The cluster runs what the [seatlock-gitops](https://github.com/NiranjanPT/seatlock-gitops) repository says: a Helm
chart (`charts/seatlock`) with `values-dev.yaml`, synced by ArgoCD (auto-sync, prune, self-heal). Nobody deploys with
`kubectl apply`: every green `main` build commits its image tag to `values-dev.yaml` ("Deploy dev (gitops)"), ArgoCD
rolls it out, and a rollback is a `git revert` of that commit.

```
Jenkins (main) ─push images─► Nexus ◄─pull (nexus:8092)─┐
      └─ commit tag ─► seatlock-gitops ◄─poll 3 min─ ArgoCD ─► minikube: namespace seatlock-dev
```

**One-time setup** (in this order; the steps marked *you* need sudo or a password):
```bash
sudo apt install mkcert libnss3-tools && mkcert -install      # you: local CA into the system store and Chrome
make devtools-up                                               # Nexus must run: the cluster pulls from it
make k8s-up                                                    # minikube v1.37.0, 4 CPU, 7 GB, ingress + metrics-server
echo "$(minikube ip) seatlock.local s3.seatlock.local argocd.seatlock.local mail.seatlock.local grafana.seatlock.local" | sudo tee -a /etc/hosts   # you
make k8s-secrets      # you type the seatlock-pull password; the rest comes from .env (never in git)
make k8s-tls          # mkcert certificate -> Secret seatlock-tls
make k8s-push-minio   # you type the seatlock-ci password; pushes seatlock/minio only if Nexus lacks it
make argocd-up        # ArgoCD (pinned) + the app-of-apps; the first sync takes ~3-5 minutes
make k8s-status       # minikube, ArgoCD sync/health, pods, image tag, HPA, Nexus attachment, free disk
```

| URL | What |
|---|---|
| https://seatlock.local | the app (SPA, `/api`, `/ws` over `wss://`); empty except the bootstrap admin from `.env` |
| https://s3.seatlock.local | MinIO for the browser's presigned poster upload (CORS: the app's origin only) |
| https://mail.seatlock.local | Mailpit, the ticket emails |
| https://argocd.seatlock.local | ArgoCD |

- **ArgoCD admin password:** first login with `argocd admin initial-password -n argocd`, then change it and delete
  `argocd-initial-admin-secret`. If the initial password does not work, or is forgotten: **reset** it by putting a new
  bcrypt hash into `argocd-secret` (commands in the
  [seatlock-gitops README](https://github.com/NiranjanPT/seatlock-gitops#argocd-admin-password); summary in
  [`scripts/ci-bootstrap.md`](scripts/ci-bootstrap.md) section 5). `make argocd-up` keeps a reset password.
- **curl and the mkcert certificate:** curl must use the system CA store (where `mkcert -install` put its CA).
  `/usr/bin/curl` does; Anaconda's curl brings its own list and fails with "unable to get local issuer certificate":
  run `PATH=/usr/bin:$PATH BASE_URL=https://seatlock.local make smoke`.
- **Images** come from the local Nexus: the node reaches the Nexus container as `nexus:8092` over the host-only
  minikube network (plain HTTP for that one registry name, a read-only pull user). Nothing is published to the LAN.
- **Hardening:** non-root, read-only root filesystem, no capabilities, seccomp, no ServiceAccount token; booking-service
  autoscales 1-2 (HPA on CPU); PodDisruptionBudgets; NetworkPolicies are in the chart but off on minikube (its CNI does
  not enforce them) and on for k3s.
- **Secrets** are Kubernetes Secrets created from `.env` by `make k8s-secrets`: base64, not encrypted at rest on
  minikube. On AWS they come from SSM Parameter Store through External Secrets instead (see [Secrets](#secrets)).
- **Memory:** the cluster (all pods, monitoring included) needs about 5-5.5 GiB of its 7 GiB cap; Nexus must run for
  pulls. Stop SonarQube when no pipeline runs, and stop the cluster (`make k8s-down`) before a pipeline run on a 16 GB
  host.
- `make k8s-down` stops the cluster and keeps everything; deleting it is a deliberate `minikube delete`.

Design, the verification and its numbers: [docs/progress/P14.md](docs/progress/P14.md),
[docs/interview-notes.md](docs/interview-notes.md#p14--kubernetes-helm-argocd-gitops).

## Deployment on AWS

**Prod** runs on one EC2 instance in Sydney (`ap-southeast-2`) with k3s, deployed by ArgoCD from
`seatlock-gitops` (`values-aws.yaml`), exactly like dev. It costs money only while it runs: it is **stopped** between
sessions and a nightly schedule stops it anyway.

```
Jenkins (main) ─push─► ECR ◄─pull (instance role, kubelet credential provider)─┐
   └─ you approve ─► tag prod-<sha> + commit to values-aws.yaml ◄─poll─ ArgoCD ─► k3s on EC2 (m7i-flex.large)
browser ─https (Let's Encrypt, your IP only)─► Traefik ─► web / gateway ─► services; posters ─presigned─► S3
```

- **Infrastructure:** Terraform in [`infra/terraform`](infra/terraform) (stacks `shared` = ECR, the CI's push policy,
  the budget; `prod` = VPC without NAT, the node, Elastic IP, auto-stop, the posters bucket). Host configuration:
  Ansible in [`infra/ansible`](infra/ansible) (hardening, pinned k3s with secrets encryption, ECR pulls by the instance
  role, Traefik with Let's Encrypt, ArgoCD, the three Secrets, the root app); a second run reports `changed=0`.
- **Address:** `https://54-253-95-49.sslip.io` (Elastic IP + sslip.io). Port 80 is open to the world for the ACME
  challenge and the redirect only; 443, SSH and the k3s API accept only your IP.
- **Not on AWS:** monitoring (memory), MinIO (real S3 instead). Mailpit stays, reachable by port-forward only.

**Every session** (the guard rails are in [`scripts/aws.sh`](scripts/aws.sh)):
```bash
timedatectl                 # "System clock synchronized: yes" first: AWS rejects requests from a skewed clock
make aws-myip               # FIRST, every session: allow only your current IP (/32) for 22, 443, 6443
make aws-hotspot            # instead, on the Jio hotspot: SSH/kubectl need the carrier block (see below)
make aws-start              # start the instance (state change only); waits for the page, then for the APIs (~4-5 min)
make aws-status             # state, host, your IP vs the rule, next auto-stop, ArgoCD, budget, credits left, drift
make aws-autostop-pause     # a session past 01:30 IST: skip the nightly stop (the idle alarm stays)
make aws-autostop-resume    # ALWAYS before you leave
make aws-stop               # stop: EBS and the Elastic IP are kept, so the data and the certificate come back
```

| Target | What it does |
|---|---|
| `aws-plan`, `aws-apply`, `aws-up` | Terraform plans of both stacks, saved for review; apply exactly those plans (asks "yes") |
| `aws-ssh`, `aws-kubeconfig`, `aws-ansible`, `aws-smoke` | SSH, the kubeconfig (`~/.kube/seatlock-aws`, 0600), the playbook, `smoke.sh` against the host; each checks your IP first |
| `aws-demo-open`, `aws-demo-close` | open 443 to everyone for a demo, and close it again afterwards |
| `aws-plan-destroy`, `aws-destroy`, `aws-destroy-all` | show what would go; destroy prod (asks for the account id); also the shared stack |

- **Auto-stop, two safety nets:** EventBridge Scheduler stops the instance every night at **01:30 IST** (a role that
  may only `ec2:StopInstances` on this instance), and a CloudWatch alarm stops it after **60 min below 20 % CPU**
  (measured idle: 17.4–18 %). `aws.sh` reads the real instance state before every plan, so a stop by either net never
  makes the next apply start the instance again.
- **After a start, the page comes first and the APIs ~4–5 min later** (the five JVMs, Flyway, Kafka). Until then the
  API answers 503. `aws-start` therefore waits for `/healthz` and then until `GET /api/v1/movies` returns 200 and auth
  answers its refresh probe (401 without a cookie), printing "warming up" with the elapsed time (timeout 8 min,
  `API_WAIT_S` overrides it).
- **Stop/start** keeps everything durable: the databases, the posters, the certificate (no new issuance). Redis and
  Mailpit start empty by design (caches, 5-min locks, rate-limit buckets; a test inbox).
- **Destroy/recreate** comes back **empty** (Decision 10) on a **new Elastic IP, so a new host**: commit the new
  `publicUrl`, start with Let's Encrypt staging, then switch (runbook in
  [docs/progress/P16.md](docs/progress/P16.md#f-t1-runbook-lets-encrypt-staging--production)). Details:
  [infra/terraform/README.md](infra/terraform/README.md).
- **On the Jio hotspot:** carrier-grade NAT uses a different public IP per destination port, so with a /32 HTTPS
  works but SSH and kubectl time out. `make aws-hotspot` allows the carrier's block for this session; `make aws-myip`
  restores the strict rule.
- **Clock:** on 7 Dec the laptop clock jumped 5 h 30 min ahead after a suspend (RTC in local time for a Windows dual
  boot), and every AWS call failed until it was synced. Hence `timedatectl` first.

**Cost** (Sydney prices, 7 Dec; Free plan with credits, budget `seatlock-monthly` alerts at $5 and $10 actual and
$20 forecast, credits not subtracted):

| Resource | Running, per hour | Stopped, per month | Destroyed, per month |
|---|---|---|---|
| EC2 m7i-flex.large (2 vCPU, 8 GiB) | $0.1197 | $0 | $0 |
| Elastic IP (public IPv4) | $0.0050 | $3.65 | $0 |
| EBS gp3 30 GB, encrypted | $0.0039 | $2.88 | $0 |
| ECR (6 repos, lifecycle-limited) | ~$0.0005 | ~$0.20–0.40 | ~$0.20–0.40 (shared stack kept) |
| S3 posters, VPC, S3 gateway endpoint, IAM, scheduler, 1 alarm, budget | ~$0 | ~$0 | $0 |
| **Total** | **≈ $0.13/h (≈ $3.10 per 24 h)** | **≈ $6.9/month** | **≈ $0.40/month** |

No NAT gateway, load balancer, EKS or managed databases. Spent by 14 Dec 2026, a week of building and verifying:
**$2.36** (gross). The $5 alert will fire every month from the stopped baseline alone; that is expected.

Design, verification and findings: [docs/progress/P16.md](docs/progress/P16.md),
[docs/interview-notes.md](docs/interview-notes.md#p16--aws-terraform-ansible-k3s-gitops-prod).

## Secrets

No secret value is in git, in a Terraform state or plan, in a Helm value or in a log. Where each value lives:

| Environment | Source of truth | How it reaches the pods |
|---|---|---|
| local (`docker compose`, `mvnw`) | `.env` (git-ignored) | environment variables |
| minikube | `.env` | `make k8s-secrets` writes the Kubernetes Secrets `seatlock-{jwt,db,admin,s3,registry}` |
| AWS prod | **SSM Parameter Store**, `/seatlock/prod/*` (SecureString, AWS-managed key) | **External Secrets Operator** renders `seatlock-jwt`, `seatlock-db`, `seatlock-admin` |

The chart only names the Secrets and their keys, so a Deployment does not know where a value comes from.

**On AWS (P17):**
```
~/.config/seatlock/aws/* (0600) ─TF_VAR (ephemeral)─► Terraform stacks/secrets ─value_wo (write-only)─► SSM
SSM ─read with the instance profile (IMDSv2), /seatlock/prod/* only, only from the Elastic IP─► ESO ─► Secret ─► pod
```
- **Terraform writes without storing.** The values are write-only arguments (`value_wo`), so they are sent to AWS and
  never kept in the state or a plan file. Terraform therefore cannot see that a value changed: `value_wo_version` per
  secret says so. The secrets have their own stack and state (`stacks/secrets`), so start, stop and myip never need a
  value.
- **The node reads, nobody else.** The node role may read `/seatlock/prod/*` and only from the node's Elastic IP
  (`aws:SourceIp`, taken from the EIP resource, never a literal), so copied instance credentials are useless elsewhere.
  There is no access key on the cluster. The `ClusterSecretStore` serves the namespace `seatlock-prod` only.
- **NetworkPolicy:** ESO's pod accepts no ingress and may reach DNS, the API server, IMDS and public HTTPS (a
  NetworkPolicy cannot match a DNS name like SSM's, and an SSM VPC endpoint costs money). In `seatlock-prod` only
  catalog may reach IMDS (and S3, for presigned poster URLs); SSM is blocked for every app pod.
- **One ESO pod, no admission webhook** (its webhook and cert-controller would be two more pods on an 8 GiB node). The
  gap: an invalid `ExternalSecret` or `ClusterSecretStore` is not rejected at admission, only by the CRD's schema. The
  guards are kubeconform in seatlock-gitops' `scripts/validate.sh` (CI) and ArgoCD's sync status.
- **Why Parameter Store and not Secrets Manager:** standard parameters are free; Secrets Manager costs $0.40 per secret
  per month and adds managed rotation and replicas, which SeatLock does not use.
- **ESO owns the Secrets:** a deleted Secret is back within seconds, with the same value. A parameter that disappears
  from SSM never empties a Secret in use (`deletionPolicy: Retain`), and ArgoCD never prunes an ExternalSecret.
- **Rotation** ([docs/runbooks.md](docs/runbooks.md), "Rotating a secret"): new value in the file → `value_wo_version`
  + 1 (a commit without the value) → `make aws-secrets-apply` → `make aws-secrets-sync` → `secrets.<name>.revision` + 1
  in `values-aws.yaml`, which restarts only the pods that read that Secret. auth applies a changed `ADMIN_PASSWORD` to
  the bootstrap admin at startup and ends the admin's sessions.

| Target | What it does |
|---|---|
| `aws-secrets-plan`, `aws-secrets-apply` | plan / write the parameters (values from `~/.config/seatlock/aws`) |
| `aws-secrets-sync` | ESO reads SSM now instead of within the hour, and waits for it |
| `aws-secrets-check` | OK/FAIL only, never a value: file = SSM = Secret, and no value in any Terraform state or git history |

Design, verification and findings: [docs/progress/P17.md](docs/progress/P17.md),
[docs/interview-notes.md](docs/interview-notes.md#p17--secrets-ssm-parameter-store--external-secrets).

## Observability (Prometheus, Grafana, Alertmanager → Slack, Loki)

Everything is deployed by ArgoCD from [seatlock-gitops](https://github.com/NiranjanPT/seatlock-gitops): the
platform (kube-prometheus-stack, Loki, Alloy: `argocd/apps/`, values in `monitoring/`) and SeatLock's own part in the
app's chart (ServiceMonitors, 23 alert rules, six dashboards as JSON).

```
5 services /actuator/prometheus ─┐
postgres/redis/kafka exporters ──┼─► Prometheus ─► alert rules ─► Alertmanager ─► Slack #seatlock-alerts (FIRING + RESOLVED)
kubelet, kube-state-metrics ─────┘        └──────────────► Grafana ◄── Loki ◄── Alloy ◄── pod logs (JSON, correlationId)
```

**One-time setup**, after the Kubernetes setup above:
```bash
make k8s-tls             # adds grafana.seatlock.local to the certificate (and the monitoring namespace)
make monitoring-secrets  # Grafana admin + /metrics auth (generated), the postgres-exporter's read-only role, and the
                         # Slack bot token for #seatlock-alerts (you paste it; it is tested with one message first)
# then ArgoCD syncs argocd/apps/{monitoring,loki,alloy}.yaml from git
make monitoring-status   # apps, pods, Prometheus targets up/down, alerts firing, Slack counters, Loki
```

| URL | What |
|---|---|
| https://grafana.seatlock.local | Grafana, folder **SeatLock**: Overview (RED), Booking business, JVM, Kafka & outbox, Infrastructure, Logs by correlationId. Login `admin`, password: `kubectl -n monitoring get secret grafana-admin -o jsonpath='{.data.admin-password}' \| base64 -d` |
| `kubectl -n monitoring port-forward svc/prometheus-operated 9090` | Prometheus (no Ingress on purpose: it has no login) |
| `kubectl -n monitoring port-forward svc/alertmanager-operated 9093` | Alertmanager: active alerts, silences |

- **Metrics:** RED per service (p95 from nine shared histogram buckets, `common/src/main/resources/seatlock-metrics.yml`),
  JVM/USE, and business metrics: holds, 409 conflicts, bookings by status, checkout p95, outbox oldest-event age,
  dead letters, consumer lag, rate-limit decisions (including requests let through while Redis was down). Labels
  only from closed sets: no user, seat or request ids.
- **Alerts:** each with a severity and a runbook in [docs/runbooks.md](docs/runbooks.md); unit-tested with
  `promtool test rules` in the seatlock-gitops pipeline.
- **Logs:** paste the "Ref" from an error toast (the `X-Correlation-Id`) into the Logs dashboard: every line of that
  request from the gateway, booking, the outbox and notification, in time order.
- **Alert drills** prove an alert end to end (fire → Slack → recover → resolved → Slack). Each one pauses ArgoCD
  self-heal and always resumes it: `make drill-redis`, `make drill-service S=catalog-service`, `make drill-dlt`.
  `make argocd-pause REASON=... / argocd-resume` for a manual maintenance window; `make status` shows a red line
  while it is paused.
- **Sized for the 7 GiB node:** the monitoring namespace uses ~950 MiB (one replica each, Prometheus 2 days,
  Loki 48 h). No tracing yet (it doesn't fit the memory budget); correlationId + Loki covers "what happened to this
  request".

Design, the verification (all targets, the drills with timestamps, memory) and the findings:
[docs/progress/P15.md](docs/progress/P15.md), [docs/interview-notes.md](docs/interview-notes.md#p15--observability-metrics-dashboards-alerts-logs).
