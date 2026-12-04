# SeatLock: interview notes

Short, explainable reasons behind each design decision, collected per build step.

## P0 – Local infra

### Why, for interviews
- **Redis `noeviction`:** when memory is full, Redis rejects writes instead of silently evicting a seat lock
  (which `allkeys-lru` would do). Persistence is off: locks live only 5 minutes, and the DB (`@Version` + sweeper)
  is the source of truth.
- **Kafka with three listeners:** `INTERNAL` (`kafka:29092`) for containers, `EXTERNAL` (`localhost:9092`) for the
  host, `CONTROLLER` for KRaft consensus. The broker advertises a different address to each kind of client, which
  fixes the classic "Kafka works in Docker but not from my laptop" bug.
- **Kafka auto-create topics off:** a misspelled topic name fails loudly instead of creating a topic nobody reads.
- **Postgres healthcheck with `-h 127.0.0.1`:** during first-boot init Postgres listens only on a Unix socket, so
  forcing TCP keeps the container unhealthy until `init.sql` has finished.
- **Credentials in a git-ignored `.env`:** compose refuses to start if one is missing (`${VAR:?}`), and nothing
  secret is ever in git.
- **Kafka healthcheck = `kafka-broker-api-versions`:** proves the broker is serving requests, not just that the
  port is open. It runs with a 64 MB heap so it fits inside the container's memory limit.

### Deviations from plan
- **`make infra-up` runs `bucket-init` separately:** `docker compose up --wait` treats a one-shot container that
  exits 0 as a failure. The target waits for the long-running services (`--scale bucket-init=0`), then runs
  `docker compose run --rm bucket-init` and uses its real exit code. A plain `docker compose up -d` still runs
  `bucket-init`.
- **Kafka UI heap is 50% of its limit, not 60%:** it idled at 272 of 384 MiB, so this leaves room for metaspace
  and threads.
- **Kafka broker heap is 384 MB:** the CLI healthcheck runs inside the same 768 MB limit.

## P1 – auth-service

### Why, for interviews
- **JWT library is Nimbus JOSE+JWT, not jjwt:** Boot 4 runs on Jackson 3, and `jjwt-jackson` still pulls in
  Jackson 2. Nimbus has no Jackson dependency, needs no framework, and is what Spring Security itself uses.
- **JWT code lives in `common` (`JwtService`), not in Spring Security's resource server:** the reactive gateway and
  the servlet services must apply exactly the same rules (HS256 only, issuer, expiry with 30 s of clock skew). One
  framework-neutral class guarantees that.
- **HS256, not RS256:** every verifier is our own service, so a shared secret is enough. The trade-off is that any
  holder of `JWT_SECRET` could mint tokens. RS256 plus a JWKS endpoint would be next if outsiders had to verify
  tokens. The secret must be at least 32 bytes (256 bits), or startup fails.
- **The parser rejects `alg: none` and any algorithm except HS256.** Unsigned and algorithm-switched tokens are the
  classic JWT attacks.
- **Access token is short (15 min) and stateless; refresh token is long (7 days), opaque and stateful:** verifying
  the access token needs no DB call, and the refresh token is the revocable part. Logout cannot recall an access
  token that is already issued; the short TTL bounds that window.
- **Refresh tokens are stored as SHA-256 hashes, not BCrypt:** the token is 256 random bits, so brute-forcing a hash
  is hopeless anyway. Lookup also needs a deterministic, indexable hash, which BCrypt is not because it is salted.
- **Rotation with reuse detection (OAuth 2.0 Security BCP):** each refresh revokes the old token and issues a new
  one in the same family. If a revoked token comes back, the client or an attacker holds a copy, so the whole family
  is revoked.
- **`noRollbackFor = InvalidRefreshTokenException`:** reuse detection revokes the family and then throws. Without
  this, Spring would roll back the revocation along with the exception.
- **Race-safe rotation:** `UPDATE … SET revoked_at = now WHERE id = ? AND revoked_at IS NULL` is an atomic
  compare-and-set, so of 10 parallel refreshes exactly one wins (tested). The losers then hit the reuse check and
  revoke the family, which is the strict BCP behaviour: a duplicated refresh is treated as theft.
- **Passwords: BCrypt cost 10 and at most 72 *bytes*:** BCrypt ignores everything after byte 72. A custom
  `@MaxUtf8Bytes(72)` constraint is used because `@Size` counts characters, and emoji are 4 bytes each.
- **Login doesn't reveal which emails exist:** an unknown email and a wrong password give the identical 401 body.
  For an unknown email the service still runs a BCrypt check against a dummy hash, so timing gives nothing away
  either.
- **Emails are lower-cased and trimmed before storage and lookup, plus a unique index:** the index catches two
  registrations racing past `existsByEmail` (`DataIntegrityViolationException` → 409).
- **Table `users`, not `user`:** `user` is a reserved word in PostgreSQL.
- **UUIDv7 primary keys:** time-ordered, so inserts append to the B-tree instead of splitting random pages (as v4
  does).
- **`ddl-auto: validate`:** Flyway owns the schema and Hibernate only checks that it matches. It caught a real
  mismatch during development (`char(64)` vs `String`).
- **No CSRF protection and no session:** CSRF exploits cookies the browser attaches automatically. A bearer header
  can't be added by a foreign page.
- **Security errors use the same ProblemDetail format as everything else:** the entry point and access-denied
  handler pass errors to MVC's `HandlerExceptionResolver`, so 401 and 403 come out of `@RestControllerAdvice` with
  `WWW-Authenticate: Bearer`.
- **Secrets have no defaults** (`JWT_SECRET`, `DB_PASSWORD`, `ADMIN_PASSWORD`), and `@Validated` configuration
  properties fail startup with a clear message. Non-secrets (DB URL, TTLs) do have local defaults.
- **Testcontainers uses the same `postgres:18.7-alpine3.24` image as compose:** `@ServiceConnection` wires the
  DataSource automatically, and the cached Spring context means all IT classes share one container.

### Deviations from plan
- **`token_hash` is `VARCHAR(64)`, not `CHAR(64)`:** `char(n)` is blank-padded `bpchar` in PostgreSQL. Hibernate
  validation flagged it against a `String` field, and PostgreSQL's own docs recommend `varchar`/`text` over `char(n)`.
- **`UserDetailsServiceAutoConfiguration` is excluded:** without it, Boot creates an in-memory user and logs a
  generated password, which this JWT-only service doesn't use.

### Gotcha: VS Code Java extension and Maven sharing `target/`
The VS Code Java extension (Eclipse JDT) compiles into the same `target/classes` as Maven. Once, its stale
classpath turned MapStruct's generated `UserMapperImpl` into a stub that throws "Unresolved compilation problems",
and that stub overwrote Maven's correct class. The symptom: "No qualifying bean of type UserMapper", even though
the class existed. Fix: run *Java: Clean Java Language Server Workspace* after changing a POM, or let the IDE
finish importing before running `./mvnw`.

### Follow-ups
- A scheduled purge of expired/revoked `refresh_tokens` rows.
- Correlation-ID filter and JSON logs (P7). The gateway reuses `JwtService` (P6).

## P2 – Catalog service

### Why, for interviews

**Data model**
- **A seat's id is its label (`A7`), not a UUID:** it is unique within a layout, stable, and readable in logs and in
  booking's Redis lock key `seat:{showId}:A7`. Seats are an `@ElementCollection` keyed by `(layout_id, row_label,
  seat_number)`: a seat never exists outside its layout, so it needs no surrogate id.
- **A layout is locked once its screen has shows (409 `layout-locked`):** booking keys seat state by seat id, so
  changing seats under scheduled shows would orphan holds and bookings.
- **No two shows on a screen may overlap, enforced twice:** the service checks first, so it can give a readable
  409. A PostgreSQL `EXCLUDE USING gist (screen_id WITH =, tstzrange(start, end) WITH &&)` constraint then catches
  anything that slips past the check. Ranges are half-open `[start, end)`, so back-to-back shows are allowed.
  `btree_gist` is needed to mix `=` on a uuid with `&&` on a range; it is a trusted extension, so no superuser is
  required.
- **`end_time` is stored, not computed on read:** it is start + movie duration. The exclusion constraint can only
  use columns, and storing it makes the overlap query trivial.
- **The screen row is locked (`SELECT … FOR UPDATE`) both when scheduling a show and when replacing a layout:**
  the two operations run one after the other, so a show can never be created against a layout that is being
  swapped out.
- **Times are stored in UTC (`timestamptz`); dates are interpreted in the cinemas' zone (Asia/Kolkata):** "shows on
  10 Dec" means 10 Dec IST. A 00:30 IST show is still 9 Dec in UTC. One class (`CatalogTime`) owns that conversion.
- **Prices are `NUMERIC(10,2)` and `BigDecimal`, never `double`:** floating point can't represent 0.10 exactly.
  The scale is normalised to 2 in the entity, so 250 and 250.00 come back identical.
- **Genres are a `varchar(30)[]` with a GIN index:** there is no join table, and `genres @> ARRAY['Action']` is an
  index lookup. Genres are normalised ("sci-fi" becomes "Sci-Fi") both on save and in the filter, so the match can
  be exact.
- **Deletes are refused (409) while something still references the row,** for example a movie with shows. The FKs
  are `ON DELETE RESTRICT`, so the database enforces the same rule.

**API**
- **Search uses JPA `Specification`s:** each optional filter adds a predicate only when present. There is no
  string-concatenated JPQL. `LIKE` wildcards in user input are escaped, so `100%` matches literally. The city and
  date filters are an `EXISTS` subquery over shows.
- **`page`/`size` are validated (size ≤ 50) and the sort order is fixed:** a client `sort=` could name an unknown
  property (a 500 error) and would multiply cache keys. The order is release date, then title, then id, which is
  total, so pages never skip or repeat a movie.
- **We return our own `PageResponse` record, not Spring's `Page`:** its JSON is a stable contract, and it caches
  cleanly.
- **`hibernate.default_batch_fetch_size: 50`:** lazy collections such as show prices load in one query per 50
  parents instead of one each. That cures N+1 queries without a fetch join for every collection.
- **Admin endpoints use the same RESTful paths with `POST`/`PUT`/`DELETE`, not an `/admin` prefix** (decision 1). The
  gateway routes by path, and the HTTP method decides who may call.
- **Security has two layers:**
  - URL rules: `GET` on catalog paths is public, everything else needs a token.
  - `@PreAuthorize("hasRole('ADMIN')")` on the `*AdminController` classes.

  If a URL rule is loosened by mistake, admin endpoints stay protected. A USER token gets 403 ProblemDetail
  (tested).
- **The internal endpoint (`GET /internal/v1/shows/{id}`) needs a valid JWT of any role:** booking forwards the
  user's token, and catalog re-validates it (decision 6). The gateway never routes `/internal/**`. Its response
  type, `ShowSeatingInfo`, lives in `common`, so both services compile against one contract.
- **MapStruct only maps entity → DTO, with `unmappedTargetPolicy = ERROR`:**
  - A DTO field nothing fills breaks the build instead of silently being null.
  - Writes go through entity methods (`movie.update(...)`, `show.reschedule(...)`) that keep invariants, e.g. the
    end time.
- **409s have specific `type`s** (`show-overlap`, `layout-locked`, `resource-in-use`, `duplicate-screen`,
  `concurrent-update`), so a client can react to each one.

**Redis cache**
- **JSON with one concrete type per cache (`JacksonJsonRedisSerializer<MovieResponse>` etc.):**
  - Not JDK serialization: those values are opaque bytes and every class must be `Serializable`.
  - Not polymorphic default typing: that puts class names in the JSON, and attacker-controlled class names are the
    classic Jackson deserialization-gadget vulnerability.
  - A value can only ever become that one DTO, and `redis-cli GET` shows readable JSON.
- **Each cache has its own TTL,** based on how stale the data may be: showtimes 2 min, because shows drop off the
  list as they start; movie details 30 min.
- **Evict exactly what a write changes:**
  - A movie update evicts that movie, all search pages, and show details (which embed the movie).
  - Any show write evicts search pages, because the city/date filters match movies through their shows.
  - Theatre and screen renames evict show details and showtimes.
  - Layout changes need no eviction, because they are only allowed while a screen has no shows.
- **`transactionAware()`:** evictions run after the DB commit. Evicting before the commit would let a concurrent read
  re-cache the old row for a whole TTL.
- **`allEntries` eviction uses `SCAN`, not `KEYS`:** `KEYS` blocks single-threaded Redis while it walks every key,
  and that Redis also holds booking's seat locks.
- **`disableCreateOnMissingCache`:** a typo in a cache name fails instead of silently creating a cache with default
  (JDK) serialization.
- **`LoggingCacheErrorHandler`:** if Redis is down, full (`noeviction`!) or holds an unreadable entry, the read falls
  back to PostgreSQL. The cache is an optimisation, never a dependency (tested with a corrupted entry).
- **Keys are compact, URL-encoded and normalised** (`catalog::movies::q=&city=pune&...&page=0&size=20`):
  `?city=Pune` and `?city=pune` share an entry, and keys contain no spaces that break shell tooling.

**Posters (S3 presigned URLs)**
- **Image bytes never pass through the service:** the browser `PUT`s straight to S3/MinIO with a 10-minute
  presigned URL. The service needs no upload buffering, has no request-size limits to tune, and avoids a slow-client
  thread drain.
- **The signature covers the `Content-Type`:** an upload with a different type gets 403 from S3/MinIO itself
  (tested). Only jpeg/png/webp URLs are issued.
- **A confirm step with `HEAD`:** a presigned `PUT` can't limit size or prove the upload happened. On confirm the
  service checks that the object exists, that its key is under `movies/{thisMovie}/` (so you can't claim another
  movie's object) and that its type and size (≤ 5 MB) are allowed. Rejected objects are deleted, and the previous
  poster is deleted when it is replaced.
- **Downloads go through `GET /api/v1/movies/{id}/poster`, which returns a 302 to a 15-minute presigned GET:**
  - The bucket stays private.
  - Movie JSON holds only that stable path, so it can be cached for 30 minutes without ever containing an expired
    URL.
- **Credentials:** explicit keys locally (MinIO). On AWS, leave them blank and the SDK's default chain uses the
  instance's IAM role, so no long-lived keys sit in config.
- **`requestChecksumCalculation(WHEN_REQUIRED)`:** recent AWS SDKs add CRC checksums to every request by default,
  which S3-compatible stores like MinIO may not support. Path-style URLs are also needed for MinIO.
- **The Netty async HTTP client is excluded:** only the synchronous Apache client is used.

**Demo data and tests**
- **Demo data only exists under the `demo` profile,** so it can never touch a real environment by accident. It is
  idempotent (skips if any movie exists, so a restart or second replica doesn't duplicate it). It goes through the
  services, so it obeys the same rules as admin input.
- **Testcontainers use the same images as compose:** `postgres:18.7-alpine3.24`, `redis:8.12.0-alpine3.23`, and
  `seatlock/minio:2025-10-15` through `GenericContainer` (decision 8). MinIO's endpoint and keys are wired with a
  `DynamicPropertyRegistrar`.
- **A test inserts an overlapping show with raw SQL** to prove the DB constraint holds even if the service check is
  bypassed.
- **`DemoDataSeederIT` has its own profile set,** so Spring builds a separate context with its own empty database,
  and its counts are exact.

### Deviations from plan
- **`genres` is `varchar(30)[]`, not `text[]`:** Hibernate binds the filter value as `varchar[]`, and PostgreSQL has
  no `text[] @> varchar[]` operator. The first search IT failed with "operator does not exist".
- **Screen names are unique per theatre, case-insensitively,** through a unique index on `(theatre_id, lower(name))`,
  matching the service check.
- **Added `GET /api/v1/theatres/{t}/screens/{s}/layout` (public)** and a 503 `storage-unavailable` problem for
  S3/MinIO outages.
- **Three small extra commits:**
  - Transaction-aware evictions.
  - Price scale normalisation, found in the manual smoke test.
  - Compact cache keys: the smoke test showed `record.toString()` keys with spaces.

### Gotcha: the VS Code Java extension again
The VS Code Java extension rebuilt `catalog-service/target` while Maven was compiling and running tests. The
symptoms were absurd errors such as "SeatCategory cannot be converted to SeatCategory" and JUnit "ClassSelector
resolution failed". Builds during development ran on a copy of the repo in a scratch folder. In the working folder,
`./mvnw verify` passes once the IDE has finished building, while `./mvnw clean verify` raced with it.

### Follow-ups
- There is no cleaning buffer between shows, and changing a movie's duration doesn't update the end times of shows
  already scheduled.
- Presigned URLs carry the S3 endpoint's host. In Kubernetes the browser-facing endpoint may differ from the
  in-cluster one, so a separate public endpoint setting may be needed.
- P6: the gateway must not route `/internal/**`.
- Deleting a show doesn't check for bookings (booking-service owns those). Add a guard once P3/P5 exist.
- CI (P13): the Jenkins agent needs the `seatlock/minio:2025-10-15` image built (`docker compose build minio`)
  before the catalog ITs run.
