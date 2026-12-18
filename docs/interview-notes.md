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

**Why the system starts empty, and how tests get data** (the P2 demo seeder was removed in P7, decision 10)
- **No seed or demo data in any environment, local included.** Every environment starts with only the bootstrap admin
  (`ADMIN_EMAIL`/`ADMIN_PASSWORD`), who creates theatre → screen + seat layout → movie + poster → show through the API.
  - Fake data can never leak into a real environment, because no code path creates it.
  - The admin flow is exercised from day one, exactly as a real operator will use it (`docs/api.http` is that script).
  - Tests own their data: every IT builds its fixtures, `scripts/smoke.sh` creates and deletes its own catalog, and
    Playwright/k6 (P18) will do the same through the admin API.
- **Testcontainers use the same images as compose:** `postgres:18.7-alpine3.24`, `redis:8.12.0-alpine3.23`, and
  `seatlock/minio:2025-10-15` through `GenericContainer` (decision 8). MinIO's endpoint and keys are wired with a
  `DynamicPropertyRegistrar`.
- **A test inserts an overlapping show with raw SQL** to prove the DB constraint holds even if the service check is
  bypassed.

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

## P3 – Booking core

### Why, for interviews

**The problem.** Two people click the same seat in the same millisecond. Exactly one may get it, and a group of
seats (A1+A2) is all-or-nothing: you never get half your seats.

**Two independent guards; either one alone stops a double booking**
1. **Redis lock per seat:** `SET seat:{showId}:{seatId} <holdId> NX EX 300`, done for all seats of a request by one
   Lua script. It is the *fast gate*: of 100 concurrent requests for A1, 99 are rejected in Redis in about a
   millisecond and never touch PostgreSQL. Without it, the database would take the whole thundering herd: 100
   transactions queueing on the same row lock.
2. **PostgreSQL conditional update:**
   `UPDATE show_seats SET status='HELD', hold_id=?, … , version = version + 1 WHERE show_id=? AND seat_id IN (…) AND
   status='AVAILABLE'` (or a HELD seat whose hold has expired), inside the transaction that inserts the `seat_holds`
   row.
   - PostgreSQL row-locks every row it updates, so two racing transactions are serialised. The second one re-checks
     the `WHERE` after the first commits and updates 0 rows.
   - If the updated count is less than the number of seats asked for, we throw and the whole transaction rolls back:
     no partial hold.
   - This is the **source of truth**, so it stays correct when Redis lies: a lost key, a failover to a replica that
     missed the write, or Redis being down.

**Why both Redis and `@Version`, and where `@Version` is used**
- Redis is fast but not durable or authoritative: keys can vanish (failover, a restart with no persistence) and
  the lock and the DB are two systems that can disagree. The DB is durable and transactional, but every rejected
  request would cost a transaction and a row-lock wait. Redis takes the load; the DB guarantees correctness.
- `show_seats.version`: the conditional updates bump it. Any code that loads a `ShowSeat` entity and saves it later
  then fails with `OptimisticLockException` instead of overwriting a newer state. Optimistic locking is "compare
  the version you read with the current one".
- `seat_holds.version`: this one decides real races. A user's release, the sweeper on another replica and
  (in P5) checkout may all try to close the same hold. Each one loads the hold, changes its status and flushes
  `UPDATE seat_holds … WHERE id=? AND version=?`; only the first matches. The others get an optimistic-locking
  failure and treat the hold as already closed. No `SELECT … FOR UPDATE` and no distributed lock needed.
- Why the conditional `UPDATE … WHERE status='AVAILABLE'` for seats instead of load-check-save with `@Version`: it
  is one round trip for N seats, it states the business rule in the SQL itself, and it needs no read first. It is
  still optimistic: it compares the state instead of a version number.

**Why Lua scripts**
- A multi-seat hold needs "check every key, then set every key" as one step. Separate `SET NX` calls would let two
  overlapping requests (A1+A2 and A2+A3) each lock one seat and then have to undo, and a crash in between would leave
  half-locked seats. Redis runs a Lua script atomically: no other command runs in the middle. So it is all seats or
  none, with no rollback path.
- **Release must be compare-and-delete** (`if GET == holdId then DEL`), also atomic in Lua. A plain `DEL` after
  `GET` could race: my lock expires, someone else takes the seat, and then my late `DEL` frees *their* lock. That is
  why the lock value is the holdId and not the userId (decision 3): it identifies exactly which hold owns the lock.
- `MULTI`/`EXEC` wouldn't work: a transaction can't branch on a value it reads inside it.
- **Key `seat:{<showId>}:A7` with literal braces** is a Redis Cluster *hash tag*. Only the part in braces picks the
  slot, so all of a show's keys share one slot and a multi-key script is legal on a cluster (otherwise you get
  `CROSSSLOT`). On a single node it changes nothing.

**Order of operations in a hold (`HoldService`)**
1. Validate the request (count ≤ 10, no duplicates).
2. Fetch the show from catalog (cached): it must exist and not have started, and the seats must be in its layout.
3. Create the seat rows lazily (`INSERT … ON CONFLICT DO NOTHING`, idempotent).
4. Enforce one active hold per user per show.
   - The service checks first, and a partial unique index `(user_id, show_id) WHERE status='ACTIVE'` backs the
     check up.
   - A user's own hold that has expired but not yet been swept is expired inline, so it doesn't block them.
5. Generate the `holdId` in Java: it is the lock value, needed before the row exists.
6. Redis Lua acquire. A conflict means 409 with the taken seat ids.
7. DB transaction: insert `seat_holds`, then the conditional update. If that fails, run the Redis compare-and-delete
   (compensation) and rethrow.
- **Redis is never called inside a DB transaction:** a slow Redis would otherwise hold a pooled connection and row
  locks.
- `expiresAt` is computed after Redis accepted, so the DB expiry is not earlier than the lock's. **Either order is
  still safe:**
  - If Redis expires first, a new request passes Redis, but the DB refuses because the seat is still HELD and
    unexpired. 409, and the Redis locks are given back.
  - If the DB expires first, Redis still rejects. 409; retry in a moment.

**Failure modes (the interview favourite)**

| What happens | What the system does |
|---|---|
| **Redis down** (timeout 2 s) | *Fail open to the DB.* The Lua call throws `DataAccessException`, we log a WARN, increment `seatlock_hold_redis_fallbacks_total`, and continue with the DB guard alone. Correctness holds (row locks serialise); we only lose the fast path and pay the 2 s timeout per hold. Release and sweep treat Redis deletes as best-effort. Verified in the smoke test by `docker pause`-ing Redis: the hold succeeded in 2.0 s. |
| **Lock expired but DB still HELD** (sweeper hasn't run yet) | The DB condition treats `HELD AND hold_expires_at <= now` as free, so a new hold can take the seat right away. When the sweeper later expires the old hold, it frees only seats still carrying the *old* hold_id (`WHERE hold_id = ?`) and deletes Redis keys only if they still contain the old holdId. The new hold is untouched. Tested in `HoldExpiryIT`. |
| **Crash between Redis and DB** (locks set, no DB row) | The orphan locks expire after their TTL (≤ 5 min). Meanwhile those seats look AVAILABLE in the seat map but a hold gets 409 from Redis. That's a small, bounded availability loss with no correctness loss: the DB never says HELD without a hold row. |
| **Crash after DB commit, before Redis release** (release/sweep) | The DB is already right (seats AVAILABLE). The stale locks block new holds until their TTL ends, as above. |
| **DB rejects after Redis accepted** (lost key, Redis down then back) | The transaction rolls back completely; compensation deletes this hold's locks (compare-and-delete). Tested by deleting a key in `HoldConcurrencyIT`. |
| **Same user, two requests at once** | Both pass the service check; the partial unique index rejects the second insert, which is mapped to 409 `active-hold-exists` and compensated. |
| **Two replicas sweep the same hold** | Both may load it; `@Version` lets one commit, the other gets an optimistic-lock failure and skips. Conditional updates make repeats harmless. No ShedLock needed. |
| **catalog-service slow or down** | `RestClient` has 2 s connect / 3 s read timeouts. Failures become 503 `catalog-unavailable` instead of piling up blocked threads. Shows already cached (60 s) keep working. |

**Sweeper**
- `@Scheduled(fixedDelay)` every 10 s, a batch of 100 holds, oldest first. Each hold is closed in its own
  transaction, so one bad hold can't stop the batch.
- Fixed *delay* (not rate), so runs never overlap within an instance.
- It isn't needed for correctness (expired holds are already treated as free). It keeps the seat map and hold
  statuses accurate and tidies Redis. With many replicas, `FOR UPDATE SKIP LOCKED` would split the work instead of
  duplicating the reads.

**Catalog client (decision 4)**
- `RestClient` straight to `catalog:8082/internal/v1/shows/{id}`, not via the gateway; the gateway never exposes
  `/internal/**`.
- **Token relay:** an interceptor copies the caller's `Authorization` header. catalog re-validates the JWT
  (decision 6), so no service account is needed.
- **Local Caffeine cache, 60 s, `@Cacheable(sync = true)`:** a show's seats never change once it has shows, and
  prices change rarely. `sync` collapses concurrent misses into a single call, so 100 first requests make one catalog
  call (asserted in the concurrency IT). Errors are not cached.
- **Local, not Redis:** the data is small and the cache keeps working when Redis is down.

**Data model**
- `show_seats` is created **lazily** from catalog's layout on first use (seat map or hold), so catalog never has to
  notify booking. Inserts use the same (layout) order everywhere, so concurrent initialisers wait for each other
  instead of deadlocking.
- **CHECK constraints keep each row consistent:** HELD ⇒ hold_id, held_by and expiry all set; AVAILABLE ⇒ all null.
- `seat_holds.seat_ids` keeps a closed hold's seats (needed to delete the right Redis keys, and later by P5).
- `bookings.hold_id` is unique, so a retried checkout can never book twice (P5).

**Metrics**
- `seatlock_seat_holds_active` is a gauge computed from the DB at scrape time over a partial index. It is a global
  truth, so it is correct after restarts and the same on all replicas: use `max()`, not `sum()`, in Grafana.
- `seatlock_hold_requests_total{outcome}`: held, seats_unavailable, active_hold_exists, rejected, error.
- `seatlock_holds_closed_total{reason}`: released, expired.
- `seatlock_hold_redis_fallbacks_total` is the one to alert on.

**Tests**
- **`HoldConcurrencyIT`, the headline test:**
  - 100 users fire at seat A1 at once over real HTTP, released by a start gate (`CountDownLatch`). The result is
    exactly 1×201 and 99×409 ProblemDetail listing `["A1"]`.
  - Afterwards one HELD row owned by the winner, one hold row, and the Redis value equals the winning holdId with a
    TTL.
  - Timing: about 160 ms with a warm JVM, 1.3–2.2 s when run cold.
  - Overlapping A1+A2 vs A2+A3 (50 threads): one winner, no partial holds in either store.
  - Redis lost the key: the DB alone refuses.
- **`HoldExpiryIT`:** its own context with a 2 s TTL and the sweeper turned off, so the test calls `sweep()` itself
  and every step is deterministic. It covers expiry, takeover before the sweep, and a user's own stale hold.
- **`SeatLocksIT`:** the Lua scripts against real Redis.
- **`CatalogClientIT`:** real HTTP against WireMock, covering token relay, the cache, 404, timeout and 500.
- **`HoldApiIT`:** the API end to end, plus the Prometheus output.
- **`HoldServiceTest`:** the ordering rules, with mocks. A Redis conflict never touches the DB, a DB refusal
  compensates Redis, and Redis down falls back to the DB.

**Likely questions, short answers**
- *"Why not just a DB lock?"*
  - The DB alone would be correct. We do the same check there.
  - Redis is about load: rejecting 99 % of a stampede in memory instead of queueing 100 transactions on one row
    lock.
- *"Why not pessimistic locking (`SELECT … FOR UPDATE`)?"*
  - It holds row locks across the read-modify-write and makes losers wait instead of failing fast.
  - A conditional UPDATE does the check and the write in one statement.
- *"What if the Redis lock expires while the user is paying?"*
  - P5's checkout converts with `WHERE hold_id = ? AND status = 'HELD' AND hold_expires_at > now`, so an expired
    hold can't be confirmed even if its seat was retaken.
  - The DB decides; the TTL only bounds how long a lock can linger.
- *"Redlock?"*
  - Not needed. Redis isn't the source of truth here, so we don't need a lock that is correct across Redis node
    failures. The DB check covers that.
- *"How do you know it works?"*
  - The 100-thread IT asserts both stores agree afterwards.
  - The lost-key IT proves the DB alone holds the line.

### Deviations from plan
- **Hold endpoints are nested:** `GET`/`DELETE /api/v1/shows/{showId}/holds/{holdId}` (decision 1), not the
  playbook's `/api/v1/holds/{id}`.
- **`GET /seats` needs a token,** because booking forwards it to catalog.
- **Lock key has literal braces:** `seat:{<showId>}:A7`, a Cluster hash tag. You approved this, and CLAUDE.md
  decision 3 has a note.
- **Redis down → fail open to the DB guard** (you approved this) rather than 503.
- **`seat_holds` has `seat_ids`, `amount` and `updated_at`** on top of decision 2's columns.
- **Hold TTL is whole seconds** (`SET … EX`, as specified); the config is validated as ≥ 1 s.
- **Metrics:** the outcome counter uses `rejected` for 400/404/409-show-started. The Redis fallback is its own
  counter, not an outcome, because a fallback request still ends as held or unavailable.
- **The planned `BookingRepositoryIT` became `SchemaIT`:** it tests the DB constraints (one active hold, consistent
  seat rows, unique booking per hold).
- **`Booking` has no state transitions yet;** P5 adds them.

### Follow-ups
- **P4:** publish a seat-change event after each commit (hold, release, expire, takeover) to Redis pub/sub → STOMP.
- **P5:** checkout converts ACTIVE → CONVERTED with the conditional update above. Then `release` of a converted hold
  already answers 409 `hold-converted`.
- **During a Redis outage every hold waits the 2 s timeout.** A circuit breaker (e.g. Resilience4j) could skip Redis
  for a while after a few failures.
- **P6:** a stricter rate limit on `POST …/holds` at the gateway.
- **The seat map shows an expired hold as HELD until the next sweep (≤ 10 s).** It could be computed as AVAILABLE
  on read instead.
- **Catalog's show delete/reschedule still doesn't check holds or bookings** (P2 open item).

## P4 – Live seat updates

### Why, for interviews

**The flow, in one picture**
```
REST hold / release / sweeper expiry
  └─ DB transaction: change seats, publishEvent(SeatStatusChanged)        (nothing is sent yet)
       └─ COMMIT
            └─ SeatEventPublisher  @TransactionalEventListener(AFTER_COMMIT)
                 └─ PUBLISH seat-events <json>              (Redis pub/sub)
                      ├─ replica 1: SeatEventBroadcaster → simple broker → its WebSocket clients
                      └─ replica 2: SeatEventBroadcaster → simple broker → its WebSocket clients
```
Every replica, including the one that made the change, gets the update from Redis. That is the only way updates
reach clients: one path, so there are no duplicates and no "did I already send this locally?" bookkeeping.

**Why STOMP over a native WebSocket**
- Updates only go server → client. Server-Sent Events would have worked too.
- STOMP gives us topics: one socket can watch several shows, each a `SUBSCRIBE` to
  `/topic/shows/{id}/seats`. It also gives heart-beats, ERROR frames, and a solid browser client
  (`@stomp/stompjs`). Spring supports it natively (`@EnableWebSocketMessageBroker`).
- **No SockJS:** every browser we target speaks WebSocket. SockJS only adds HTTP long-polling fallbacks that we would
  have to secure, test and route through the gateway.
- **Simple in-memory broker** per replica rather than a full broker relay (RabbitMQ/ActiveMQ with the STOMP plugin).
  Redis is already here, so there is no new service to run.

**Authentication: the token goes in the STOMP CONNECT frame**
- Browsers cannot set an `Authorization` header on the WebSocket upgrade request. So the HTTP handshake `/ws` is
  `permitAll`, and `StompAuthChannelInterceptor` checks `Authorization: Bearer …` in the CONNECT frame, using the
  **same `JwtService` from common** as the REST filter (decision 6).
- A bad or missing token → our exception → `StompErrorHandler` sends `ERROR message:Unauthorized`, and Spring closes
  the socket. Token details are only logged at DEBUG, never sent to the client.
- On success, `accessor.setUser(...)` makes the user the session principal; Spring remembers it for every later
  frame of that session.
- **Why not `?token=` in the URL?** URLs end up in access logs, proxy logs and browser history. A CONNECT header
  doesn't.
- **Token expiry:** a WebSocket can outlive the 15-minute access token. We store `exp` in the session. A new
  SUBSCRIBE after `exp` is refused, so the client reconnects with a fresh token. Already-subscribed streams continue;
  they carry no personal data, so that is acceptable.

**Why there is no CSRF / cross-site WebSocket hijacking problem**
- CSWSH works when a malicious page opens a socket and the browser *automatically* attaches the victim's cookies to
  the handshake.
- We use no cookies: the credential is a bearer token that the frontend's JavaScript explicitly puts into the CONNECT
  frame. A foreign page doesn't have it.
- On top of that, the **Origin allow-list** (`WS_ALLOWED_ORIGINS`) refuses the handshake with 403 for any other
  site. That is tested.
- So Spring Security's CSRF-token-on-CONNECT (`@EnableWebSocketSecurity`) isn't needed.

**Authorisation: what a connected client may do**
- **SUBSCRIBE** only to `^/topic/shows/<lower-case uuid>/seats$`, and nothing else: not `/topic/**` and not
  `/user/...`.
- **SEND is always refused.** We have no client→server messages, and the simple broker would otherwise relay a
  client's SEND to `/topic/shows/x/seats` to every subscriber. Anyone could then broadcast fake "BOOKED" updates. A
  test proves a spoofed SEND never reaches another subscriber.
- UNSUBSCRIBE and DISCONNECT are allowed; every other command (BEGIN, ACK, …) is refused.
- Any signed-in user may watch any show: updates contain **no PII**, only seat ids and a holdId. The holdId lets the
  browser recognise its own hold; it grants nothing, because reading or releasing a hold needs the owner's JWT.

**Why AFTER_COMMIT**
- The domain event is published *inside* the transaction, and the listener runs only after the **commit**.
- If we broadcast before committing, a hold that then rolls back (the DB refuses a seat, a constraint fails) would
  already show as HELD in every browser. A test covers this: a lost Redis lock lets Bob's hold reach the DB, the DB
  refuses with 409, and no message arrives.
- The other edge: the process dies right after the commit, before PUBLISH. One live update is lost. That is
  acceptable for a UI hint, because clients load the real seat map when they open or reconnect.
- P5's Kafka events (emails, money) use a transactional outbox because losing those is *not* acceptable. Same
  problem, different answer depending on what a lost message costs.
- `@TransactionalEventListener` ignores events published outside a transaction (default `fallbackExecution =
  false`). We always publish inside one, so nothing is silently dropped.

**A failed Redis publish never fails the request**
- When the listener runs, the hold is already committed, so the user must get their 201.
- Spring *propagates* exceptions from after-commit callbacks to the caller. So the publisher catches everything,
  logs a WARN and increments `seatlock_seat_events_publish_failures_total`.
- Smoke test with `docker pause` on Redis: the hold succeeded (201) and the failure counter went to 1. It took 4.0 s:
  2 s Redis lock timeout + 2 s publish timeout. A circuit breaker (P7) would skip Redis quickly during an outage.

**Ordering**
- **Publish synchronously on the committing thread:** one request's events go out in commit order. An async executor
  would be faster for the caller but could reorder HELD and RELEASED.
- **Redis** delivers messages from one connection in order.
- **The listener container uses a `SyncTaskExecutor`.** Its default executor starts a thread per message, which can
  reorder two quick updates. The broadcaster does no I/O (it only queues for the STOMP clients), so it doesn't hold
  up the Redis client thread.
- **`setPreservePublishOrder(true)`:** the outbound thread pool keeps per-session order.
- There is **no global order across replicas**, and none is needed: each update carries `occurredAt` and `eventId`, so
  the client can drop duplicates and stale updates.

**Only the seats that really changed**
- `releaseSeats` is now `UPDATE … WHERE hold_id = ? AND status = 'HELD' RETURNING seat_id`: one atomic statement
  that also tells us *which* seats it freed.
- Takeover case: Alice's hold expired but wasn't swept, Bob took A1, then the sweep expires Alice's hold. The
  EXPIRED update must name only **A2**; announcing A1 as free would be wrong, since it's Bob's.
- A separate SELECT before the update could race with a concurrent takeover. RETURNING can't.
- It's a native `@Query` returning `List<String>` **without `@Modifying`** (that would expect a row count), and
  `@Transactional(MANDATORY)`: it only ever joins the hold's status-change transaction.

**Why Redis pub/sub for the fan-out (and not …)**
- **Sticky sessions:** they don't help. A hold made through replica 1 still has to reach browsers on replica 2.
- **STOMP broker relay (RabbitMQ):** that would be the next step at large scale, because the broker then also holds
  the subscriptions and sessions. Today it would be one more stateful service to run.
- **Kafka / Redis Streams:** durable and replayable, but live updates don't need replay. A client that missed
  something reloads the seat map. Pub/sub's "deliver to whoever listens right now, store nothing" fits exactly.
- **Trade-off:** while Redis is down there are no live updates at all, even on the replica that made the change.
  Bookings still work. When the socket reconnects, the client re-fetches the seat map.

**Protecting the server from clients**
- **Transport limits** (`configureWebSocketTransport`):
  - Inbound frames are capped at 8 KB: clients only send CONNECT and SUBSCRIBE.
  - A send to one client may take at most 10 s, and at most 512 KB may be buffered for it.
  - A slow consumer (bad network, a paused tab) is therefore **disconnected** instead of making the server buffer
    updates for it without bound.
- **Heart-beats** every 10 s both ways: dead connections (a laptop lid closed) are noticed, and idle sockets are not
  cut by proxies.
- The heart-beats run on Spring's `messageBrokerTaskScheduler`. Its presence would have made Boot skip its default
  scheduler, and the hold **sweeper would silently have run on the broker's threads**. `SchedulingConfig` now gives
  `@Scheduled` its own `taskScheduler`, and `SchedulingIT` asserts it.

**Payload** `{eventId, showId, seatIds, status, holdId, heldUntil, occurredAt}`
- `status` is what happened: HELD, RELEASED, EXPIRED or BOOKED. RELEASED and EXPIRED both mean AVAILABLE. Keeping
  them apart lets the UI say "your hold expired".
- `heldUntil` is set only for HELD (a countdown in the UI). `seatIds` are in layout order.
- The internal event (`SeatStatusChanged`) and the wire DTO (`SeatUpdateMessage`) are separate. The event can gain
  internal fields (e.g. a correlation id) without leaking them.
- The broadcaster **re-serialises** what it reads from Redis, so whatever else someone publishes on the channel,
  only the DTO's fields reach browsers. Malformed messages are dropped and counted.

**Metrics**
- `seatlock_websocket_sessions_active`:
  - Authenticated sessions, **per replica**, so `sum()` them.
  - Counted as a set of session ids, because Spring can publish a disconnect twice for one session.
- `seatlock_seat_events_published_total{status}`
- `seatlock_seat_events_publish_failures_total`: alert on this.
- `seatlock_seat_events_broadcast_total`: about published × replicas.
- `seatlock_seat_events_malformed_total`

**Failure modes**

| What happens | Result |
|---|---|
| Redis down | Holds still succeed (DB guard). No live updates anywhere; publish failures are counted. Each hold pays the timeouts (≈ 4 s) until P7's circuit breaker. Clients reload the seat map on reconnect. |
| Crash after commit, before PUBLISH | One update lost; the seat map is right. |
| Hold rolled back | Nothing published (AFTER_COMMIT). |
| Client's token expires while connected | Existing subscriptions continue (no PII). New SUBSCRIBE frames are refused, so the client reconnects. |
| Slow or stuck client | Disconnected by the send-time and buffer limits. |
| Someone publishes garbage on `seat-events` | Dropped and counted; only known fields are ever forwarded. |
| Client tries to SEND a fake update | ERROR frame, connection closed, nobody receives it. |

**Tests**
- `StompAuthChannelInterceptorTest` (22): every CONNECT, SUBSCRIBE and SEND rule, with hand-built frames.
- `SeatEventPublisherTest`:
  - The exact JSON fields, with no user id.
  - A Redis failure is swallowed and counted.
  - BOOKED, the P5 hook.
- `SeatEventBroadcasterTest`: routing to the topic; extra fields are not forwarded; malformed messages dropped.
- `WebSocketAuthIT` (real sockets):
  - No, garbage, expired or forged token → ERROR.
  - Heart-beat `10000,10000` in CONNECTED.
  - Foreign Origin → 403.
  - A forbidden SUBSCRIBE closes the session.
  - A spoofed SEND reaches no one.
  - The session gauge goes up and back down.
- `SeatUpdatesIT`:
  - HELD with exactly the public fields, then RELEASED.
  - A second (idempotent) release is silent.
  - Other shows hear nothing.
  - A rolled-back hold is never announced.
  - A message published straight on the Redis channel (another replica) is delivered.
- `SeatUpdatesExpiryIT` (2 s TTL, shares `HoldExpiryIT`'s context): EXPIRED after the sweep; after a takeover, EXPIRED
  names only the freed seat.
- `ShowSeatRepositoryIT`: `RETURNING` reports exactly the freed seats; it needs the caller's transaction.
- `TwoReplicasIT`:
  - A second booking-service starts in the same JVM via `SpringApplicationBuilder`, on the same Postgres, Redis and
    WireMock.
  - A hold on replica 1 reaches subscribers on both replicas **exactly once**.
  - A release on replica 2 reaches a subscriber on replica 1.
- Waiting for a subscription: Spring's simple broker sends no RECEIPT for SUBSCRIBE. So the tests poll the broker's
  `SubscriptionRegistry` until the subscription is registered, instead of sleeping.

**Smoke test (real JARs, two booking replicas on 8083 and 18083)**
- A Python STOMP client on replica B:
  - No token → `ERROR message:Unauthorized`.
  - Evil origin → 403.
  - Valid token → CONNECTED with `heart-beat:10000,10000`.
- A hold through replica A arrived on B as HELD. Release → RELEASED. A client SEND → ERROR.
- Both replicas counted 2 broadcasts.
- Redis paused → the hold was still 201.

**Likely questions, short answers**
- *"How does a user on pod B see a hold made on pod A?"*
  - Pod A publishes to Redis after its commit.
  - Every pod subscribes and pushes to its own sockets.
  - No sticky sessions needed.
- *"Why not publish inside the transaction?"* Clients would see changes that later roll back.
- *"What if a message is lost?"*
  - Updates are hints, and the seat map is the truth.
  - Clients refetch on (re)connect and de-duplicate by `eventId`.
- *"How do you authenticate a WebSocket?"*
  - JWT in the STOMP CONNECT frame, checked by a `ChannelInterceptor` with the same `JwtService` as REST.
  - Origin allow-list on the handshake.
  - No cookies, so no CSWSH.
- *"What stops a client from spoofing updates?"* The interceptor refuses every SEND and only allows SUBSCRIBE to the
  seat topics.
- *"How would you scale to 100k sockets?"*
  - More replicas: the Redis fan-out already supports that.
  - Then a broker relay (RabbitMQ) so sessions and subscriptions leave the JVM.
  - Then sharded pub/sub (`SSUBSCRIBE`) or a channel per show, so each replica receives only the shows its clients
    watch.

### Deviations from plan
- **Payload:** your fields (`eventId, showId, seatIds, status, holdId, occurredAt`) plus the playbook's `heldUntil`.
  The field is named `status` (the event type) rather than `newStatus`.
- **Replica tests:** both your direct publish on the Redis channel (`SeatUpdatesIT`) **and** the playbook's
  two-application-context test (`TwoReplicasIT`).
- **`releaseSeats` returns the freed seat ids** (`RETURNING`) instead of a count. The native query worked, so the
  `SELECT … FOR UPDATE` fallback wasn't needed.
- **Extras:**
  - `SchedulingConfig` now gives the sweeper its own scheduler.
  - A clean STOMP ERROR handler.
  - A token-expiry check on SUBSCRIBE.
  - The `malformed` and `broadcast` counters.

### Follow-ups
- **P5:** the checkout's convert transaction calls `events.publishEvent(SeatStatusChanged.booked(showId, seatIds,
  holdId, now))`. That is the whole hook. Payment-failure compensation goes through `HoldCloser.release`, which
  already announces RELEASED.
- **P6:**
  - The gateway routes `/ws` (a WebSocket upgrade) to booking.
  - Its JWT filter lets the handshake through (booking checks CONNECT).
  - Its CORS and `WS_ALLOWED_ORIGINS` must agree.
  - It could rate-limit CONNECTs.
- **P7:**
  - A Redis circuit breaker for both locks and publishing.
  - The correlation id in seat-event logs.
- **Frontend:**
  - Subscribe first, then `GET /seats`, then apply updates newer than the snapshot.
  - Drop duplicate `eventId`s.
  - On reconnect, re-fetch.
- **Expired holds show as HELD until the sweep;** the EXPIRED update arrives up to 10 s late. Lazily computing
  AVAILABLE on read (P3 follow-up) would fix the seat map but not the push.

## P5 – Checkout saga & events

### Why, for interviews

**The flow, in one picture**
```
POST /api/v1/bookings  {holdId, simulate}   Idempotency-Key: <uuid>
  1. key seen before? ─────────────────────────────► return the stored response (no work, no charge)
  2. begin       ┌ TX: hold ACTIVE + owner + not expired; booking PENDING_PAYMENT; key IN_PROGRESS ┐ commit
  3. charge      PaymentGateway.charge(bookingId)        ← NO transaction open (slow, remote)
  4a. confirm    ┌ TX: hold CONVERTED (@Version); seats HELD→BOOKED (WHERE hold_id AND HELD);       ┐
                 │     booking CONFIRMED + ticket code; outbox "booking.confirmed"; key → 201 body  │ commit
                 └ after commit: Redis compare-and-delete, BOOKED seat update, metric               ┘
  4b. compensate ┌ TX: booking FAILED (+ refund PENDING if money may be taken); hold RELEASED,      ┐
                 │     seats freed; outbox "booking.failed"; key → 402/409/502 body                 │ commit
                 └ after commit: refund (idempotent), Redis cleanup, RELEASED seat update           ┘
OutboxRelay (every 500 ms, every replica): SELECT … FOR UPDATE SKIP LOCKED → Kafka (acks=all) → sent_at
notification-service: @KafkaListener → validate → Redis SET NX (dedup) → Thymeleaf → SMTP (Mailpit)
                       errors: retry with backoff ×3 → <topic>.DLT ; poison / invalid → DLT at once
```

**Saga vs two-phase commit (2PC)**
- **The problem:** checkout touches our database *and* a payment provider. No single transaction spans both.
- **2PC (XA)** would need the provider to be an XA participant, which no payment API is. It holds locks across the
  network while a coordinator waits, and a coordinator crash leaves participants "in doubt" with locks held. It
  couples availability: everyone must be up at once.
- **Saga:** a sequence of local transactions, each committed on its own, plus a **compensating action** for each
  step that can be undone. Consistency is eventual: for a few hundred ms a booking is PENDING_PAYMENT, and that
  state is visible and modelled.
- **Orchestrated, not choreographed:** one class (`CheckoutService`) owns the order of steps and what to do on each
  failure, so the whole flow reads top to bottom in one file. Choreography (services reacting to each other's
  events) suits long flows across teams, but it is harder to follow and test. With one service and one external
  call, orchestration is the clear choice.
- **Compensations here:**
  - Payment declined → release the seats.
  - Payment approved but the hold was lost → release (already done by the winner) **and refund**.
  - Unknown payment outcome → release and refund. The refund is a no-op if nothing was charged.
- **The payment call is outside every DB transaction:** a slow provider must not hold a connection and row locks.
  This is exactly why the saga has a PENDING_PAYMENT state.

**Idempotency, three layers**
1. **`Idempotency-Key` per user** (`idempotency_keys`):
   - The key is recorded in the same transaction that creates the booking. The final status and body are stored in
     the same transaction that finishes it.
   - A replay returns that response **byte for byte** (`Idempotent-Replayed: true`), even if the booking changed
     later.
   - The same key with a different body → 422. The same key still running → 409 `checkout-in-progress`.
   - Keys are kept 24 h.
2. **`bookings.hold_id` UNIQUE:** one booking per hold, even with two different keys.
3. **The provider is idempotent per booking id:** a retried charge returns the first answer, and a retried refund
   does nothing.

**Races, and why exactly one side wins**
- **Checkout vs the sweeper or a release on the same hold:** all of them load the hold and change it through the
  entity. Hibernate's `UPDATE seat_holds … WHERE version = ?` matches for one of them only; the loser gets
  `OptimisticLockingFailureException`.
  - If confirm loses, the saga compensates with a refund (409 `hold-lost`).
  - If the sweeper loses, it skips the hold.
  - Tested by `CheckoutRaceIT`, both deterministically and with 10 latch-started confirm/expire pairs, which give
    5 confirmed and 5 expired, never both.
- **Confirm vs recovery on the same booking:** every booking transition (confirm, fail, cancel, mark refunded) goes
  through `Booking` + `saveAndFlush`. There are no bulk `UPDATE bookings SET status`. The loser re-reads and accepts
  the winner's outcome.
- **The subtle one (found while writing `CheckoutRecoveryIT`):**
  1. Recovery abandons a checkout whose charge is still in flight.
  2. Its refund reaches the provider before the charge exists (a no-op), and the booking is marked REFUNDED.
  3. Then the charge completes.
  4. Fix: the saga thread holds the approved charge and cannot confirm, so it re-asserts the obligation
     (`Booking.oweRefund()` → PENDING) and refunds again. That is idempotent, so a double refund is impossible and
     a missed one is too.
- **A seat taken over after the hold expired:** `bookSeats` updates fewer rows than seats → the confirm
  transaction rolls back → compensate + refund.

**Transactional outbox**
- **The dual-write problem:** "update the DB, then send to Kafka" loses the event if the process dies in between.
  "Send, then update" announces things that may roll back.
- **Outbox:** the event is a row in `outbox_events`, written in the **same local transaction** as the state change.
  Either both commit or neither does.
- **Relay:** a scheduled job publishes the unsent rows and marks them sent.
  - It uses `SELECT … FOR UPDATE SKIP LOCKED`, so relays on several replicas take disjoint batches with no leader
    election and no ShedLock.
  - It waits for the broker's ack (`acks=all`, idempotent producer) before marking a row sent.
  - The first failure stops the batch, so later rows keep their order; `attempts` and `last_error` are recorded.
- **Delivery is at-least-once.** If the relay dies after the ack but before the commit, the event is sent again.
  That is why consumers deduplicate by `eventId`.
- **Polling vs CDC (Debezium):**
  - Polling is simple: no extra infrastructure, and it works on any SQL database. It costs a few hundred ms of
    latency and a cheap indexed query (`ix_outbox_unsent` is a partial index, so it stays tiny).
  - CDC tails the WAL instead, with lower latency and no polling, but it needs Kafka Connect.
  - The upgrade path is clean because the table stays the same.
- **Key = bookingId:** all events of one booking go to the same partition number, and the topics are
  per type. Notification is order-insensitive anyway (see the failure table).

**At-least-once + idempotent consumer (notification-service)**
- notification-service has no database, so handled events live in Redis:
  - `SET notification:event:{eventId} PROCESSING NX EX 60` claims the event.
  - Then the email is sent.
  - Then `SET … SENT EX 7d`.
  - If the send fails, the claim is deleted again with a compare-and-delete (only if still PROCESSING), so the retry
    can claim it.
- **Delivery is at-least-once by design, so a rare duplicate email is accepted.** If the consumer crashes after
  SMTP accepted the email but before `SENT` is written, the redelivery sends it again. The opposite order (mark,
  then send) would *lose* the email in that crash, and losing a ticket confirmation is worse than sending it twice.
- **A crashed claim must not dead-letter a valid email:**
  - The redelivered event finds PROCESSING → `EventInProgressException`.
  - The error handler gives that exception its own backoff (`setBackOffFunction`: 20 s × 4 = 80 s, longer than the
    60 s claim TTL), so the claim expires and the email goes out.
  - Every other failure uses exponential backoff with 3 attempts.

**Dead-letter topics**
- **`ErrorHandlingDeserializer`** wraps the JSON deserializer. A record that isn't a valid `BookingEvent` doesn't
  blow up inside the Kafka client (which would retry it forever and block the partition). It reaches the error
  handler as a `DeserializationException`, which is not retryable, and goes **straight to `<topic>.DLT`** with the
  original bytes.
- **Invalid but parseable events** (missing ticket code, wrong topic for the type) throw `InvalidEventException`,
  registered as not retryable → DLT at once.
- **Everything else** (SMTP down, Redis down) is retried with exponential backoff, 3 attempts in total, then
  `DeadLetterPublishingRecoverer` sends it to `<topic>.DLT`, **same partition**. DLTs are declared with the same
  partition count for this reason.
- **Headers** carry the exception class, its cause, the message, and the original topic, partition and offset.
- **Replay** once the cause is fixed, e.g. move DLT records back to the main topic. Deduplication makes replays
  safe.
- **Retries are blocking** (the partition waits). That keeps ordering and is fine at this volume. Non-blocking retry
  topics (`@RetryableTopic`) are the next step if one slow record must not delay the others.

**Failure modes**

| What fails | What happens | Who fixes it |
|---|---|---|
| Payment declined | 402; booking FAILED; seats released immediately; `booking.failed` email | Saga (compensate) |
| Payment provider times out | 502; FAILED; refund owed and attempted (a no-op if nothing was taken) | Saga + refund retry |
| Hold expires or is released during payment | `@Version` picks one winner. If checkout lost: 409 `hold-lost`, refund | Saga |
| booking-service crashes during payment | Booking stuck in PENDING_PAYMENT; after 2 min: FAILED ABANDONED, seats freed, refund | `CheckoutRecovery` (any replica) |
| Crash after confirm commit, before the response | Client retries with the same key → stored 201 | Idempotency key |
| Client double-clicks "Pay" | Same key: the second gets 409 `checkout-in-progress`, then the replay. A new key for the same hold: 409 | Key PK + unique `hold_id` |
| Refund call fails | `refund_status` stays PENDING (recorded atomically); retried every 30 s; `seatlock_refunds_pending` gauge | `CheckoutRecovery` |
| Kafka down | Checkout unaffected; events pile up in the outbox (`seatlock_outbox_pending`); published when Kafka returns | `OutboxRelay` |
| Relay crashes after the Kafka ack, before marking sent | Event published twice | Consumer dedup by `eventId` |
| Two relays (replicas) at once | SKIP LOCKED gives each row to one relay; no duplicates in normal operation | DB row locks |
| Relay slow while waiting for acks | Locks only its batch of outbox rows; bookings, holds and seats are never locked by it | Design |
| Ordering across topics | Confirmed and cancelled are separate topics, and concurrent relays don't guarantee strict per-booking order between them. In practice they are minutes apart; each email stands on its own, so notification is order-insensitive | Design |
| SMTP down | 3 attempts with backoff → DLT (`seatlock_notifications_dead_lettered_total`); claim released, so a replay works | Error handler, ops replay |
| Poison or invalid message | DLT at once, no retries; the partition keeps flowing | `ErrorHandlingDeserializer`, not-retryable exceptions |
| Duplicate delivery | Redis says SENT → skipped (`seatlock_notifications_duplicates_total`) | `EventDeduplicator` |
| notification crashes mid-send | Claim expires (60 s); the redelivery waits it out (20 s × 4), then sends. A duplicate is possible if SMTP had already accepted it | At-least-once by design |
| Redis down (notification) | Claims fail → retried → DLT; replay later | Error handler |
| Personal data in logs | Never: `BookingEvent.toString()` redacts email and name; logs use booking/event ids; SMTP errors are wrapped without their message. `NotificationIT` asserts the address is not in the captured output | Code + test |

**Tests**
- **`CheckoutApiIT`:**
  - Success, with seats BOOKED, hold CONVERTED, Redis keys gone, a BOOKED STOMP update, the outbox payload, and
    payment called once with no transaction open.
  - Decline and payment-error compensation.
  - Byte-identical replays, even after the booking changed.
  - 422 for a reused key; keys scoped per user; missing or malformed key → 400.
  - A concurrent request while paying → 409, then the replay.
  - Owner/admin reads; paging; the correlation id stored in the outbox.
- **`CheckoutRaceIT`** (2 s holds):
  - The sweeper wins during payment → refund.
  - A release during payment.
  - An expired hold is refused.
  - 10 confirm/expire pairs fired together.
- **`CheckoutRecoveryIT`:**
  - Recovery wins during payment, and the charge is still refunded.
  - Recovery leaves confirmed bookings alone.
  - Only stale checkouts are picked.
  - A failed refund stays PENDING until the retry.
- **`CancelBookingIT`:** owner cancel (seats, refund, RELEASED, event); idempotent; concurrent; not the owner; failed
  booking; cutoff.
- **`AnalyticsIT`:** admin only; confirmed-only revenue; days with zeros; occupancy %; bad periods.
- **`OutboxRelayIT`** (real Kafka): key, headers and payload on the topic; three relays in parallel publish 30 events
  exactly once; 3 partitions.
- **`NotificationIT`** (Kafka + Redis + Mailpit):
  - All listeners in the `notification-service` group.
  - Ticket email contents.
  - A duplicate → one email.
  - Cancelled and failed templates.
  - Poison → DLT with the original bytes.
  - Invalid → DLT, no retries.
  - A transient SMTP failure → retried, one email.
  - A dead SMTP server → 3 attempts → DLT.
  - A crashed consumer's claim → the email is still sent.
  - The address never appears in the logs.
- **Unit tests:**
  - `CheckoutServiceTest`: orchestration rules.
  - `OutboxRelayTest`: a failure stops the batch.
  - `MockPaymentGatewayTest`, `BookingTest` (transitions), `TicketCodesTest`.
  - `BookingEventValidatorTest`, `EventDeduplicatorTest`, `BackOffSelectionTest`.

**Likely questions, short answers**
- *"Why a saga and not one transaction?"*
  - The payment provider can't join our DB transaction.
  - Holding locks across a remote call kills throughput.
  - So: local transactions plus compensation, with PENDING_PAYMENT as the visible in-between state.
- *"Orchestration or choreography?"* Orchestration: one place owns the flow and the failure handling, which makes it
  easy to read and test. Choreography is for loosely coupled flows across many services.
- *"What if the service crashes after charging the card?"* The booking stays PENDING_PAYMENT. The recovery job
  fails it after 2 minutes and refunds it. Refunds are recorded atomically and retried until confirmed.
- *"How do you stop double charges?"*
  - The Idempotency-Key replays the stored response.
  - The unique `hold_id` allows one booking per hold.
  - The provider is idempotent per booking id.
- *"Why an outbox? Why not send to Kafka after commit?"* A crash between commit and send loses the event forever.
  With the outbox, the event is part of the same commit.
- *"Exactly-once?"*
  - Not end to end: there is no transaction spanning Postgres, Kafka and SMTP.
  - At-least-once delivery plus idempotent consumers gives effectively-once processing.
  - The one accepted exception is a rare duplicate email after a crash.
- *"How does SKIP LOCKED help?"* Several relays query the same table. Each locks its rows and skips rows others have
  locked, so they share the work without a leader or a distributed lock.
- *"What goes to the DLT, and when?"*
  - Undeserialisable or invalid events go at once (retrying can't help).
  - Transient failures go after 3 attempts with exponential backoff.
  - Both are counted, alerted on, and can be replayed.
- *"How do you keep event order?"* Key = bookingId (same partition) and the relay sends in order, stopping at the
  first failure. Across topics there is no global order, and consumers don't need one.
- *"How do you keep PII out of logs?"*
  - Events redact `toString()`.
  - Logs carry only ids.
  - SMTP errors are wrapped without their message.
  - A test asserts it.

### Deviations from plan
- **Failure reason `HOLD_LOST`** (409 `hold-lost`) rather than `HOLD_EXPIRED`: the hold can also end by the user's
  release during payment. `hold-expired` remains the 409 for checking out a hold whose time is already up.
- **Payment error → 502 `payment-error`**, declined → 402 `payment-declined`, stalled → 409 `checkout-abandoned`.
  All failure responses carry `bookingId` and `failureReason`.
- **`Booking.oweRefund()` + `RefundService.refundApprovedCharge`:** not in the plan. Added after
  `CheckoutRecoveryIT` exposed the "recovery refunded before the charge existed" race.
- **The simulation-disabled case is a unit test** (`MockPaymentGatewayTest`), not a separate Spring context, to
  avoid starting a fourth set of containers.
- **`ANALYTICS_ZONE` defaults to `Asia/Kolkata`** (not UTC): prices are INR and catalog already uses that zone, so
  "per day" means the theatres' day.
- **No `spring-boot-starter-validation` in booking events:** `BookingEventValidator` is hand-written, because the
  record lives in framework-free `common`. Notification uses validation only for its `@ConfigurationProperties`.
- **Mailpit, not GreenMail,** for the notification ITs: the same image as compose, asserted through its HTTP API.

### Gotcha: `@KafkaListener(id = …)` silently sets the consumer group
- **The symptom:** the smoke test's dead letter carried `kafka_dlt-original-consumer-group: booking-confirmed`, not
  `notification-service`.
- **The cause:** a listener's `id` doubles as its group id unless `idIsGroup = false`. So the three listeners formed
  three groups and the configured `spring.kafka.consumer.group-id` was ignored. Everything still worked, which is
  why the ITs didn't notice.
- **The fix:** `idIsGroup = false`. An IT now asserts every container's group, and the DLT header.
- **Lesson:** smoke-test against the real infrastructure and *read the metadata*, not just the happy path.

### Follow-ups
- **P6 (gateway):**
  - Route `/api/v1/bookings/**` and `/api/v1/analytics/**` to booking.
  - Pass `Idempotency-Key` through, and allow it (plus `X-Correlation-Id`) in CORS; expose `Idempotent-Replayed` and
    `Location`.
  - Stricter rate limit on `POST /api/v1/bookings`.
- **P7:**
  - Correlation id in every service's log pattern, and in the gateway.
  - A Redis circuit breaker (holds, notification dedup).
  - Logging redaction as a general policy (structured logs).
- **Operations:** alert on `seatlock_outbox_pending` growing, `seatlock_refunds_pending` > 0 for minutes, and any
  `seatlock_notifications_dead_lettered_total` increase. Add a small DLT-replay runbook or CLI.
- **Scale:** CDC (Debezium) instead of polling; non-blocking retry topics; analytics from a pre-aggregated table or
  a separate store fed by the same events.

## P6 – API gateway

### Why, for interviews

**The request path, in one picture**
```
client ──► :8080 gateway (Spring Cloud Gateway, WebFlux/Netty)
  WebFilters (every request, also unmatched ones)
    CorrelationIdWebFilter   keep a valid X-Correlation-Id or make one; Reactor Context → MDC; access log
    PathGuardFilter          /internal/** → 404; "..", %2e, %2f, %5c, ";", "//" → 400
    CORS (globalcors)        preflight answered here, never forwarded
  route lookup (lowest order wins): ws 0 · booking seats/holds 10 · booking 20 · auth 30 · catalog 100
  GlobalFilters (matched routes)
     0  GatewayMetricsFilter (SCG)        spring_cloud_gateway_requests_seconds{routeId, httpStatusCode}
     0  SecureHeaders (route filter)      nosniff, X-Frame-Options DENY, Referrer-Policy, CSP (no HSTS locally)
   100  RequestSizeFilter                 > 1 MB → 413 (Content-Length or counted chunked bytes)
   200  JwtAuthenticationFilter           route says token needed? none/invalid → 401; strip X-User-*; add from token
   300  RateLimitFilter                   RedisRateLimiter bucket per policy+user/IP → 429 + Retry-After
 10000+ routing to http://auth|catalog|booking (connect 2 s, response 10 s) or ws:// for /ws
  errors anywhere → ProblemDetailErrorHandler → application/problem+json (503 down, 504 slow, never a stack trace)
```

**Why a gateway at all, and why the services still check the JWT**
- **One public door:** routing, TLS (later at the ingress), CORS, rate limits, request-size limits, security
  headers and correlation ids live in one place, instead of five copies in five services. The frontend has one base
  URL and the services can move, scale or split without the client noticing.
- **Fail fast at the edge:** a request without a valid token never reaches a backend, so backends are not loaded
  by junk and attackers learn less about them.
- **Defence in depth (decision 6):** each service validates the same token again with the same `common`
  `JwtService`. If someone bypasses the gateway (a misconfigured NetworkPolicy, a compromised pod calling another
  service, a port-forward), they still need a valid signed token. "Trust the network" is the assumption zero-trust
  designs drop.
- **Cost:** HMAC-SHA256 verification of a short token takes microseconds, so doing it twice is noise compared with
  the network hop. Downside of HS256: every verifier holds the signing key. RS256 plus a JWKS endpoint would let the
  gateway and services verify without being able to mint tokens; that is the upgrade path.
- **Why the gateway does not just pass `X-User-Id` and let services trust it:** that makes the gateway the only
  security boundary; a single routing mistake would let anyone claim to be anyone.

**Header stripping: why every `X-User-*` is removed**
- Clients can send any header. If the gateway only *added* `X-User-Id`, a client could send its own `X-User-Roles:
  ADMIN` next to it, and a service (or a future one, or a log pipeline) that reads the header would believe it.
- So the gateway removes every header starting with `X-User-` in any letter case, on every route, including public
  routes and the WebSocket handshake, and then sets `X-User-Id`/`X-User-Roles` only from a verified token.
- The services ignore these headers anyway (they read the JWT). The headers are informational, never trusted.

**Public vs protected is decided by the matched route**
- Each route carries an access rule in its metadata: `PUBLIC` (auth), `PUBLIC_READS` (catalog: GET/HEAD open,
  writes need a token), `HANDSHAKE` (/ws), default `AUTHENTICATED`. Missing or unknown metadata means
  `AUTHENTICATED`: fail closed.
- Why not a separate list of public path prefixes: `GET /api/v1/shows/{id}/seats` starts with catalog's public
  `/api/v1/shows/`, but it is booking's and needs a token. With rules on routes, the same ordering that sends it to
  booking also makes it protected, so the routing table and the security table cannot drift apart.
- On a public route an invalid or expired token is not an error at the gateway: the request goes on as anonymous,
  the header is forwarded, and the service decides. A stale token in the browser must not break browsing.

**Route ordering (decision 1)**
- Spring Cloud Gateway tries routes by `order` and takes the first match. Catalog's `/api/v1/shows/**` would also
  match `/api/v1/shows/{id}/seats`, so booking's two nested routes have order 10 and catalog 100. A parameterized
  IT checks 20 paths against the backend that actually received them, and another asserts the orders.
- Routes are Java DSL, not YAML: ids, orders and metadata keys are constants shared with the filters and tests,
  so a typo fails the build instead of silently opening a path.
- Note: SCG's `default-filters` property only applies to property-defined routes; with the Java DSL each route
  adds `SecureHeaders` explicitly (an IT caught this).

**`/internal/**` is never reachable**
- No route matches it, and `PathGuardFilter` returns 404 for it before route lookup, so even a future catch-all
  route could not expose catalog's internal API (decision 4: booking calls it directly inside the cluster).
- **Path confusion:** `/api/v1/shows/..%2f..%2finternal/v1/shows/x` matches catalog's public route at the gateway,
  but a backend that decodes and normalises paths might serve `/internal/v1/shows/x`. Gateways and backends
  disagreeing on what a path means is a classic bypass. Our API never needs dot segments, encoded slashes or
  backslashes, `;` (matrix parameters, which Spring's matching ignores) or `//`, so they are rejected with 400.
  The IT sends raw paths with the JDK HttpClient (no normalisation) and asserts that no backend saw anything.

**Rate limiting: token bucket in Redis, key = user or IP**
- **Algorithm:** `RedisRateLimiter`'s token bucket. Each request costs `requested-tokens`; `replenish-rate` tokens
  per second refill the bucket up to `burst-capacity`. Bursts are allowed (a page load fires several calls) while
  the sustained rate is capped. Read, refill and take happen in one Lua script, so the check is atomic and all
  gateway replicas share one bucket. An in-memory limiter would give each replica its own budget (3 replicas = 3×
  the limit).
- **Key choice:**
  - **Authenticated → user id:** many users share one IP (office NAT, mobile carrier CGNAT, a college network),
    and one user can switch IPs. The user is the actor we want to limit.
  - **Anonymous → client IP:** all we have. Login and register are anonymous by nature.
  - The key is prefixed with the policy (`auth:ip:…`, `booking-writes:user:…`), because RedisRateLimiter's Redis key
    is built from this string alone; without the prefix hammering login would drain the same user's browsing
    bucket.
- **Policies:** default 20/s, burst 40. Login/register 10 per minute per IP (1 token/s, cost 6, burst 60):
  slows password guessing to 14,400 tries a day per IP, while a real user who mistypes twice never notices.
  Holds and checkout 2/s per user, burst 5: holding seats is the scarce-resource operation a bot would abuse.
- **Client IP and `X-Forwarded-For`:** XFF is a list any client can pre-fill. Only entries appended by our own
  proxies are trustworthy, so `TRUSTED_PROXIES=0` (local) uses the TCP peer and ignores the header, and 1 (behind
  one ingress) takes the last entry. Trusting the whole header would let an attacker get a fresh bucket per request
  (an IT proves a spoofed XFF does not reset the bucket).
- **Why call RedisRateLimiter from our own filter:** SCG's `RequestRateLimiter` filter answers with an empty 429.
  Calling the same limiter keeps its Lua script but lets the refusal be a ProblemDetail with `Retry-After`
  (ceil(cost / refill), e.g. 6 s for login), plus the `X-RateLimit-*` headers so polite clients can slow down early.
- **Invalid tokens are refused before the rate limiter.** The JWT filter runs first so the limiter knows the user
  id. A flood of bad tokens on protected routes therefore gets 401s without touching Redis. That is acceptable,
  because HMAC verification is cheap and a rejected request costs the gateway very little. The production answer
  to volumetric attacks is a WAF or ingress-level limit in front of the gateway (per-IP connection and request
  limits), not the application limiter.
- **Fail open on Redis outage (deliberate trade-off):** if Redis is unreachable RedisRateLimiter *allows* the
  request and logs the error. Availability wins: a rate-limiter outage should not take the whole site down. The
  cost is real: while Redis is down, the login brute-force protection is off too. Mitigations: alert on Redis
  health and on gateway error logs; the ingress/WAF limit still applies; auth could add its own per-account lockout
  (counter in its DB) for defence in depth.
- **Granularity gotcha (found in tests):** the Lua script reads Redis `TIME` in whole seconds, so a test crossing a
  second boundary gets one extra token. Test buckets cost 2 tokens at 1 token/s, so one boundary never buys a
  request; the tests are deterministic.

**CORS, and the WebSocket origin check**
- The browser's same-origin policy blocks the React app on :5173 from reading responses from :8080 unless the
  gateway says so. The gateway answers preflights itself (never forwarded, no token needed) for the allowed origins,
  methods and headers (`Authorization`, `Content-Type`, `Idempotency-Key`, `X-Correlation-Id`), and exposes the
  response headers JavaScript must read (`Location`, `X-Correlation-Id`, `Idempotent-Replayed`, `Retry-After`).
- `allowCredentials=false`: the API uses a bearer header, not cookies, so CSRF does not apply and credentialed CORS
  is not needed.
- CORS is enforced by browsers only; it is not access control (curl ignores it). Authorization is the JWT.
- WebSocket handshakes are not covered by CORS (no preflight). Spring Cloud Gateway 5 has its own allow-list
  (`spring.cloud.gateway.server.webflux.websocket.allowed-origins`) against cross-site WebSocket hijacking, and
  booking checks `WS_ALLOWED_ORIGINS` again. All three use the same list (`CORS_ALLOWED_ORIGINS`), and the WebSocket
  IT found the SCG one: without it every cross-origin upgrade got a 403.

**WebSocket proxying**
- `/ws` is an ordinary route: SCG's `WebsocketRoutingFilter` sees `Upgrade: websocket`, switches the backend URI to
  `ws://` and pipes frames both ways. The same `BOOKING_SERVICE_URL` serves HTTP and WebSocket.
- **No token check at the gateway** for the handshake: browsers cannot add an `Authorization` header to a
  WebSocket handshake. Booking authenticates the STOMP `CONNECT` frame (P4) and checks the `Origin`, which the
  gateway forwards unchanged.
- **No sticky sessions:** booking fans seat updates out through Redis pub/sub, so any replica can hold any socket.
- Long-lived connections and timeouts: the 10 s response timeout applies to HTTP responses, not to an upgraded
  connection; STOMP heart-beats (10 s) keep idle sockets alive through proxies. The ingress needs a read timeout
  longer than the heart-beat interval (P14).

**Body size limit and security headers**
- **1 MB limit:** the API only takes small JSON bodies (posters go straight to S3/MinIO with a presigned URL, never
  through the gateway), so a big body is a mistake or an attempt to tie up memory and bandwidth. Same rule as SCG's
  `RequestSize` filter (`Content-Length` over the limit → refused before anything is read), but answered as a
  ProblemDetail, and chunked bodies (no `Content-Length`) are counted while streaming and cut off at the limit.
- **SecureHeaders:** `X-Content-Type-Options: nosniff` (no MIME sniffing of JSON into HTML), `X-Frame-Options:
  DENY` (no clickjacking via iframes), `Referrer-Policy: no-referrer`, a CSP, `X-XSS-Protection: 0` (the legacy
  XSS auditor is off; it caused leaks of its own). **HSTS is disabled locally:** sent over plain http to
  `localhost` it would make browsers insist on https for that host. It is turned on where TLS terminates.

**Correlation id in a reactive app**
- In a servlet app one thread serves one request, so a ThreadLocal MDC works. In WebFlux a request hops between
  Netty event-loop threads and each thread interleaves many requests, so an MDC value set at the start would leak
  into other requests' logs or vanish.
- The id lives in the **Reactor Context** (attached to the subscription). With
  `spring.reactor.context-propagation=auto` and a registered `ThreadLocalAccessor`, Reactor copies it into the MDC
  around each operator and clears it afterwards. Callbacks outside the chain (the access log at response commit, the
  error handler) set the MDC explicitly from the exchange attribute.
- Same validation rule as booking (`[A-Za-z0-9._-]{1,100}`): a client cannot inject newlines into logs or send
  huge values. The id is forwarded to the backend, returned to the client and ends up in Kafka headers, so one
  search finds a user action across the gateway, booking, Kafka and notification.

**Errors and timeouts**
- One `ErrorWebExceptionHandler` renders every failure as `application/problem+json` with a `urn:seatlock:problem:*`
  type and the correlation id, the same shape as the services, so the frontend has one error format.
- **Backend down** (connection refused, unknown host, connect timeout after 2 s) → 503 `service-unavailable` with
  `Retry-After: 5`. **Backend too slow** (no response within 10 s) → 504 `gateway-timeout`. Neither leaks host
  names, exception names or stack traces (asserted in an IT). Unknown errors → 500 with the stack trace in the log
  only.
- Without timeouts a hung backend would hold gateway connections until the client gives up; with them the gateway
  fails fast and frees resources. A circuit breaker (Resilience4j) is the next step, so a dead backend is not
  retried on every request.

**Metrics, and a bug the smoke test found**
- `spring.cloud.gateway.server.webflux.metrics.enabled=true` gives `spring_cloud_gateway_requests_seconds` with
  `routeId` and `httpStatusCode`: request rate, error rate and latency per backend from the edge, plus our
  `application="gateway"` tag.
- **The bug:** after hammering login, Prometheus had no 429 series. `GatewayMetricsFilter` runs at order 0; our
  filters ran at -300/-200/-100, so a refusal ended the chain before the metrics timer started. Every 401, 413 and
  429 (the numbers you alert on for brute force) was invisible. Fix: our filters run at 100/200/300 (after metrics,
  long before routing at 10000); an IT asserts the 401/413/429 series and fails with the old orders.
- Lesson: "the filter works" (ITs green) is not "the filter is observable". Check the metrics in the smoke test.

### Likely questions (short model answers)
1. **"Why validate the JWT twice?"** Defence in depth: the gateway rejects early and cheaply; the services must not
   trust the network, because anything that reaches them without the gateway would otherwise be trusted. HMAC
   verification costs microseconds.
2. **"How do you stop someone spoofing `X-User-Id`?"** The gateway strips every `X-User-*` header from the client on
   every route and only sets them from a verified token; the services do not trust them anyway.
3. **"Why rate-limit by user and not by IP?"** NAT and carrier-grade NAT put many users behind one IP, and users
   change IPs; the user id is the real actor. Anonymous endpoints like login only have the IP, so they are limited per
   IP, with a much stricter bucket. Behind a proxy only the proxy-appended `X-Forwarded-For` entry is trusted.
4. **"What happens if Redis dies?"** The limiter fails open: requests pass and errors are logged. The site stays up,
   but brute-force protection is off until Redis is back, so you alert on it and keep a WAF/ingress limit in front.
   Holds still work (booking falls back to its DB guard, P3).
5. **"How does the WebSocket go through the gateway, and how is it authenticated?"** SCG proxies the upgrade on a
   normal route. The handshake is not token-checked (browsers cannot set headers on it); booking authenticates the
   STOMP CONNECT frame and checks Origin. The gateway checks Origin too, and Redis pub/sub makes sticky sessions
   unnecessary.
6. **"Why does route order matter?"** First match wins, and `/api/v1/shows/**` (catalog) also matches
   `/api/v1/shows/{id}/seats` (booking). Booking's routes have a lower order, and access rules hang off the matched
   route, so ordering and security stay consistent.
7. **"How is `/internal` protected?"** Not routed, plus a guard before route lookup that 404s it and rejects
   ambiguous paths (`..`, encoded slashes) that a backend might normalise into it. In Kubernetes a NetworkPolicy
   would also allow only booking to reach catalog's internal port.
8. **"Spring Cloud Gateway WebFlux vs the MVC variant?"** WebFlux/Netty is non-blocking: a few threads hold
   thousands of slow or long-lived connections (WebSockets), which suits a proxy that mostly waits on I/O, and
   `RedisRateLimiter` exists only there (decision 7). The cost is reactive code (ThreadLocals such as the MDC need
   context propagation).

### Deviations from plan
- **`/api/v1/auth/logout` is public** like register/login/refresh: auth-service authorises it with the refresh token,
  and a client with an expired access token must still be able to log out.
- **`/api/v1/admin/**` is routed to catalog** although no endpoint lives there today (admin CRUD uses the same paths
  as the reads, with POST/PUT/DELETE).
- **413 comes from our `RequestSizeFilter`,** not SCG's `RequestSize` filter: same rule, but a ProblemDetail, and it
  also counts chunked bodies.
- **SecureHeaders is added per route in the Java DSL:** SCG's `default-filters` property does not apply to Java DSL
  routes. The gateway's own refusals (401/413/429 ProblemDetails) do not get these headers: SCG adds them only when the
  chain completes successfully.
- **`CORS_ALLOWED_ORIGINS`** is the gateway's variable; booking keeps `WS_ALLOWED_ORIGINS`. Helm (P14) sets both from
  one value. It also feeds SCG's WebSocket origin allow-list.
- **Filter orders 100/200/300** instead of negative orders (the metrics bug above).

### Gotchas
- **SCG 5 WebSocket origins:** WebSocket upgrades from any origin other than the gateway's own are refused with 403
  unless `spring.cloud.gateway.server.webflux.websocket.allowed-origins` lists the origin. Found by
  `WebSocketProxyIT`.
- **Python `websocket-client` sends its own `Origin`** if you pass `Origin:` in the raw header list: two Origin
  headers, and booking checked the first (the gateway's own URL) → 403. Browsers send exactly one. Use
  `run_forever(origin=...)`.
- **Don't rebuild the JARs while smoke-testing them:** `./mvnw clean verify` replaced `gateway/target/*.jar` under the
  running gateway. Spring Boot's loader reads classes lazily from the jar path, so the old process later hit EOFs
  and hung on shutdown. Copy the JARs elsewhere for long-running manual tests.

### Follow-ups
- **P7:** correlation id in every service's log pattern (booking has it in the MDC but does not print it yet);
  OpenAPI aggregated at the gateway; a Resilience4j circuit breaker per route.
- **P14 (Helm/K8s):**
  - `TRUSTED_PROXIES=1` behind the ingress.
  - `CORS_ALLOWED_ORIGINS` and `WS_ALLOWED_ORIGINS` from one Helm value.
  - HSTS on where TLS terminates.
  - Ingress `proxy-body-size` ≥ 1 MB, and a WebSocket read timeout above the 10 s heart-beat.
  - A NetworkPolicy so only booking reaches catalog.
- **P15:** alert on the rate of `spring_cloud_gateway_requests_seconds_count{httpStatusCode="429"}` (abuse) and
  `{httpStatusCode=~"503|504"}` (backend down/slow), and on Redis being down (fail-open).
- **P18 (k6):** `booking-writes` allows 2 requests/s per user. A load test must use many test users (or a load-test
  profile with higher `RATE_LIMIT_BOOKING_*` limits), or it measures 429s instead of throughput.
- **Later:** RS256 + JWKS so verifiers cannot mint tokens; per-account login lockout in auth as a second
  brute-force layer.

## P7 – Polish & operability

### Why, for interviews

**Structured JSON logs**
- **What:** `LOG_FORMAT=json` (containers) makes every service write one JSON object per line. The fields are
  `timestamp`, `level`, `service`, `correlationId`, `logger`, `message` and `exception`. Plain text with
  `[service,correlationId]` stays the local default.
- **Why JSON:** a log pipeline (Loki/Promtail, ELK, CloudWatch) can then index and filter fields instead of
  regex-parsing text, e.g. `{service="booking-service"} | json | correlationId="…"`. Multi-line stack traces become
  one `exception` field, so they are not split into many "log lines" by the shipper.
- **How:** Spring Boot's built-in structured logging, no extra library:
  - `logging.structured.format.console=logstash`;
  - `logging.structured.json.rename/exclude/add` trim it to the agreed fields (e.g. `logger_name → logger`, add
    `service`, drop thread and markers);
  - stack traces bounded (root cause first, 20 causes deep).
- **One definition for five services:** two YAML files in `common` (`seatlock-logging-plain.yml`, `-json.yml`). Each
  service imports `classpath:seatlock-logging-${LOG_FORMAT:plain}.yml`.
  - It is only a resource file, so `common` still has no Spring code.
  - A typo in `LOG_FORMAT` fails startup instead of silently logging a format the pipeline cannot parse.
- **No personal data in logs:**
  - Only the message, the MDC (only `correlationId`) and key-value pairs reach the output.
  - No code logs emails, names or tokens. The admin seeder now logs the user id, not the email.
  - Access logs print the path without the query string.
  - Tests check the captured output (`StructuredLoggingIT`, `NotificationIT`), and the manual run grepped all five
    logs for the smoke email, name and `eyJ` (JWT prefix): 0 hits.
- **Gotcha found by the manual run:** JDK 25 prints a "restricted method" WARNING to stderr when Netty loads its
  native library (JEP 472). That bypasses logging and broke "every line is JSON" in the gateway. Fixed with
  `Enable-Native-Access: ALL-UNNAMED` in the gateway jar's manifest: no JVM flag to remember in Dockerfiles or Helm.

**Correlation IDs end to end**
```
client ─X-Correlation-Id?─► gateway: keep if [A-Za-z0-9._-]{1,100}, else UUID; Reactor Context → MDC; access log
   └─► booking (servlet filter → MDC, access log) ─RestClient + header─► catalog (filter → MDC, access log)
         └─► outbox row (id stored) ─relay: Kafka record header─► notification (header → MDC)
```
- **Why:** one user action crosses four processes and a message broker. With the same id in every line,
  "what happened to checkout X" is one query instead of timestamp guessing across logs.
- **Servlet vs reactive:**
  - In servlet services one thread serves one request, so a `ThreadLocal` MDC set by a filter works.
  - In the reactive gateway a request hops between Netty threads, so the id lives in the Reactor Context.
  - Micrometer context-propagation copies it into the MDC around each operator; a ThreadLocal would leak between
    requests.
- **Across Kafka:**
  - The id is stored with the outbox event, sent as a record header, and put into the MDC by the consumer.
  - It survives the asynchronous hop, even when the event is relayed seconds later by another thread or replica.
- **One validation rule** (`CorrelationIds.sanitize` in `common`) for the HTTP header and the Kafka header. A client
  cannot inject fake log lines (newlines), break JSON (quotes), or send huge values. The Kafka header was not
  validated before P7.
- **Access-log line per request** (path only, `/actuator` skipped): without it, a request that succeeds silently
  leaves no trace in a service's log. Catalog's internal call was invisible before.
- **Proof:** one smoke checkout's id appeared in the gateway (access log), booking (saga steps), catalog (the
  internal call) and notification (email sent) logs.

**Liveness vs readiness**
- **Liveness = "is this JVM broken beyond repair?"** If it fails, Kubernetes kills and restarts the container. It
  contains only `livenessState`, never the DB, Redis or Kafka. If PostgreSQL is down, restarting every pod does not
  fix PostgreSQL; it only adds restart storms and cold starts on top of the outage.
- **Readiness = "should this pod get traffic right now?"** If it fails, the pod is only removed from the Service's
  endpoints until it recovers. It contains the dependencies the service **cannot work without**:

  | Service | Readiness |
  |---|---|
  | auth | `db` |
  | catalog | `db` |
  | booking | `db` |
  | notification | `kafka` + `redis` |
  | gateway | its own state only |

- **Why not every dependency:** catalog's Redis is a cache (errors fall through to PostgreSQL); booking has a
  DB-only hold path and an outbox for Kafka; the gateway's limiter fails open.
  - Putting those in readiness would turn a Redis blip into *all pods unready*, a full outage, while the pods could
    still serve.
  - Never put another service in readiness: one slow service would cascade into all of them.
  - Those dependencies still show in the overall `/actuator/health` (dashboards, debugging).
- **Kafka health:** Spring Boot has no Kafka indicator, so notification has one: a `describeCluster` with a 2 s
  timeout on a long-lived `AdminClient`.
- **Graceful shutdown (P0, verified in P7):** `server.shutdown=graceful` + 20 s per phase.
  - On SIGTERM a service stops accepting requests, lets in-flight ones finish, then stops the Kafka listeners and
    schedulers.
  - In K8s, readiness goes DOWN on shutdown, so the endpoint is removed while requests drain.
  - `make stop` (SIGTERM) logged "Commencing graceful shutdown" → "Graceful shutdown complete" in all five, with no
    errors.

**Circuit breaker around Redis (booking)**
- **Problem:** Redis is an optimisation for holds (the DB guard is the truth), and P3 already fell back to the DB when
  Redis failed. But a *hanging* Redis (network partition, paused node) only fails after the 2 s client timeout, per
  call. A hold made two Redis calls (lock + live-update publish): 4 s per request during an outage, with threads tied
  up the whole time.
- **Circuit breaker states:**
  - **CLOSED:** calls go through and outcomes are recorded in a sliding window (10 calls).
  - **OPEN:** at least 50 % failures (or slow calls ≥ 1 s) once 5 calls were seen. For 10 s Redis is not called at
    all, and callers fail immediately.
  - **HALF_OPEN:** 2 trial calls. Success → CLOSED; failure → OPEN again.
- **Design choice:** an open breaker throws `RedisUnavailableException extends DataAccessException`, the exception
  type the callers already handle as "Redis down". So no new error handling was needed: the DB-only hold, the quiet
  lock release and the skipped live update all just became instant.
- **Only `DataAccessException` counts as a failure:** a bug (`IllegalStateException`) must not open the breaker and
  hide Redis.
- **Observability:**
  - `resilience4j_circuitbreaker_state{name="redis",state="open"} 1` (alert on it).
  - `…_not_permitted_calls_total`.
  - WARN log lines on every state change.
- **Test:** `RedisCircuitBreakerIT` **pauses** its own Redis container (`docker pause`: connections stay open but
  nothing answers, the realistic hang).
  - The first hold pays the timeouts; the next ones return 201 in < 500 ms; readiness stays UP.
  - After unpause the breaker goes half-open → closed and locks are written to Redis again.
- **Resilience4j core vs its Spring Boot starter:** the starter targets Boot 3. The core library + Micrometer binder
  configured in ~40 lines is easier to explain and has no annotation/AOP magic.
- **What the manual test showed beyond booking:**
  - With Redis paused, catalog's cache reads still wait 2 s (then fall back to PostgreSQL).
  - The gateway's rate limiter adds about 4 s to every request before failing open.
  - The booking breaker is necessary, not sufficient: the same pattern belongs on those two Redis clients (open
    item).

**Versioned cache names (decision 9)**
- **Problem (P5):** a Redis cache outlives a deploy. After P5 added fields to `ShowSeatingInfo`, catalog served old
  JSON without them from Redis, and booking failed on NOT NULL. The fix was a manual `FLUSH`, which is easy to forget
  and impossible during a rolling update (old and new pods run side by side).
- **Rule:** every cache name carries `:v<N>` (`show-seating:v2` → key `catalog::show-seating:v2::<id>`). Bump N in
  the same commit that changes the cached type's JSON shape.
  - New code reads and writes only new keys; old pods keep using old keys during the rollout.
  - Old entries expire by TTL. No flush, no deserialisation errors, no mixed reads.
- **Enforced by a test:** every `CacheNames` constant must match `[a-z-]+:v\d+`.
- **In-process caches** (booking's Caffeine) die with the process, so they need no version.
- **Alternatives:**
  - Flush on deploy: racy with rolling updates, and wipes good entries too.
  - A global cache prefix with the app version: every deploy starts cold, even when nothing changed.
  - Tolerant readers (ignore unknown fields): don't help when a field is *added* and required.

**API docs: one Swagger UI for the whole API**
- The gateway serves `/swagger-ui.html` and lists auth, catalog and booking. Their OpenAPI JSON comes through public
  `/api-docs/{service}` routes, rewritten to each service's `/v3/api-docs`.
- **Relative server URL (`/`):** springdoc would otherwise advertise the service's own host and port. "Try it out"
  would then call `localhost:8083` directly, bypassing the gateway (and failing CORS).
- `/internal/**` is excluded from the documents, and the bearer scheme makes "Authorize" work.
- `SPRINGDOC_ENABLED=false` (AWS) removes the UI, the documents *and* the gateway routes: nothing advertises the API
  surface in production.
- **Gotcha:** the docs routes are `/api-docs/*`, not `/v3/api-docs/*`. springdoc's own `/v3/api-docs/{group}`
  handler on the gateway answers before route lookup.

**Security headers on the gateway's own errors**
- SCG's `SecureHeaders` filter adds headers in `chain.filter(exchange).then(...)`, which an error signal skips. So
  401/404/413/429/503/504 had no `nosniff`, `X-Frame-Options`, CSP and the rest.
- The error handler now applies the same filter bean (same properties, HSTS still off locally) before it writes the
  ProblemDetail. Error pages are exactly where content sniffing and framing attacks are tried.

**The system starts empty (decision 10)**
- No seed or demo data anywhere. The admin creates theatre → screen + layout → movie + poster → show, and every test
  or script creates and deletes its own data.
- `docs/api.http` is the scripted admin setup plus the user journey. `scripts/smoke.sh` runs the same journey after
  every deploy (P14/P16) and cleans up in an `EXIT` trap, even when a step fails.

### Likely questions (short model answers)
1. **"How do you trace one request across services?"** A correlation id: generated or validated at the gateway,
   passed as `X-Correlation-Id` over HTTP and as a Kafka record header, put into the MDC in each service, and printed
   as a JSON field. One query in the log store finds every line. Next step: OpenTelemetry trace ids (P15) for
   timings per hop.
2. **"Liveness vs readiness?"** Liveness failing restarts the container, so it must only reflect the process itself.
   Readiness failing only stops traffic, so it includes the hard dependencies. Putting the DB in liveness causes
   restart storms during a DB outage; putting a cache in readiness turns a cache blip into a full outage.
3. **"Why a circuit breaker if you already had a fallback?"** The fallback decides *what* to do when Redis fails; the
   breaker decides *how fast* you find out. Without it every call waits for the timeout. With it, after a few
   failures calls fail instantly, threads are not tied up, and trial calls detect recovery.
4. **"What would you alert on?"** The breaker state `open` for more than a minute; the readiness of notification (its
   consumers stop); the 5xx rate per route at the gateway.
5. **"How do you deploy a change to a cached object safely?"** Versioned cache names (decision 9): new code uses
   new keys; old keys age out. It works during rolling updates, where old and new pods run at the same time.
6. **"Why JSON logs, and what must never be in them?"** Machine-parseable fields for search, alerting and
   correlation; one event per line, including stack traces. Never personal data (emails, names), secrets or tokens:
   log stores are widely accessible and long-lived. Use ids instead.
7. **"How does Swagger 'Try it out' work through a gateway?"** The UI loads each service's document via a gateway
   route; the documents declare a relative server, so calls go to the gateway origin with the token from
   "Authorize", like the real frontend. It is disabled in production by an env var.
8. **"How do you test something like a Redis outage?"** Testcontainers + `docker pause` on a dedicated container:
   real network behaviour (hung connections, client timeouts), assert latency and the metric, then unpause and
   assert recovery.

### Deviations from plan
- **Decision 10 and the seeder removal** were added to P7 during planning: no demo data anywhere, and smoke tests
  create their own catalog.
- **One extra fix:** gateway `Enable-Native-Access` in the jar manifest, found because the manual JSON-log check
  failed.
- **`RateLimitIT` made timing-safe:** it expected exactly 0 tokens left, but a whole-second refill can land
  mid-test.

### Follow-ups
- **Redis hangs beyond booking:** done in P7.1 (below).
- **P13:** `scripts/smoke.sh` after deploy needs `ADMIN_EMAIL`/`ADMIN_PASSWORD` from Jenkins credentials, plus `jq`
  on the agent.
- **P14:**
  - `LOG_FORMAT=json` and `SPRINGDOC_ENABLED` per environment.
  - Probes `/actuator/health/liveness|readiness` with `terminationGracePeriodSeconds` > 20 s.
  - Never enable a demo profile (there is none).
- **P15:** alert on `resilience4j_circuitbreaker_state{state="open"}` and on notification readiness. Promtail parses
  the JSON fields.
- **P18:** Playwright starts from an empty system (admin creates theatre/screen/movie/show, then a user books); k6
  creates its own data via the admin API.

## P7.1 – Redis resilience everywhere

### Why, for interviews

**The problem left over from P7**
- Only booking had a breaker. With Redis paused, every request through the gateway paid the rate limiter's Redis
  timeout, and every catalog read paid the cache's.
- The P7 measurement "GET /movies 4.1 s" was two costs added together: gateway 2 s + catalog 2 s.

**One pattern, three services**
- The same `redis` breaker in gateway, catalog and booking: same `seatlock.redis.circuit-breaker.*` keys,
  `REDIS_BREAKER_WAIT`, metric `resilience4j_circuitbreaker_state{name="redis"}` and WARN line on every state change.
  One Grafana panel and one alert rule cover all three, split by the `application` tag.
- The config class is copied per service rather than shared from `common`. Decision 6 keeps `common` framework-neutral,
  the same reason each service has its own `CorrelationIdFilter`.

**Gateway: fail open, but fast**
- Rate limiting already failed open (decision from P6): an outage of the limiter must not take the site down.
- **Gotcha:** SCG's `RedisRateLimiter` catches Redis errors itself and answers "allowed, `X-RateLimit-Remaining: -1`".
  A breaker wrapped around it would only ever see successes.
- So inside the Reactor breaker operator that `-1` answer becomes a `DataAccessException` (a failure for the breaker),
  and outside it becomes the fail-open answer.
  - The Lua script never returns a negative count, so `-1` cannot be a real answer.
  - The IT pins this, so an SCG upgrade that changes the behaviour fails a test instead of silently disabling the
    breaker.
- Redis command timeout 2 s → 500 ms (`REDIS_COMMAND_TIMEOUT`). A token-bucket call takes about 1 ms, so 500 ms is
  generous, and it bounds what a request pays before the breaker opens. Slow-call threshold 250 ms.
- **Trade-off to say out loud:** while the breaker is open nothing is rate limited, the login brute-force limit
  included. The mitigation is to alert on the open state; account lockout in auth would be the next layer.

**Catalog: skip the cache, never serve stale**
- **Where the breaker sits:** at the `RedisCacheWriter`, the layer under every cache. The cache manager is
  transaction-aware: evictions run *after the DB commit* in a transaction callback, where a `CacheErrorHandler` or a
  `Cache` decorator never sees them.
- **Behaviour:** Redis failing or skipped means a read is a miss (PostgreSQL answers) and a write is dropped. An admin
  write during an outage still returns 200.
- **Stale data:**
  - An eviction skipped during the outage would leave the old entry in Redis once it is back, served until its TTL.
  - The writer remembers which caches lost an eviction. The first Redis call permitted afterwards (the half-open
    trial) clears those caches completely, *before* it runs.
  - The remaining gap: the replica dies before Redis returns. The TTL (2–30 min) bounds that.
- **Second gotcha, found by the manual check:** with Lettuce, Spring Data Redis 4 sends cache puts, evictions and
  clears fire-and-forget. That had two consequences:
  - The recovery clear was still in flight when the read behind it ran: one stale read.
  - A failed eviction was never reported at all.
  - Fix: `immediateWrites()`. Every write's outcome now goes through the breaker, at about 1 ms per put while
    healthy. Afterwards: 3 outages, 90 reads after recovery, 0 stale.

### Likely questions (short model answers)
1. **"Why not just shorter timeouts?"** A short timeout makes each failure cheaper; a breaker makes it free after a
   few, gives you a state to alert on, and detects recovery with a handful of trial calls. The gateway uses both.
2. **"Why does the gateway fail open but booking keeps its DB guard?"** Different things are at stake: the gateway's
   Redis only protects capacity, so allowing traffic is safe; booking's Redis is one of two double-booking layers, so
   it falls back to the other layer (DB optimistic locking), never to "no check".
3. **"How do you know the cache is not stale after an outage?"** Lost evictions are tracked per cache and replayed as
   a full clear before Redis is used again; the IT renames a movie during the outage and asserts no read ever shows
   the old title.
4. **"What surprised you?"** Two libraries hid failures from the breaker: SCG swallowing Redis errors, and Spring
   Data Redis writing asynchronously. In both cases the tests had to prove the breaker actually sees the failure, not
   just that requests stay green.

### Gotchas
- **`docker pause` replays commands on unpause:** commands that timed out on the client were already on the socket,
  and Redis runs them when it resumes. Two booking seat locks appeared after the unpause. They were harmless: the
  values are the real hold ids, and they expire with the hold.
- **The breaker opens after the minimum number of calls, not requests:** with synchronous writes a catalog read
  makes 2 Redis calls (get, put), so the first 2–3 reads of an outage are slow (about 4 s each through the gateway),
  then about 10 ms.

### Follow-ups
- catalog's Redis timeout is still 2 s; 500 ms (as in the gateway) would cut those first reads to about 1 s.
- P15: one alert rule `resilience4j_circuitbreaker_state{name="redis",state="open"} == 1` for > 1 min, by
  `application`.

## P0–P2 audit – hardening the first three steps

Full findings, statuses and commits: [progress/audit-P0-P2.md](progress/audit-P0-P2.md).

### Why, for interviews

**How the audit was done**
- P0–P2 were built before plan reviews existed, and later phases set stricter patterns. So the first three steps
  were reviewed **against the code**, not their handoff docs. The yardstick was a fixed list: security (JWT,
  refresh tokens, passwords, enumeration, mass assignment, admin seed), catalog rules, the later phases' patterns,
  and tests/build.
- The output was a findings report by severity (file:line, evidence, fix, effort, tests), plus a list of things
  that were **good and must not change**. Nothing was edited before the plan was approved.
- Fixes then went in as one small commit each, in severity order, with a full `./mvnw verify` before every commit.
  Each was checked manually through the gateway afterwards (15 checks), and the test data was cleaned up.
- Result: no critical issue, because the security core held up. The real bugs were **domain invariants and side
  effects**, the kind that tests of single endpoints do not catch.

**H1/H2: domain invariants that leaked through a second write path**
- The "no overlapping shows on a screen" rule had three layers: service check, screen row lock, and a PostgreSQL
  `EXCLUDE USING gist` constraint. It still broke, because `end_time` is *derived* (start + movie duration) and
  stored. Editing the **movie** changed the input of the rule without touching any show.
  - Lesson: an invariant is only as strong as every path that can change its inputs.
  - Fix: the duration is locked once shows exist (409 `duration-locked`), the same idea as "layout locked once shows
    exist".
- A show's movie and screen could be changed after booking had seats, holds and bookings keyed to that screen's seat
  ids. Now only the start time and prices may change (`show-locked`), and a started show is history
  (`show-started`).
- **What was deliberately not done:** refusing edits of shows that have bookings. catalog would have to ask booking,
  but booking already calls catalog, so that is a dependency cycle. The proper design is a **show-cancellation saga
  over Kafka**: catalog publishes `show.cancelled`, booking cancels, refunds and emails. It is recorded as a stretch
  item.

**M1: a cache that leaks into permanent data**
- booking copies names from catalog's cached seating info into every booking ("a ticket keeps what was sold").
- Renames did not evict that cache. A stale-for-10-minutes cache therefore became **permanently wrong data** in
  bookings and emails.
- Fix: the missing evictions, plus a written write → cache table in `CacheNames` that has to be kept in step.

**M3: side effect before commit**
- S3 is not in the database transaction. Deleting the old poster *inside* the transaction meant a failed commit
  (two admins, `@Version`) left the movie pointing at a deleted object.
- Fix: register the delete as a `TransactionSynchronization.afterCommit`. A rollback deletes nothing.
- It is the same rule as the transaction-aware cache evictions from P2 (`9ed0976`). **Any non-transactional side
  effect (S3, Kafka, email, cache) happens after commit, or goes through an outbox.**

**L1: testing the JWT attacks, not only the happy path**
- HS256 was already pinned *before* the signature check. The missing piece was the proof: tests now cover:
  - tokens signed with HS384/HS512 using the shared secret
  - an `RS256` header over an HMAC signature: the classic algorithm confusion, where a library picks the verifier
    from the attacker-controlled header
  - `alg: none`
  - each required claim missing
  - a future `nbf` or `iat`
- Error messages no longer quote token content. They end up in logs, and attacker-chosen text there can forge log
  lines.

**L2: revoke reasons make reuse detection trustworthy**
- Before, any revoked refresh token that came back counted as theft, so a stale token after logout raised the alarm.
- Now `revoked_reason` (`ROTATED`, `LOGOUT`, `REUSE`) is recorded. Only a *rotated* token coming back revokes the
  family, logs the WARN and counts in `seatlock_auth_refresh_reuse_total`, so an alert on that metric means
  something.
- What it does not fix: two tabs refreshing with the same token at the same moment. That is solved in the client:
  the P8 frontend refreshes single-flight, sharing one in-flight refresh across tabs with Web Locks or
  BroadcastChannel.

**Smaller fixes worth one sentence each**
- **Infra:** compose ports bound to `127.0.0.1`. Docker's iptables rules bypass ufw, and Redis and Kafka have no
  authentication.
- **Auth: BCrypt outside the DB transaction:** a ~100 ms CPU step must not hold one of 10 pooled connections.
- **Catalog: `lock_timeout` on every connection:** PostgreSQL has no `FOR UPDATE WAIT n`, so a stuck transaction
  becomes a fast 409, not a hang.
- **Catalog: title searches are not cached:** unbounded user input must not become keys in the `noeviction` Redis
  that holds the seat locks.
- **Auth: expired refresh tokens purged hourly:** a plain idempotent `DELETE`, safe on every replica.

### Likely questions (short model answers)
1. **"How would you review code you didn't design?"** Fix the yardstick first (decisions, later patterns, a security
   checklist), read the code rather than the docs, and rank findings by impact with evidence. Write down what must
   *not* change, then fix in small verified commits.
2. **"You had a DB constraint against overlaps. How could overlaps still happen?"** The constraint checks stored
   `end_time`, and that value was derived from another table's column. Changing the movie's duration bypassed every
   layer. Lock the input or recompute the derived value; we locked it.
3. **"Why not just call booking from catalog before deleting a show?"** booking already depends on catalog; the
   reverse call makes a cycle, couples availability, and still races. An event-driven cancellation saga keeps the
   dependency one-way and lets booking own refunds.
4. **"Why would a token that was logged out not trigger reuse detection?"** Reuse detection exists to catch a copied
   token. A logged-out token coming back is a stale client, and treating it as theft just produces false alarms.
   The revoke reason separates the two.
5. **"What did the audit find that wasn't in the code under review?"** Two flaky ITs that depended on test order or
   ports. Logback is configured once per JVM, so a JSON-logging IT passed only when it ran first. A port freed by
   `ServerSocket(0)` was later given to the gateway under test, which then proxied to itself.

### Accepted trade-offs (said out loud, not changed)
- `/register` answers 409 for a taken email, so registration reveals which emails exist. It is rate-limited; most
  sites accept this.
- No per-account lockout: rate limiting is by IP at the gateway.
- ~~The refresh token travels in the JSON body, not an httpOnly cookie (decided in P8).~~ **Resolved in P8:** browser
  clients get it as an HttpOnly cookie; API clients keep the body (see "P8 – Frontend & auth").
- `GET /theatres` is unpaginated, and title search has no trigram index: the data is small.

### Gotchas
- **`./mvnw verify clean` is not `clean verify`:** in a reactor, each module is cleaned right after it is verified,
  so the next module compiles against a deleted `common/target/classes`.
- **Strict Mockito stubs in `@BeforeEach`:** new guard tests that reject a request before the stubbed calls made
  those stubs "unnecessary"; `lenient()` on the shared setup stubs fixed it.

### Follow-ups
- Stretch: show-cancellation saga (`show.cancelled`).
- ~~P8: single-flight token refresh across tabs.~~ Done in P8 (one shared promise per tab + Web Locks across tabs).
- P12: `correlationId` and typed problem types in every service's ProblemDetail (skipped here, D2); set
  `S3_PUBLIC_ENDPOINT` for containerised catalog.
- P16: bucket lifecycle rule for unconfirmed poster uploads.

## P8 – Frontend & auth

### Why, for interviews

**Where the tokens live in the browser**
- **The threat that decides it is XSS.** Any script running on the page, injected or from a compromised dependency,
  can read localStorage, sessionStorage, JavaScript variables and non-HttpOnly cookies. A refresh token lasts 7 days;
  stolen, it means a week of access from anywhere.
- **The refresh token goes in an HttpOnly cookie,** which scripts cannot read at all; the browser only attaches it.
  The attributes narrow it further:
  - `SameSite=Strict`: never sent on a request started by another site.
  - `Path=/api/v1/auth`: it only reaches login/refresh/logout, never the rest of the API.
  - `Max-Age` = the token's own 7 days.
  - `Secure` behind TLS (`REFRESH_COOKIE_SECURE`; off for plain http://localhost).
- **The access token stays in memory only** (a Zustand store, no `persist`).
  - It is still reachable by XSS while the tab is open, but it lives 15 minutes and dies with the tab.
  - After a reload, one silent refresh with the cookie restores the session.
  - **The main mitigation for what is left is a strict Content-Security-Policy** (P12 nginx: `script-src 'self'` and
    friends), which stops injected scripts from running at all.
- **Why not put the access token in a cookie too?**
  - Then every API call would carry an ambient credential, and the whole API would need CSRF protection.
  - With a bearer header that a foreign page cannot add, CSRF has nothing to ride on. Only the three auth endpoints
    see a cookie, and they are protected below.

**One API, two client modes (decision 11)**
- `X-Auth-Client: web` selects browser mode: login/refresh set the cookie and leave `refreshToken` out of the body,
  and refresh/logout read the cookie. Without the header, nothing changes: curl, `scripts/smoke.sh`, `docs/api.http`
  and future mobile or service clients keep the JSON body.
- **Implementation:** separate handler methods with `@PostMapping(headers = "X-Auth-Client=web")`. Spring MVC prefers
  the more specific mapping. The old handlers are byte-for-byte unchanged, which is an easy argument that nothing
  regressed.
- **The header is also the CSRF defence for the cookie:**
  - A cross-site HTML form cannot set custom headers.
  - A cross-site `fetch` with one needs a CORS preflight, and the gateway refuses it (`X-Auth-Client` is not an
    allowed header; `CorsIT` pins that).
  - A request without the header lands in API mode, which never reads cookies (`WebAuthFlowIT` pins that).
  - Add `SameSite=Strict` on top. And even a forged refresh would be useless: the new token comes back in a response
    the attacker's page cannot read.
  - So no CSRF tokens, and `csrf().disable()` stays, with the reason written in `SecurityConfig`.
- A separate `WebTokenResponse` record (no `refreshToken` field) instead of a nullable field means the token cannot
  leak into the body through a mapping slip.

**Same origin: the dev proxy and, later, nginx**
- The app only calls relative `/api/...` URLs. Vite (dev) and nginx (containers, P12) forward `/api` and `/ws` to the
  gateway.
- **For the browser everything is one origin:**
  - No CORS preflights.
  - No `Access-Control-Allow-Credentials`.
  - The cookie is first-party, and `SameSite=Strict` just works.
- `changeOrigin: false` keeps the browser's `Host`. The gateway then sees `Origin == Host`, so it doesn't treat the
  request as CORS at all (`AuthCookieIT` pins that).
- CORS stays configured for genuinely cross-origin callers, without credentials.

**Single-flight refresh, in a tab and across tabs**
- **Refresh tokens rotate and are single-use** (P1). Reuse detection revokes the whole session when an already rotated
  token comes back, because that is how a stolen copy shows itself. So the client must never present the same refresh
  token twice.
- **In one tab:** the access token expires and the next screen fires 3 requests, so 3 × 401. A naive interceptor
  refreshes 3 times, and the 2nd and 3rd present a token the 1st just rotated.
  - The fix is one module-level `inFlight` promise: every 401 awaits the same refresh, then each request is retried
    once with the new token.
  - Test: 3 parallel 401s → exactly 1 refresh call, all 3 retried. The refresh handler waits until all 3 were
    rejected, so the test is deterministic. With the dedup removed, the test fails with 3 calls.
- **Across tabs:** each tab is its own JavaScript world, but they share the cookie jar, so two tabs refreshing at once
  present the same cookie.
  - `navigator.locks.request('seatlock-token-refresh', …)` is one mutex per origin, across tabs. Tab B waits until
    tab A's response, and with it the rotated cookie, has arrived, then presents the new cookie.
  - Each tab still gets its own access token; there is no need to share it.
- **Proof:**
  - Measured with curl through the proxy: two parallel refreshes with one cookie → 200 + 401 ("already used").
  - Headless Chromium, two tabs loading at the same moment: 5 rounds, all refreshes 200. With Web Locks disabled
    (control run): a 401 in round 3, i.e. one tab logged out.
- **Why not BroadcastChannel alone?** It only sends messages; it can't make tab B wait for tab A. A homemade
  "leader tab" protocol over it has races of its own. Web Locks is the browser primitive for exactly this.
  BroadcastChannel is still used for what it is good at: telling other tabs "logged out".
- **Failures:** a refresh 401 is definitive, so the store is cleared and the route guard sends the user to
  `/login?next=<page>`. A network error or 5xx says nothing about the session, so it is kept.
- **A failed web refresh leaves the cookie alone** (no `Max-Age=0` on 401): a late 401 from a lost race must not
  delete the newer cookie the winner just set.

**Smaller decisions worth naming**
- **Route guards are UX, not security:** every rule is enforced again by the gateway and the services (decision 6).
  RequireRole renders a 403 page rather than redirecting, so the user understands what happened.
- **Open-redirect guard:** `next` must start with `/` and not `//` or `/\`. Otherwise
  `/login?next=//evil.example` would turn our login page into a phishing springboard.
- **Correlation ids end to end:**
  - The client creates a new `X-Correlation-Id` per request.
  - Error toasts show it with a copy button.
  - It is read from the ProblemDetail body (the gateway's errors), else the response header, else the id we sent.
  - A user's screenshot then finds the request in every service's log.
- **Client validation mirrors the server's** (email ≤ 254, name ≤ 100, password 8 characters to **72 UTF-8 bytes**,
  BCrypt's limit). The server's 400 `errors` map still lands on the same fields, because the server is the authority.
- **`getValidAccessToken()`** (the token if valid for > 30 s, else the single-flight refresh) is ready for P10's STOMP
  client: a WebSocket authenticates once at CONNECT, so every reconnect needs a fresh token.

### Likely questions (short model answers)
1. **"Why not localStorage? Everyone does it."** Anything in localStorage is one XSS away from being exfiltrated and
   outlives the tab. HttpOnly makes the long-lived token unreadable to scripts; the short-lived one lives in memory.
   It is defence in depth, together with a CSP.
2. **"Doesn't a cookie bring CSRF back?"** Only for the three auth endpoints that read it. They need a custom header
   (impossible for forms, preflight-refused cross-origin), the cookie is `SameSite=Strict`, and a forged refresh's
   answer is unreadable to the attacker.
3. **"What happens when 10 requests get a 401 at once?"** One refresh; all 10 await the same promise and retry once
   with the new token. A second 401 on a retry goes to the caller (no loops).
4. **"And with two tabs?"** Web Locks serialise the refreshes, so the second tab presents the rotated cookie, not the
   stale one. Without the lock, reuse detection would revoke the session; I reproduced that as a control.
5. **"How do you log out every tab?"** The server revokes the session and deletes the cookie (shared by all tabs);
   a BroadcastChannel message makes the other tabs drop their in-memory token immediately.
6. **"Why a dev proxy instead of enabling CORS?"** Production is same-origin behind nginx anyway. The proxy makes dev
   identical: same cookie rules, no credentials over CORS, no preflights, relative URLs only.
7. **"Access token in memory, so a reload logs me out?"** No: on load the app does one silent refresh with the cookie
   and shows a loading state meanwhile. StrictMode's double effect still sends one request, thanks to single-flight.

### Gotchas
- **Old npm 11 writes a lock file that `npm ci` rejects** ("Missing: ajv@6 from lock file"). @hookform/resolvers
  declares an optional `ajv ^8` peer next to ESLint's `ajv@6`. npm 11.21.3 writes a valid lock that 11.8 also
  installs. Since P9 the local npm is 11.21.3 (Node 24.23), so no workaround is needed.
- **Peer ranges lag behind majors:**
  - typescript-eslint supports TypeScript < 6.1, so TypeScript 6.0.
  - jsx-a11y declares ESLint ≤ 9, so its range is widened with `overrides` after checking that every a11y rule fires on
    ESLint 10.
  - jsdom 30+ needs Node ≥ 24.15, so jsdom 29 (jsdom 31 since P9, after updating Node to 24.23).
- **MSW 3 renamed `onUnhandledRequest` to `onUnhandledFrame`.** React Router 8 drops `react-router-dom`: use
  `RouterProvider` from `react-router/dom`.
- **jsx-a11y's `aria-role`** flagged `<RequireRole role="ADMIN">`, a component prop, not ARIA. Fixed with
  `ignoreNonDOM`.

### Follow-ups
- **Refresh reuse grace window (open item):**
  - The problem: if the refresh response is lost after the server rotated (tab closed mid-request, network drop), the
    browser keeps the old cookie. The next refresh then counts as reuse, the family is revoked and the user is logged
    out.
  - The industry fix: accept the *immediately previous* token for about 10–30 s after its rotation, and answer with
    the current one, or a re-rotation.
  - Worth doing before real traffic; it needs a `rotated_at` check in `TokenService.rotate`.
- **P10:** the STOMP client calls `getValidAccessToken()` in `beforeConnect`.
- **P12, nginx in front of the SPA:**
  - SPA history fallback; `/api` and `/ws` proxied to the gateway with `Host` preserved.
  - A strict CSP: `default-src 'self'; script-src 'self'; connect-src 'self'` (ws/wss same origin);
    `img-src 'self' blob: data:` + the S3/MinIO public endpoint; `frame-ancestors 'none'`.
  - The usual security headers.
- **P14/P16:** `REFRESH_COOKIE_SECURE=true` wherever TLS terminates.
- **Code splitting** (the bundle is 549 kB) once P9–P11 add pages: lazy-load the admin area.

## P9 – Browse & details

### Why, for interviews

**The URL is the state**
- **Everything the movies page shows is derived from the URL** (`/?q=dune&city=Pune&genre=Drama&page=2`); there is no
  second copy in React state or a store. A link can be shared, a reload keeps the filters, and Back/Forward step
  through them with no extra code. Bookmarkable state is also what the browser history is for.
- **One place knows the format:** `browseParams.ts` parses (malformed values fall back to defaults: URLs get
  hand-edited) and serialises (empty filters and page 1 are left out, so every state has exactly one URL). Pages
  are 1-based in the URL for people, 0-based for the API.
- **History hygiene:** a select change or Reset *pushes* an entry (Back undoes it); typed search *replaces* the
  current one, so a search does not leave one entry per pause in typing. Pagination is a real `<Link>`, so every page
  has its own URL.
- **Debounce on the event, not on a value:** the search box calls a debounced function (300 ms) from `onChange`.
  The common alternative, `useDebounce(value)` plus an effect that writes the URL, also fires when the URL changes
  through Back, and pushes the old term straight back.
- **The box follows Back/Forward** with React's "adjust state during render" pattern (compare with the previous prop
  value, then set state), not an effect that syncs. It also remembers the term it last sent: when the URL changes to
  exactly that, it is the box's own update arriving and the text is kept. Without that, a letter typed while the
  update was in flight was overwritten. I found it as a test that failed about 1 run in 10 under load.
- **`flushSync` for URL-driven controls.** React Router renders navigations in a transition. Until that commits, a
  controlled `<select>` still shows the previous URL, and its next change builds on it. Under load, selecting a city
  right after a search dropped the search term. Navigating with `flushSync: true` commits the URL change at once;
  pagination links keep the default transition. React's rule behind it: updates to a controlled input's value must be
  synchronous.

**Query caching (TanStack Query)**
- **Keys are data:** `['catalog', 'movies', {q, city, genre, language, page, size}]`, built by one `catalogKeys`
  factory. Different filters = different cache entries; Back to a previous filter is instant from the cache. All keys
  start with `['catalog']`, so after an admin write (P11) one `invalidateQueries({queryKey: ['catalog']})` refreshes
  everything.
- **`staleTime` per resource:** the catalog changes only through admin writes, so filter options and movie details
  stay fresh for 5 min, search pages 60 s, showtimes 30 s (shows drop off as they start). Within that time a remount
  makes no request at all.
- **`keepPreviousData`** keeps the current page visible (dimmed, `aria-busy`) while the next one loads: no skeleton
  flash on every page turn.
- **Errors are handled once, centrally:** a `QueryCache.onError` shows one toast per failed fetch (after retries),
  with the correlation id as "Ref" for bug reports. It skips 401 (the session flow handles it), 404 (pages render their
  own not-found) and queries with `meta.silent`. Pages also render an inline error with the Ref and "Try again".
  Retries: none on a 4xx (it will not fix itself), two on a 5xx or a network error.
- **Two layers of cache, and that is fine:** the server caches in Redis (one key per filter combination, evicted by
  admin writes), the browser in TanStack Query. The browser cache bounds how often a visitor asks; Redis bounds how
  often the database is asked across all visitors.

**Filter options come from the data**
- `GET /api/v1/movies/filters` returns the distinct theatre cities and the movie genres and languages, de-duplicated
  ignoring case (the search matches ignoring case) and sorted. A hard-coded list drifts from what admins enter. A list
  built from the current results page would miss everything on other pages.
- One small response that every visitor asks for, so it is cached under one Redis key, `movie-filters:v1` (decision 9),
  and evicted after commit by movie and theatre writes. The eviction matrix in `CacheNames` documents who evicts what.

**Time zones**
- **Two kinds of time:**
  - A show's start is an `Instant` (UTC on the wire).
  - A release date and the `?date=` filter are a `LocalDate`, a calendar date with no zone.
- **"Shows on 7 Dec" means 7 Dec in India.** Catalog turns the date into a UTC window in Asia/Kolkata. The browser
  must use the same zone for "today", the date strip and the show times, or a visitor abroad (or a laptop on UTC)
  sees the wrong day. `Intl.DateTimeFormat` with `timeZone: 'Asia/Kolkata'` does it with no date library.
- **The edge that proves it:** a 00:30 IST show on 7 Dec is 19:00 UTC on the 6th. It belongs under Mon 7 Dec, which
  is checked in unit tests and in a browser set to London time.
- **Calendar dates never touch a zone:** "today in IST" comes from `en-CA` formatting (`YYYY-MM-DD`), the next days
  from UTC-midnight arithmetic, and a release date is formatted in UTC. Parsing `'2026-12-05'` as local time is how a
  date shows up as the 4th in America.
- **Past shows are hidden twice:** the server filters `startTime > now`, but its answer may be cached (Redis 2 min,
  browser 30 s) and the page may stay open. The client filters again against a `useNow()` clock that ticks every 30 s.
  Render code cannot call `Date.now()` itself: React 19's purity lint rule, because a render must not depend on when
  it runs.

**Empty states are product states (decision 10)**
- **"No movies yet":** no filters and nothing at all. A new system looks like this, so it says what happens next, and
  admins get a link to the admin area.
- **"No movies match these filters":** something is filtered and nothing matches. It offers a way back ("Show all
  movies"). Mixing the two up would tell a user "nothing here" when the filters are the problem.
- Also: a page past the last offers page 1; a day with no shows offers "Show all cities" or another date; an unknown
  or malformed movie id shows "Movie not found" (a malformed one without asking the API).
- Tests default to an empty catalog (MSW handlers in `setupServer(...)`), as the real system does.

**Images and layout**
- Posters use the stable `/api/v1/movies/{id}/poster` (a 302 to a short-lived presigned URL). The `<img>` never holds
  an expiring URL, so a cached page never shows a broken image.
- They sit in a fixed `aspect-ratio: 2/3` box with `width`/`height` attributes: no layout shift while they load
  (measured: 0 shifts inside the grid). `loading="lazy"` except the details page's hero image.
- A missing or failing poster (404, rate limit, storage down) becomes a placeholder with `role="img"` and a label.
- **24 per page, not the API's 50:** 24 fills 1, 2, 3 and 4 columns evenly, and a page's poster requests stay under
  the gateway's burst of 40 per client.

**Accessibility**
- Each card has one link, the title, stretched over the card with `::after`. A screen reader hears a short link name
  instead of the whole card, and the card shows a focus ring with `:has(:focus-visible)`.
- Filters are labelled form controls in a `role="search"` form. The date strip is a group of `aria-pressed` toggle
  buttons. Showtimes sit under theatre (`region`) and screen (`group`) headings, so a link only needs "7:30 pm from
  ₹180.00".

### Likely questions (short model answers)
1. **"Why keep filters in the URL instead of a store?"** The URL is the one piece of state the browser already shares,
   persists and navigates. A store would need syncing in both directions, and the bugs live in that sync.
2. **"How does your debounce interact with Back?"** The debounce is on the input event, not on a value-to-URL effect,
   so URL changes from Back never trigger a write. The box adopts the new URL value during render. It ignores only
   its own update arriving, so keystrokes typed meanwhile are kept.
3. **"Why `flushSync`? Isn't that a performance smell?"** For a controlled input, it is the correct priority:
   React keeps input updates synchronous. The navigation renders one small page, and without it the select acted on
   a stale URL (reproduced under load). Page links keep transitions.
4. **"What is `staleTime` vs `gcTime`?"** `staleTime`: how long data counts as fresh, with no refetch on mount.
   `gcTime`: how long unused data stays in memory. Catalog data has a long staleTime; showtimes a short one.
5. **"How do you avoid toasting the same error from three components?"** The toast hangs off the QueryCache, which
   reports each failed fetch once, however many components use the query.
6. **"A user in London opens the site at 23:00. What is 'today'?"** India's date, already the next day; the strip and
   the times are formatted in Asia/Kolkata, matching the server's `?date=` meaning.
7. **"Why does the filter endpoint de-duplicate ignoring case?"** The search matches ignoring case, so "pune" and
   "Pune" are one filter value; offering both would be two options with the same result.
8. **"What if the cache serves a show that has just started?"** The client filters it out against its own clock, which
   ticks every 30 s. Booking also rejects holds on started shows (P3), so a stale button cannot sell a seat.

### Gotchas
- **`waitForLoadState('networkidle')` returns immediately after the first page load:** it is a page-lifecycle state,
  not "wait for this fetch". My first Playwright run read lists before they re-rendered. Poll for the expected value
  instead.
- **Two flaky-looking tests were real races** (search box, `flushSync`), visible only with two test suites running at
  once. A stress loop (20 runs in parallel pairs) is the check.
- **React Router's `setSearchParams(prev => …)` is not "latest":** it hands you the params of the render that
  created the setter.
- **`vi.useFakeTimers({ toFake: ['Date'] })`** fakes only the clock: MSW, user-event and React keep real timers.
- **eslint-plugin-react-hooks 7 rules met here:** `purity` (no `Date.now()` in render: `useNow`); `set-state-in-effect`
  (so "adjust state during render"); `act(() => vi.advanceTimersByTime(…))` needs braces, because it returns a
  thenable.

### Follow-ups
- **P10:** `/shows/:showId` gets only the id. The catalog show details are public, while the seat map (`GET
  /shows/{id}/seats`) needs a token, so anonymous users see the show and a login link before the seat map loads.
- **P12:** let the poster 302 carry `Cache-Control: private, max-age=<presign TTL minus a margin>` (today 5 min), so
  browsers re-request `/poster` less often (fewer gateway hits and rate-limit tokens).
- **Code splitting:** the bundle is 572 kB; lazy-load the admin area in P11.

## P10 – Live seat selection & checkout

### Why, for interviews

**Snapshot + live updates without a race**
- **The problem:** the page needs the current seat states (REST snapshot) *and* every change after that (STOMP
  updates). Fetch first and subscribe second, and a change made in between is lost; the page shows a free seat that
  is taken until the next reload.
- **The order:** subscribe first, then fetch the snapshot. Updates arriving while the snapshot is in flight go into a
  buffer; when the snapshot arrives, the buffer is replayed on top of it, in arrival order. A change made before the
  subscription is in the snapshot; one made after it is in the buffer. Nothing falls in between.
- **Why replaying is safe:** every update is an *absolute* assignment ("A7, A8 are now HELD by hold X until T"), not a
  delta. Replaying one the snapshot already reflects changes nothing, and replaying them all in publish order ends in
  the newest state. Deltas ("one more seat taken") would double-count.
- **Stale updates:** each seat remembers the `occurredAt` of the last update applied to it and ignores older ones.
  That covers two booking replicas committing A then B but publishing B first. `occurredAt` has microseconds and
  Jackson drops trailing zeros (`…:00Z` vs `…:00.5Z`), so it is parsed to a number; a string compare gets it wrong.
- **Duplicates:** `eventId` de-duplication (the last 1000 ids), so a redelivered update is a no-op.
- **Residual window, said out loud:** the simple broker sends no receipt for SUBSCRIBE, so there are a few
  microseconds between sending SUBSCRIBE and the broker registering it. A change committed in that window is still in
  the snapshot, because the snapshot is read after a full HTTP round trip.
- All of this is a **pure reducer** (`seatState.ts`) wrapped in a tiny external store (`useSyncExternalStore`), so the
  ordering rules are unit-tested without React, and the page can read the new state right after an update to react to
  "a seat you selected was just taken".

**Reconnects**
- Redis pub/sub and the simple broker keep no history, so updates sent while a client is disconnected are gone.
  Therefore **every (re)connect fetches a new snapshot**, with the same buffering. The last state stays on screen
  meanwhile, under a "Reconnecting… · seats may be out of date" badge.
- **Backoff:** stompjs reconnects exponentially, 1 s doubling to a 30 s cap, so a restarting server is not stormed.
  On top of that, the browser's `online` event or the tab becoming visible again (laptop wakes up) triggers an attempt
  at once, so "Live" is back in milliseconds instead of up to 30 s. In the two-user run: 85 ms.
- **Auth on reconnect:** browsers cannot set headers on a WebSocket handshake, so the token goes in STOMP CONNECT.
  `beforeConnect` runs before every attempt and asks `getValidAccessToken()` (refreshing single-flight, P8), so a
  reconnect an hour later still authenticates. It never throws: in stompjs 7 a rejected `beforeConnect` silently ends
  the reconnect loop (I read the library source to confirm); without a token it connects anyway, the server refuses,
  and the backoff retries.
- **Fallback:** if the socket never comes up (a proxy that blocks WebSockets), the seats still appear after 4 s,
  marked as not live.

**Clock skew**
- A hold expires at the server's `expiresAt`. A countdown computed with the browser's clock is wrong by however far
  that clock is off (minutes are common on unsynced machines). The page shows the server's deadline on the server's
  clock: every API response carries an HTTP `Date` header, and the offset is estimated NTP-style:
  `offset = Date + 500 ms − (sentAt + receivedAt) / 2`. +500 ms because `Date` is truncated to the second; the sample
  with the shortest round trip wins, because its uncertainty is smallest (±0.5 s + RTT/2).
- The countdown recomputes from the clock every second instead of decrementing a counter, so a sleeping tab cannot
  drift.
- Expiry at 0: "Your hold expired", the hold is cleared and a new snapshot is fetched. A HELD seat whose `heldUntil`
  has passed is shown as available even before the sweeper's EXPIRED update (≤ 10 s later), because the server lets a
  new hold take over such a seat. In the `HOLD_TTL=40s` run, the other user's map freed the seat at 39.7 s.

**Idempotent checkout from the UI**
- The server side (P5) replays a stored response for a repeated `Idempotency-Key`. The UI's job is to send the
  *same* key for every retry of one attempt and a *new* key for a new attempt.
- **Key = one attempt = one hold + one choice,** kept in sessionStorage under the hold id. A double click, a retry
  after a lost response or a 429, and a reload mid-payment all reuse it, so they replay instead of charging twice. In
  memory, the key would be lost on reload; in localStorage, it would outlive the tab for no reason. It is not a secret
  (it only works with the user's token), unlike the access token, which stays in memory.
- Picking the other demo button afterwards is a new request body, so it gets a new key (the old key would be a 422);
  the hold can only be paid once, so that cannot double-charge either.
- **Double submit:** buttons are disabled while paying, and a `useRef` guard blocks a second call in the same tick,
  before React has re-rendered. The test fires two `click()`s in one `act()`; without the ref it sends two requests.
- Outcomes map to actions: 201 → ticket (replayed → "Already paid"); 402 / 502 / hold-lost → "seats released", back
  to the map; checkout-in-progress, 429 and network loss → stay, and press the same button again (same key).
- **Pending tickets** are polled every 2 s for at most 60 s, then "Still processing" with "Check again". Recovery
  settles stuck checkouts within about 2 minutes, so polling forever would only load the server.

**Accessibility of the seat map**
- **ARIA grid** (rows → row header + cells, each cell a `<button>`), with **roving tabindex**: one seat is in the Tab
  order, so Tab enters and leaves a 300-seat map in one step. Arrow keys move to the nearest *seat* (skipping aisles
  and empty rows; up/down picks the closest column), Home/End jump to the row ends, Enter/Space toggle (native
  button).
- **Labels say everything a sighted user sees:** "Row C, seat 3, Gold, ₹250.00, held by someone else". Taken seats
  stay focusable with `aria-disabled` (not `disabled`), so keyboard and screen-reader users can explore the map.
- **Never colour alone (WCAG 1.4.1):** category = colour + border shape (solid, double, rounded recliner); status =
  fill + symbol or pattern (✓ selected, ★ yours, stripes held, ✕ booked). A legend shows both.
- **Live regions with restraint:** "seat taken" notices are polite; the countdown is a `timer` whose spoken text
  changes only at minute marks, 30 s and 10 s, not every second.
- **Performance:** `Seat` is `React.memo` with primitive props and one stable `onToggle` (a ref to the latest
  handler), and key handling is delegated to the grid. A live update re-renders only the seats whose view changed.

### Likely questions (short model answers)
1. **"Why subscribe before fetching?"** Otherwise a change between the fetch and the subscription is lost. Subscribing
   first means every change is either in the snapshot or in the buffer.
2. **"Couldn't you just apply events with a timestamp newer than the snapshot?"** The snapshot has no precise
   timestamp (the `Date` header has whole seconds), and per-seat ordering is what matters. Absolute updates replayed in
   order, plus a per-seat `occurredAt` watermark, need no snapshot time.
3. **"What happens to updates while the socket is down?"** They are lost by design (pub/sub). Every reconnect fetches
   a new snapshot, so the page converges.
4. **"How do you handle the access token expiring during a long WebSocket session?"** The open connection was
   authenticated at CONNECT and stays open. Each *re*connect calls `getValidAccessToken()` first, which refreshes if
   the token has less than 30 s left.
5. **"Why not count down from 300 seconds locally?"** Client clocks are wrong and sleeping tabs pause timers. The
   deadline is the server's `expiresAt` on the server's clock (estimated from `Date`), recomputed every second.
6. **"A user double-clicks Pay on a slow network. What happens?"** The ref guard and disabled buttons send one request.
   If a second request does go out (another tab, a reload), it carries the same Idempotency-Key and the server replays
   the first answer: one charge, one booking.
7. **"Why sessionStorage for the key?"** It must survive a reload (that is the case it exists for) but not the tab,
   and it is not a credential.
8. **"How is the seat map usable without a mouse or without colour vision?"** One Tab stop, arrow-key navigation,
   complete labels, and every colour paired with a shape, symbol or pattern.
9. **"How do you test real-time code without a broker?"** The page depends on a `SeatEventsSource` interface; tests
   inject a fake and play the broker (`goLive`, `drop`, `emit`). The STOMP adapter has its own test against a mocked
   `Client`, and a two-browser Playwright run covers the real thing.

### Gotchas
- **stompjs 7: a rejected `beforeConnect` ends the reconnect loop** with no error. Catch inside it.
- **`findByRole` can return a node that is about to be replaced:** after navigating between two pages that both say
  "Booking not found", it found the old heading, which React then removed. Wait for the new request first, or use
  `waitFor(() => getByRole(...))`.
- **`waitFor` with fake timers:** its own timeout is a fake timer too. Advancing time inside it expires it after two
  rounds. Use a bounded loop of `advanceTimersByTimeAsync`.
- **MSW: the first handler in one `server.use(a, b)` call wins.** A "fail three times" handler must come before the
  normal one and fall through by returning `undefined`.
- **A double-click test with user-event does not prove a ref guard:** React re-renders (and disables the button)
  between the two clicks. Two `click()` calls inside one `act()` do.
- **A test for "re-check every 1 s" passed with 5 s** because expiry landed exactly on a 5 s tick. Putting it between
  ticks (32 s) made it bite.
- **In dev, Vite's HMR client opens a WebSocket of its own (`/`).** Count only `/ws` when checking that anonymous
  users open no seat socket.

### Follow-ups
- **P12 (nginx):** proxy `/ws` with `proxy_http_version 1.1`, `Upgrade`/`Connection: upgrade` headers and a
  `proxy_read_timeout` well above the 10 s heart-beat. nginx sends its own `Date` header: still a server clock, so the
  skew estimate keeps working.
- **P13 (CI):** tune Vitest for the Jenkins agent (`maxWorkers`, a slightly higher `testTimeout`) against cold-start
  timeouts of a file's first test.
- **P18:** the two-browser script (hold/pay/decline/drop/expiry) is the core of the real E2E suite.

## P11 – Admin UI

### Why, for interviews

**The admin area is the only way data gets in (decision 10)**
- No environment has seed or demo data, local included: a fresh system holds only the bootstrap admin. Demo data in
  a database tends to leak into "real" environments, hides empty-state bugs, and makes tests depend on rows nobody
  remembers creating. Every test, smoke run and Playwright journey creates its own data through the API and deletes
  it again.
- That makes the empty state the *first* state every environment is in, so the admin home is a **first-run
  checklist** in dependency order: theatre → screen + seat layout → movie + poster → show. Each step needs the one
  before it (a show needs a screen with a layout and a movie). The steps are ticked from real counts
  (`GET /api/v1/admin/overview`), never from local flags, and each links to its form.
- Admin reads are **not cached**: after "Create theatre" the admin must see the tick at once, and admins are few.

**Lazy-loaded admin area (route-level code splitting)**
- Every `/admin/**` route uses React Router's `lazy: () => import(...)`, so each admin page is its own chunk, fetched
  the first time an admin opens it. Users never download admin code, and admins only download the pages they open.
- Recharts is imported by the analytics page only, so the 422 kB chart library lives in that chunk alone. The main
  chunk stayed at 658.8 kB (P10: 647 kB). The +12 kB is library code shared with the login page (react-hook-form and
  zod features the admin forms use), not admin pages: I checked the built file for admin-only strings.
- The route guard still runs first: lazy loading is about bytes, not security. A USER who opens `/admin` gets
  "Access denied"; the API refuses them anyway (gateway token check, then catalog's `hasRole('ADMIN')`).

**Seat-layout builder: aisles, gaps, categories**
- The API describes a screen as a grid (rows × cols, up to 26 × 50), **one category per row** (SILVER / GOLD /
  RECLINER), **aisle columns** (empty in every row) and **gap cells** (single empty cells). Rows are lettered by grid
  row (A = front), and seat numbers count real seats left to right, skipping aisles and gaps, so A1…A12 stay
  contiguous across an aisle.
- `layoutModel.ts` is a **pure TypeScript copy of catalog's `SeatLayoutBuilder`**, so the live preview is built by the
  same rules as the server. Its unit test uses the backend IT's own fixture, and the Playwright journey compared all
  27 preview cells with the layout the server stored: identical.
- `fromLayout()` rebuilds aisles, gaps and categories from a saved layout (the API returns only seats), with a
  round-trip test.
- **The preview reuses the P10 seat map** in a new read-only mode (labelled cells instead of buttons,
  `aria-readonly`). The editor itself is one Tab stop with arrow keys (up to 1,300 cells), and the size fields apply
  on blur/Enter: typing "12" over "10" must not shrink the grid to 1 column on the way and drop its aisles.

**Why the layout and the duration lock once shows exist**
- **Layout:** booking keys seats, holds and tickets by seat id (`A7`). Changing the layout under a show would orphan
  them, or give a sold seat id to a different chair. So catalog answers 409 `layout-locked` once the screen has any
  show, and the builder turns read-only with that reason. For a new layout, add a screen.
- **Duration:** each show stores its end time (start + duration), and the database's exclusion constraint prevents
  overlapping shows on that stored range. A new duration would make every existing end time wrong, so the duration is
  read-only with the reason, and a 409 `duration-locked` lands on the field.
- **Past shows count too:** they are history that bookings and analytics refer to.
- The UI knows a lock *before* the admin tries: `GET /api/v1/admin/shows?screenId=…&size=1` (and `movieId`) returns
  `totalElements`. The 409 is still handled, because a show can be added in another tab meanwhile.

**Posters: browser → S3/MinIO directly**
- **Three steps:**
  1. Catalog presigns a PUT for exactly the chosen content type (10 minutes).
  2. The browser PUTs the file **straight to object storage**.
  3. Catalog confirms: HEAD on the object to check its type, its size (≤ 5 MB) and that it belongs to this movie.
- **Why direct:** a 5 MB image never passes through the gateway (1 MB body limit) or a service's memory.
- **A plain XMLHttpRequest, not the app's axios instance:** its interceptors would add our `Authorization` and
  correlation headers, and storage neither wants our token nor accepts headers that were not signed. XHR also reports
  upload progress (`upload.onprogress`), which `fetch` cannot yet. The browser checks type, size and preview first, so
  most mistakes never cost a request.
- **CORS:** the PUT goes cross-origin, from `localhost:5173` to `localhost:9002`, with a non-simple `Content-Type`, so
  the browser sends a preflight. MinIO's CORS is server-wide (`MINIO_API_CORS_ALLOW_ORIGIN`), and its default was
  `*` *with* credentials: any website could make browsers talk to it. Compose now allows only the SPA's origins.
  Checked with curl (another origin gets no `Access-Control-Allow-Origin`) and in the browser journey (`PUT` 200,
  ACAO `http://localhost:5173`, no `Authorization` header). On AWS, the bucket gets the same rule (Terraform, P16).
- **Versioned poster URLs:** `posterUrl` is `/api/v1/movies/{id}/poster?v=<object id>`. The redirect to a presigned
  GET is browser-cached for 5 minutes, so without a new URL a replaced poster would keep showing. The redirect
  ignores `v`; the JSON shape is unchanged, so no cache-name bump (decision 9).
- **Delete after commit:** removing or replacing a poster deletes the old object in an `afterCommit` hook. If the
  transaction rolls back, the movie still points at an object that exists.

**IST scheduling: local time → UTC**
- The API stores `Instant`s (UTC). Admins type what the cinema means, a date and a time in IST, and the browser's
  own zone must not matter (the journey ran the browser in London).
- `zonedTime.ts` converts with `Intl` instead of a hard-coded +05:30, asking for the offset at the instant itself (two
  passes, which settles a DST change). That is correct for any `CINEMA_TIME_ZONE`.
- Tests pin the edge: 00:30 IST is 19:00 UTC **the day before**.
- The form shows the exact instant it will send and the end time, before saving.
- The admin show list filters by inclusive IST dates, which catalog turns into `[from 00:00, to + 1 day 00:00)` in
  the cinema zone, so a 00:30 IST show belongs to its IST date.

**The overlap 409 names the show in the way**
- A bare "times overlap" makes the admin hunt. The 409 now carries
  `conflictingShow {id, movieTitle, startTime, endTime}` from the same query that detected the overlap, and the UI
  says "Audi 1 already has Orbit Nine on Sun 6 Dec, 6:00 pm – 8:05 pm (IST)".
- When only the database's exclusion constraint caught the overlap (two schedulings racing), the service does not
  know which show won, so that problem stays plain. Honest beats a guessed answer.

**Occupancy for a date range, and `show_snapshots`**
- Revenue is bucketed by the day a booking was confirmed. Occupancy belongs to a show, so it is filtered by the
  show's *start* time.
- But booking only knew a show's start time from its bookings: a show with holds or seat-map views and no booking had
  none, and would vanish from a ranged query. V4 adds `show_snapshots(show_id, movie_title, start_time)`.
- **The upsert:** it runs wherever booking already gets `ShowSeatingInfo` from catalog (seat map, hold, checkout), so
  there is no extra call:
  ```sql
  INSERT … ON CONFLICT (show_id) DO UPDATE SET …
   WHERE show_snapshots.movie_title IS DISTINCT FROM EXCLUDED.movie_title
      OR show_snapshots.start_time  IS DISTINCT FROM EXCLUDED.start_time
  ```
  It writes only when something changed: no new row version per seat-map load (a test checks that `updated_at`
  stays the same).
- **A rescheduled show self-heals** the next time anyone opens its seat map; a test reschedules the show in the
  catalog stub and sees the range filter follow. Bookings keep their own immutable snapshot, because a ticket must
  show what was sold.
- **Best effort:** a failed snapshot write is logged and swallowed; analytics must never break a checkout.
- **Remaining staleness window, said out loud:** after a reschedule, occupancy shows the old time until the next
  seat-map load, plus up to `CATALOG_CACHE_TTL` (60 s) of booking's cached catalog answer. A show nobody opens again
  stays stale. The real fix is the stretch show-change event over Kafka.
- Without `from`/`to`, the endpoint keeps its "latest N" behaviour, so existing clients see no change.

**Cache invalidation after admin writes**
- Admin query keys live under `catalogKeys.all`, so one `invalidateQueries(['catalog'])` after any write refreshes the
  admin tables (active queries refetch now) and marks every public page stale (they refetch when shown). Show writes
  also invalidate `['booking']` (seat maps, holds).
- Coarse on purpose: writes are rare, and a missed key shows stale data, which is worse than a few refetches.
- A test proves it on the public side: load `/`, create a theatre in the admin area, go back to `/`, and the movies
  query (60 s `staleTime`) refetches instead of serving its cache.
- Server side, catalog evicts its Redis caches after commit, so that refetch sees the new data.

**Charts that stay accessible**
- One measure per chart, one series per chart. Bookings go in the tooltip and table instead of a second y-axis, because
  dual axes invite false comparisons. The brand colour was checked against the white surface (contrast 3:1+, inside
  the lightness band).
- Each chart is a `<figure>`: caption, a one-line summary for everyone ("₹1,550.00 from 2 confirmed bookings over 7
  days; best day …"), and a "Show data table" disclosure with a real `<table>`.
- Indian compact rupees on the axis (`₹1.5L`); exact `₹1,550.00` in text.

### Likely questions (short model answers)
1. **"Why lazy-load the admin area?"** Most visitors are users. Route-level `lazy()` keeps admin pages and the 422 kB
   chart library out of the bundle they download. Security still comes from the guard and the API, never from
   hiding code.
2. **"Why does the browser upload straight to S3 instead of through your API?"** It saves bandwidth and memory, and
   the 1 MB gateway limit stays. The presigned URL is short-lived and signed for one key and one Content-Type, and
   catalog verifies the object before using it. The cost is CORS on the bucket, restricted to our origin.
3. **"How do you stop a cached old poster after a replace?"** The URL carries the object id (`?v=`), so a new poster
   is a new URL. The old object is deleted only after the database commit.
4. **"An admin in London schedules a 7 pm show. What gets stored?"** 7 pm in the cinema's zone (IST), as a UTC
   instant: 13:30Z. The conversion asks `Intl` for the zone's offset at that instant; the browser's zone is never used.
5. **"Why can't the admin change a layout or a duration once shows exist?"** Bookings reference seat ids, and the
   no-overlap constraint uses each show's stored end time. Changing either would silently break sold tickets or the
   overlap guarantee. The UI shows the lock and its reason before the 409.
6. **"How does occupancy find a show's start time when nobody booked it?"** booking now keeps a snapshot of title and
   start time, upserted whenever it fetches the show from catalog, and written only when something changed.
   Reschedules heal on the next seat-map load. The known window is said out loud, and the proper fix is an event.

### Gotchas
- **MapStruct picks up any `String → String` method** in a mapper interface as a converter for every String field.
  A `posterVersion(String)` helper silently ran on `description`. Keep such helpers inline or outside the mapper.
- **Adding `JpaSpecificationExecutor`** made `verify(shows).delete(any())` ambiguous (`delete(T)` vs
  `delete(Specification)`). Use `any(Show.class)`.
- **jsdom's XHR enforces CORS**, like a browser. An MSW mock of the storage PUT needs `Access-Control-Allow-*`
  headers, or it looks like a network error. That is realistic, not a test nuisance.
- **user-event's `upload` honours `accept`**: a wrong-type file never reaches the page. Use `fireEvent.change` to
  test the page's own type check, and not in the same test as `user.upload` (it replaces `files` with a plain array).
- **React Compiler lint and RHF:** `watch()` cannot be memoized (`incompatible-library`); `useWatch` can.
- **A form whose schema depends on loaded data** (prices per layout category, "start in the future" on the server
  clock): the resolver builds the schema when it validates, from a ref, instead of the form being remounted.
- **Playwright `getByLabel('Genres')` is a case-insensitive substring match:** it also matched the "Selected genres"
  list. Use `exact: true`.
- **The analytics test file's first test timed out under load:** the lazy route compiles Recharts inside the first
  `findBy` wait. The test file now loads the module in `beforeAll`.

### Follow-ups
- **P12:** `MINIO_CORS_ALLOW_ORIGIN` must include the nginx origin. The CSP needs `connect-src` (the PUT) and
  `img-src` (the 302 target, plus `blob:` for the preview) to include the S3 public endpoint, and `S3_PUBLIC_ENDPOINT`
  must be set.
- **P14 / P16:** MinIO CORS Helm values; an S3 bucket CORS rule (`aws_s3_bucket_cors_configuration`) plus a
  lifecycle rule for unconfirmed uploads.
- **P18:** the P11 journey (admin builds everything → user books → analytics) from an empty system is the backbone of
  the real E2E suite.

## P12 – Containers

### Why, for interviews

**One Dockerfile, five images, layered jars**
- `docker/spring-service.Dockerfile` builds any Spring service; `MODULE` and `PORT` are build arguments. One recipe
  means a fix to the JVM flags, the healthcheck or the user is made once, not five times.
- **Build stage:** the Maven wrapper with `~/.m2` in a **BuildKit cache mount** (`id=seatlock-m2`,
  `sharing=locked`). The local repository survives every rebuild but is never part of a layer, so dependencies are
  downloaded once and never shipped. The POMs are copied before the sources: a code change cannot invalidate the
  layers above it. Tests are not run in the image build; CI runs them as their own stage.
- **Layered jar:** `java -Djarmode=tools -jar app.jar extract --layers --launcher` splits the jar into
  `dependencies` (≈100 MB, changes rarely), `spring-boot-loader`, `snapshot-dependencies` (our `common`) and
  `application` (≈1 MB, our classes), copied in that order. A code change rebuilds and pushes only the last layer.
- **Measured:**
  - Cold build of all six images: 150 s (1,156 downloads).
  - Warm build with no change: 2 s.
  - A one-line Java change: 8 s, **0 downloads**, and only `application` (layer 13 of 13) got a new digest.
- **Two details that make the digests stable:**
  1. The extracted files get the extraction time as mtime, so the layer stage resets every mtime to 1970 (`touch -d
     @0`); otherwise an unchanged dependency layer would get a new digest on every build.
  2. Every step after a changed one re-runs and gets a new digest (BuildKit even records the new mtime of the parent
     directory), so the rarely changing healthcheck script is copied *before* the app layers, and nothing comes after
     `application`.

**Non-root, read-only, small attack surface**
- The runtime runs as **numeric uid 10001** (Kubernetes' `runAsNonRoot` can only verify a numeric user); the app files
  stay owned by root, so the process cannot rewrite its own code. nginx is `nginx-unprivileged` (uid 101, port 8080); since P13 the official
  `nginx` image, made unprivileged in our own Dockerfile the same way (see P13).
- Compose: `no-new-privileges`, `cap_drop: [ALL]`, and **`read_only: true`** for the Java services, with only a 64 MB
  tmpfs `/tmp` (Tomcat's work directory, JVM perf data). It must be `exec`: Netty unpacks its native epoll library
  into `/tmp` and loads it from there. `touch /app/x` fails inside the container; this prepares Kubernetes'
  `readOnlyRootFilesystem` (P14).
- Only nginx is published, on `127.0.0.1:8088`; the services' ports stay inside the compose network.

**Healthchecks without curl**
- The Temurin JRE image has no curl or wget. Installing curl just for a healthcheck adds a package and its CVEs to
  every image, and a Java healthcheck would start a second JVM inside the memory limit every 15 s.
- `docker/healthcheck.sh` uses **bash's `/dev/tcp`**: open a TCP connection to `127.0.0.1:$SERVER_PORT`, send
  `GET /actuator/health/readiness HTTP/1.0`, exit 0 only on `HTTP/1.x 200`. The whole exchange runs under
  `timeout 2` (below the 3 s HEALTHCHECK timeout), so a hung socket cannot keep a check running.
- **Readiness, not liveness:** "healthy" means "can serve" (the database is reachable), and compose's
  `depends_on: condition: service_healthy` starts the gateway only after the services behind it are ready.
- `--start-interval=3s` (Engine 25+) checks every 3 s during the start period, so a service ready after 15 s shows as
  healthy at once; the whole stack is healthy about 30 s after `make app-up`.

**PID 1 and graceful shutdown**
- The entrypoint is `sh -c "exec java $JAVA_OPTS …JarLauncher"`. `exec` replaces the shell, so **java is PID 1** and
  receives Docker's SIGTERM itself. Spring's `server.shutdown=graceful` (20 s per phase) finishes in-flight requests;
  compose waits 30 s before SIGKILL (Docker's default 10 s would cut the graceful phase).
- Measured: `docker compose stop booking-service` → "Commencing graceful shutdown … complete", exit 143, 0.55 s, no
  stack trace.
- **Why `JAVA_OPTS` and not `JAVA_TOOL_OPTIONS`:** the JVM announces `JAVA_TOOL_OPTIONS` on stderr ("Picked up …"),
  which put one plain-text line at the top of an otherwise JSON log (`JDK_JAVA_OPTIONS` prints a similar NOTE).
  `JAVA_TOOL_OPTIONS` stays free for ad-hoc debugging.
- `--enable-native-access=ALL-UNNAMED`: JDK 24+ prints a 4-line warning when code on the classpath calls
  `System.loadLibrary` (JEP 472); Netty does, for epoll.

**nginx: one origin for the SPA, /api and /ws**
- The browser only ever talks to `http://localhost:8088`: nginx serves the built SPA and proxies `/api` and `/ws` to
  the gateway. Same origin means **no CORS**, and the HttpOnly refresh cookie (SameSite=Strict, decision 11) is a
  first-party cookie, exactly as behind Vite's dev proxy.
- **Proxy details that matter:**
  - `Host $http_host`, so the gateway sees the browser's origin and its WebSocket origin check passes.
  - `X-Forwarded-For` appended: the gateway trusts exactly one proxy (`TRUSTED_PROXIES=1`) and takes the client
    address from the last entry, so a client cannot spoof its IP by sending its own header.
  - `/ws` with `Upgrade`/`Connection` headers and a 3600 s read timeout (STOMP heart-beats every 10 s; nginx's
    default 60 s would cut quiet sockets).
  - `client_max_body_size 1m` (the gateway's limit) and a 30 s read timeout (above the gateway's 10 s, so the gateway
    answers the timeout with its own 504 problem).
- **Caching:** hashed assets are `public, max-age=31536000, immutable` (their names change with their content), but
  only on success: a 404 must never be cached for a year. `index.html` is `no-cache` (revalidated with a 304), so a
  deploy is visible at once. Deep links (`/movies/<id>`) fall back to `index.html`.
- **Never served:** `/internal/` and `/actuator` are 404 at nginx; otherwise the SPA fallback would answer them with
  index.html and a 200.
- **gzip for static files only:** API responses carry tokens next to data the client controls; compressing them
  would allow a BREACH-style attack. Note: `gzip_proxied` does not do this. It only concerns requests that arrive
  *through* another proxy; the setting that keeps proxied responses uncompressed is `gzip off` in the `/api` and
  `/ws` locations.
- **Dynamic upstream:** `server gateway:8080 resolve` with the container's DNS. A recreated gateway on a new IP
  (.12 → .14 in the test) was found within seconds, without restarting nginx. With the gateway down, nginx answers
  with its own `problem+json` 503, so the SPA still gets the error format it knows.

**A strict CSP, driven by config**
- `script-src 'self'; style-src 'self'` (no inline scripts, no eval, no CDNs), `img-src 'self' data: blob:
  <S3>`, `connect-src 'self' ws://<host> wss://<host> <S3>`, `object-src 'none'`, `base-uri 'self'`,
  `form-action 'self'`, `frame-ancestors 'none'`. Plus nosniff, X-Frame-Options, Referrer-Policy, Permissions-Policy
  and COOP.
- The S3 endpoint and the public host come only from `S3_PUBLIC_ENDPOINT` and `PUBLIC_HOST` through the image's
  envsubst template; no host is written in the nginx files (checked with grep). P14 (ingress host, `wss`) and P16
  (the real bucket) change values, not files. A missing variable stops the container at start-up instead of
  rendering a broken policy.
- nginx's `add_header` gotcha: a location that sets any header drops every header from outer levels, so the security
  headers are an included snippet in each static location.
- **Proof:** a headless journey through all the features in three browser contexts collects every
  `securitypolicyviolation` event: 0.

**The Zod CSP story**
- The first journey through nginx passed every functional step but reported 19 `script-src` violations for `eval`,
  from the main bundle, on every page load. Nothing was broken.
- Cause: Zod 4 checks once whether it may JIT-compile object schemas by calling `new Function("")` inside a try/catch.
  The CSP blocks it (correctly) and Zod falls back to its interpreter, but the browser still reports the blocked
  call. Zod's own source, at that probe, says to use `jitless` under a strict CSP.
- Fix: `z.config({ jitless: true })` in `src/lib/zodConfig.ts`, the **first import** of `main.tsx` (ES modules run in
  import order). A test asserts `jitless`, and another reads `main.tsx` as text and asserts the import order.
- **The policy was not loosened.** Adding `'unsafe-eval'` would have silenced the report and opened `eval` to any
  injected script; the right fix was to stop the app from asking for it.

**The SigV4 host problem (presigned URLs from inside Docker)**
- Catalog talks to MinIO as `minio:9000` (the compose network), but the browser must upload to and load posters from
  `localhost:9002`. A presigned URL signs the **Host header** (`X-Amz-SignedHeaders=content-type;host`), so a URL
  signed for `minio:9000` is unreachable for the browser, and the same URL sent to another host fails.
- Fix: two endpoints. The S3 client (HEAD, DELETE) uses `S3_ENDPOINT=http://minio:9000`; the presigner uses
  `S3_PUBLIC_ENDPOINT=http://localhost:9002`. Presigning is local HMAC signing with no network call, so the public
  host does not have to be reachable from inside the container.
- **Proved live:** the presigned PUT with `Host: minio:9000` → 403 `SignatureDoesNotMatch`; as the browser sends it
  → 200. `StorageConfigTest` pins it: presigned PUT and GET → public host, S3 client → internal host.
- Same shape as AWS: S3 is a separate origin, so MinIO's CORS allows the nginx origin and the CSP lists the endpoint.
- The poster 302 says `private, max-age=840`: the URL's 15 min minus a 1 min margin, so a cached redirect never
  points at an expired URL.

**The memory budget (16 GB laptop, ~5 GB free with Jenkins running)**
- Measured after a full journey (`docker stats`, heap figures from each service's own `/actuator/prometheus`):

  | Container | Limit | Measured RSS | Heap max | Heap used | Non-heap |
  |---|---|---|---|---|---|
  | gateway | 352m | 245 MB | 170 MB | 56 MB | 95 MB |
  | auth-service | 384m | 280 MB | 185 MB | 53 MB | 129 MB |
  | catalog-service | 512m | 393 MB | 247 MB | 83 MB | 178 MB |
  | booking-service | 576m | 393 MB | 278 MB | 64 MB | 181 MB |
  | notification-service | 352m | 261 MB | 170 MB | 57 MB | 107 MB |
  | web (nginx) | 64m | 17 MB | – | – | – |
  | **App total** | **2.24 GB** | **1.59 GB** | | | |
  | Infra (6 containers) | 2.11 GB | 0.94 GB | | | |
  | Jenkins | no limit | 0.45 GB | | | |

- **Heap is 50 %, not 60 %, of the limit.** Non-heap memory (metaspace about 145 MB in catalog and booking, code
  cache, thread stacks, direct buffers) is 95–181 MB. At 60 %, catalog's worst case was 297 MB heap + 183 MB + threads
  ≈ 520 MB against a 512 MB limit: a heap that grows under load would get the container OOM-killed, not the JVM a
  clean OutOfMemoryError. At 50 % it is ≈ 455 MB.
- **Two rules for each limit:** measured RSS × 1.25 (rounded up to 32 MB), and heap max + non-heap + threads must
  still fit. The second rule kept booking at 576m (55 threads: STOMP, schedulers, Kafka) and gateway and auth a step
  above their × 1.25 value.
- Small containers make the JVM pick **SerialGC** itself (the memory pools are "Eden / Tenured"): fine for a service
  this size, and the lowest overhead.
- No container swapped or was OOM-killed; the smoke test passed again on the final limits. `ExitOnOutOfMemoryError`
  plus `restart: unless-stopped` turns an OOM into a clean restart instead of a half-working JVM.

**Also in P12 (carry-forwards)**
- Every service problem now carries `correlationId`, and Spring MVC's own errors (404, 405, unreadable JSON) get a
  typed `urn:seatlock:problem:*` type by the same rule as the gateway (`ProblemTypes.slugForStatus` in common).
- `spring-boot-configuration-processor`: every `seatlock.*` property now has IDE metadata.
- MapStruct mappers use constructor injection.
- Catalog's Redis command timeout is 500 ms (was 2 s), with the breaker's slow-call threshold at 250 ms.

### Likely questions (short model answers)
1. **"Why layered jars instead of copying the fat jar?"** A fat jar is one layer: change one class and the whole
   ~100 MB is rebuilt, pushed and pulled. Split by how often things change, a code change touches only the ~1 MB
   `application` layer; I showed the other 12 digests unchanged after a one-line change.
2. **"How do you healthcheck a container that has no curl?"** Bash's `/dev/tcp` sends a minimal HTTP/1.0 request to
   the readiness endpoint under `timeout 2` and passes only on 200. No extra package, no second JVM.
3. **"Why put nginx in front of the SPA instead of serving it from a CDN on another domain?"** Same origin: no CORS,
   and the HttpOnly refresh cookie stays SameSite=Strict and first-party. nginx also gives one place for caching
   rules, security headers and the CSP.
4. **"Your presigned URL works from the API but the browser gets 403. Why?"** SigV4 signs the Host header. The service
   signed for its internal name (`minio:9000`), the browser sent another host. Sign for the public endpoint, call S3
   through the internal one; presigning needs no connection.
5. **"How did you choose the memory limits?"** I measured RSS and the JVM's heap/non-heap after a real journey, took
   RSS × 1.25, and checked that heap max + non-heap + threads still fits. That check moved the heap from 60 % to 50 %
   of the limit. Then smoke again, with no swap, OOM or restart.

### Gotchas
- **`docker images` shows ~600 MB per service** with the containerd image store: it adds the compressed (push/pull,
  ~180–210 MB) and unpacked (~425–460 MB) sizes. Use `docker image inspect -f '{{.Size}}'` for the compressed size.
- **Without `unzip`, the Maven wrapper switches to the `.tar.gz`**, whose checksum then fails against
  `distributionSha256Sum`. The build stage installs `unzip`.
- **`--progress=plain` + `-B` (not `-ntp`)**: `-ntp` hides "Downloading from" lines, which would make the
  zero-download proof meaningless.
- **nginx `add_header … always` on the immutable cache header** cached 404s for a year; only the security headers are
  `always`.
- **The envsubst snippet must not end in `.conf`:** the image renders templates into `conf.d/`, and every `*.conf`
  there is included at `http` level. It is `security-headers.inc`.
- **Readiness does not include Redis or Kafka** (P7 decision), so "healthy" means "can serve from the database". That
  is right: a Redis blip must not take every container out.
- **Build-cache cleanup:** BuildKit record IDs are easy to mix up. Preview with `docker buildx du --verbose
  --filter 'description~=seatlock-m2'`, then prune with that same filter; never a guessed ID, never a global prune
  (Jenkins shares the daemon).

### Follow-ups
- **P13:** Jenkins builds the 5 service images from `docker/spring-service.Dockerfile` with `--build-arg
  MODULE/PORT/GIT_SHA/VERSION` and the shared `seatlock-m2` cache id; the frontend image from `frontend/Dockerfile`.
  Tests run as pipeline stages, never in the image build.
- **P14:** `readOnlyRootFilesystem` (Java: `emptyDir` on `/tmp`; nginx: `emptyDir` on `/etc/nginx/conf.d`, `/tmp`,
  `/var/cache/nginx`); `PUBLIC_HOST` and `S3_PUBLIC_ENDPOINT` as Helm values; `TRUSTED_PROXIES` counted from the
  ingress.
- **P18:** the committed Playwright suite fails on any `securitypolicyviolation`, with the expected console noise
  (401 silent refresh, 404 missing layout) allow-listed explicitly.

## P13 – CI: Jenkins, SonarQube, Nexus, Dependency-Check, Trivy

### Why, for interviews

**The pipeline, in three phases on one executor**
- Declarative Jenkinsfile, short; every step lives in a **shared library** (`seatlock-jenkins-lib`, separate repo,
  pinned `@Library('seatlock-lib@v1.0.0')`). The Jenkinsfile says *what* runs *when*; the library says *how*.
- Phases: **A** [backend unit tests ∥ frontend (lint, format, typecheck, Vitest, build, `npm audit`)] → **B**
  integration tests alone (the heaviest, about 3 GB) → **C** [SonarQube backend + frontend, each followed by its own
  gate ∥ OWASP Dependency-Check] → publish Maven snapshots to Nexus → build 6 images → **Trivy** → push to Nexus.
  Only one Maven test run is ever active, so the peak stays at about 6 GiB of containers on a 16 GB laptop.
- **One executor is enough:** `agent any` holds one executor for the whole build; parallel branches are threads of
  the same build on the same node; each step runs its tool in a **pinned container** (`docker.image().inside`), so
  nothing asks for a second executor. Toolchains are pinned images, not things installed on the controller.
- Branch rules: main publishes (`:<sha>` + `:main-latest`), a tag `vX.Y.Z` publishes a release, every other branch
  builds, tests, analyses and scans but publishes nothing, with its own throwaway Sonar project (Community Edition has
  no branch analysis).
- Measured: a warm main build takes about 10 min. The cold caches cost 7 min (the first NVD download) and 9.5 min (the
  first Trivy DB download) once; afterwards those stages take about 20 s each.

**The shared library is code with tests**
- Each `vars/` step is small and wrapped in `ciStep`, which records stage times and the *first* failing stage (also
  inside parallel branches), so Slack and the build summary can name it.
- Pure helpers in `src/` (version rules, Sonar keys, image tags, report parsing, Slack text) are unit-tested with
  JUnit; the steps are tested with **JenkinsPipelineUnit** (mocked `sh`, `docker`, `env`): 31 tests, run by the
  library's own Jenkins job. A library change ships as a new tag; the app bumps the pin in a commit.

**Testcontainers inside a containerised CI**
- The Maven agent runs in a container that shares the host's Docker socket, so Testcontainers starts its Postgres,
  Redis, Kafka, MinIO and Mailpit as **sibling containers** on the host. `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal`
  (+ `--add-host host.docker.internal:host-gateway`) lets the agent reach their published ports.
- **Ryuk stays on:** it removes every container of the session when the test JVM's connection drops. Proven by
  aborting a build in the middle of its ITs: Postgres, Redis, MinIO and Ryuk were gone within 15 s.
- The trade-off, said out loud: whoever can run a pipeline here controls the Docker daemon (root on the laptop).
  Fine for a single-user laptop; a real setup uses ephemeral rootless agents.

**The gates, and each one proven to fail**
| Gate | Fails on | Proven by |
|---|---|---|
| Tests | any failing test | branch `ci/proof-test-fail`: stopped at "Backend unit tests" |
| SonarQube "SeatLock way" | overall Reliability/Security worse than A; new code: coverage < 80 %, duplication > 3 %, any new issue, unreviewed hotspots | branch `ci/proof-gate-fail`: a format-string bug (java:S2275) → reliability E → stopped at "Sonar backend" |
| OWASP Dependency-Check | CVSS ≥ 9 | 0 of 132 dependencies vulnerable today |
| Trivy | a CRITICAL with a fix available | stopped build #5 for real (nginx base image, below) |
- Never weakened: every finding was fixed or got a written, reviewed reason; nothing was turned off.

**What the gates found (the stories worth telling)**
- **JPA `final` methods lose updates through proxies** (Sonar java:S8947, a real bug): question 1.
- **CSRF off is safe for a stateless Bearer API** (java:S4502, reviewed and suppressed with a test as the reason):
  question 2.
- **A ReDoS-style regex** in the admin's genre field (typescript:S8786): question 3.
- **5 CRITICAL CVEs in the nginx base image**: Trivy stopped the build, the fix was moving to the official image:
  question 4.
- **Community Edition has no null-dereference rule:** my first gate proof used a null dereference (java:S2259) and the
  gate passed. That rule belongs to the commercial dataflow engine. The proof now uses java:S2275, which Community has.
  Lesson: a gate is only as strong as the rules it runs; prove it fails, don't assume.
- **A DNS hiccup became a cached "not found"** (build #2): question 5.
- **The pipeline's own bugs, found by reading logs:** Sonar analysed without the reactor module's types; a
  Dependency-Check report built from a half-downloaded NVD looked like "0 vulnerabilities"; the frontend gate could
  have checked the backend's analysis (two `report-task.txt`); Failsafe 3.6 ignores `-DskipTests`, so publishing
  re-ran every IT. Each is fixed and tested in the library.

### Likely questions (short model answers)
1. **"Sonar said 'remove final from this JPA entity method'. Isn't `final` safer?"** Not on an entity. A LAZY
   association makes Hibernate return a proxy: a generated subclass that loads the row on first use and forwards each
   call by overriding the method. A `final` method can't be overridden, so the call ran on the proxy's own empty
   fields, the real entity was never changed, and the update vanished without an error. And once a proxy exists,
   `find()` returns that same proxy, so "I loaded it by id" doesn't protect you. I wrote an IT that reaches
   `Theatre`, `Movie` and `Show` through a proxy; it failed on the old code (old values read back) and passes now.
   The `final` was there so the constructor wouldn't call an overridable method; the constructor now calls a private
   `apply(...)` instead, so both rules hold.
   - *Follow-up: "Why didn't any test catch it?"* Every test loaded the entity by id before any proxy for it existed,
     which is also what the services do today. The bug needed one more lazy read earlier in the same transaction.
2. **"You disabled CSRF protection in Spring Security. Why is that OK?"** CSRF works by making the victim's browser
   send a credential it attaches by itself, a cookie, on a request another site started. My APIs are stateless:
   `SessionCreationPolicy.STATELESS`, and the only credential is the `Authorization: Bearer` header, which a browser
   never adds on its own. A test per service proves it: an authenticated request gets no `Set-Cookie` (no
   JSESSIONID), and a request with only a session cookie is 401. I also checked that the test fails if someone
   switches the policy to `IF_REQUIRED` or `ALWAYS`. The one real cookie, the refresh token, is `SameSite=Strict` and
   is only read together with a custom header (`X-Auth-Client: web`), which a cross-site form can't send and a
   cross-site fetch can't send without passing CORS. So the Sonar finding is a reviewed "safe", suppressed per method
   with that reason in code, not turned off globally.
   - *Follow-up: "Why suppress in code instead of marking it in the Sonar UI?"* Community Edition has no branch
     analysis, so each branch gets its own Sonar project; a UI resolution would exist only on main, and every branch
     would fail the gate again. A suppression in code travels with the code and goes through review.
3. **"What's a ReDoS, and did you have one?"** A regular expression whose backtracking makes the running time grow
   faster than the input, so a crafted string ties up a CPU. Sonar flagged `/,+$/`, which stripped trailing commas
   from a typed genre. On a long run of commas that is not at the end, the engine starts a match at every comma and
   runs to the end each time: quadratic. I measured it: 10k, 20k, 40k commas took 28, 106, 433 ms. It ran only in
   the admin's own browser, so the worst case was freezing your own tab, but the fix was cheap: a one-pass loop from
   the end, a `maxLength` on the field, and a test that 100,000 commas finish at once. The real limit stays on the
   server: `@Size` on the genre list and on each genre, now pinned by an IT that expects 400.
   - *Follow-up: "Why not just set maxLength?"* Defence in depth: the browser limit is a convenience for honest
     users, the server limit is the one that counts, and a linear algorithm doesn't depend on either.
4. **"Has your vulnerability gate ever stopped a build?"** Yes, on purpose. Trivy fails the build only on a CRITICAL
   that has a fix available. Build #5 stopped at the frontend image: 5 CRITICAL in the base,
   `nginx-unprivileged:1.30.6` (brotli, and four nginx use-after-free/HTTP/2 bugs), because that image hadn't been
   rebuilt for seven weeks. Nothing was pushed. The official `nginx:1.30.8` had the fixes, so I moved to it, pinned by
   tag and digest, and made it unprivileged in our own Dockerfile (uid 101, port 8080, pid and temp files in `/tmp`).
   Before committing I checked the SPA fallback, the WebSocket upgrade (101), the API proxy, the CSP from env, gzip,
   the 404s, uid 101 for every process and zero capabilities.
   - *Follow-up: "Why not just ignore the nginx CVEs? You don't use the mail proxy or HTTP/2."* Because a fixed image
     existed. An ignore would leave the vulnerable binary in the image, and the reasoning breaks silently the day
     someone enables HTTP/2. Ignores are for findings without a fix, each with a written reason.
   - *Follow-up: "Why pin by digest as well?"* A tag can be re-pushed; a digest can't. After the Trivy supply-chain
     incident in March 2026 I pin what I build on by content, and bumps are deliberate commits.
5. **"Build #2 failed with 'artifact not found', but the artifact exists. What happened?"** Maven asked Nexus for a
   jar Nexus hadn't cached yet; Nexus's DNS lookup of Maven Central failed for a moment ("Try again", a transient
   resolver error on a Wi-Fi hotspot), so Nexus answered **404**, and Maven cached that miss for a day. Three layers,
   each for a different failure: `-U` makes Maven ask again on the next build; Maven's HTTP retries (5, and 502/504
   too) cover transient errors between Maven and Nexus but **never a 404**, which is a final answer; and the cause
   was fixed in Nexus itself with two public resolvers. I chose that over shortening Nexus's "not found cache", which
   only makes a wrong answer live shorter.
6. **"Why a shared library instead of a long Jenkinsfile?"** Testability and reuse. Pipeline logic in a Jenkinsfile can
   only be tested by running it; library steps run under JenkinsPipelineUnit in seconds, and pure helpers under plain
   JUnit. The app pins a tag, so a library change is a deliberate, reviewable bump, never a surprise on main.
7. **"How do you run parallel stages with a single executor?"** Parallel branches of one build are threads on the node
   the build already holds; they need no executor of their own. What would deadlock is a `node {}` block or a stage
   `agent`, which asks for a second executor. So: one top-level `agent any`, tools in containers via
   `docker.image().inside`, and the heavy Maven test runs kept sequential so memory stays bounded.
8. **"Why does Dependency-Check sometimes take 7 minutes?"** Only the first run: it downloads the whole NVD (~440,000
   CVEs) with an API key; later runs fetch the changes in ~20 s. The NVD API is flaky (build #3 died at 86 % on a
   Cloudflare 522, which its client doesn't retry, and a failed update keeps no progress), so CI updates in a separate
   step with three attempts, then analyses with updates off: never a report from a half-filled database.
9. **"What's the difference between Sonar, Dependency-Check and Trivy? Isn't that redundant?"** Different targets.
   Sonar reads **our source code** (bugs, vulnerabilities, smells, coverage, duplication). Dependency-Check matches
   **our Maven dependencies** against the NVD. Trivy scans the **built images**: the OS packages and the base image,
   which neither of the others sees; build #5's nginx CVEs were found only by Trivy. `npm audit` covers the frontend's
   npm dependencies, which end up inside the static bundle where Trivy can't see them.

### Gotchas
- **The Jenkins Sonar plugin finds the analysis to gate by searching the workspace for `report-task.txt` and takes the
  first one.** With the backend's and frontend's files both present, the frontend gate could check the backend's
  analysis. Delete the other file before analysing; log the project key and task id the gate checks.
- **`sonar` as a lone Maven goal cannot resolve reactor modules** ("could not be resolved at this point of the
  build"): run `compile sonar:sonar` in one call, or the analysis loses those types.
- **An explicitly set `sonar.coverage.jacoco.xmlReportPaths` is inherited by the aggregator POM**, which has no report:
  an analysis warning on every run. The default path is already ours; leave it unset.
- **Failsafe 3.6.x ignores `-DskipTests`** (its docs: use `-DskipITs`). `deploy -DskipTests` re-ran every IT.
- **Sonar issues resolved in the UI exist only in that project.** On Community each branch is its own project, so a
  UI "false positive" fails every branch again; a reasoned `@SuppressWarnings("java:Sxxxx")` travels with the code.
- **`curl` treats `[...]` in URLs as a glob**: Jenkins' `?tree=builds[number]` needs `curl -g`, or it fails silently.
- **Never a global `docker system prune` / `buildx prune`** on a daemon Jenkins shares: filter by type and age. With
  the containerd image store most cache is shared with images and is only freed by removing images.

### Follow-ups
- **P14:** gitops bump stage (image tag in `seatlock-gitops`, main only) + manual prod approval (`input` inside a
  `timeout`); the `seatlock-pull` user as `imagePullSecret`; make `localhost:8092` reachable from minikube; a regular
  base-image bump check (Renovate/Dependabot-style).
- **P16:** push the same tags to ECR (a second `dockerPush` call with another registry).

## P14 – Kubernetes: Helm, ArgoCD, GitOps

### Why, for interviews

**GitOps in one sentence: git is the only way to change what runs**
- Two repositories: the app (code, Jenkinsfile) and `seatlock-gitops` (a Helm chart + per-environment values +
  ArgoCD manifests). ArgoCD watches `seatlock-gitops` and makes the cluster match it (auto-sync, **prune**: removed
  from git = removed from the cluster, **self-heal**: changed by hand = changed back).
- **The deploy is a commit.** A green `main` build pushes its images to Nexus, then its "Deploy dev (gitops)" stage
  clones `seatlock-gitops`, sets `global.image.tag` to the commit sha with yq and pushes `chore(dev): seatlock <sha>`.
  ArgoCD notices within its 3-minute poll and rolls the pods. **Rollback = `git revert`** of that commit: proven,
  all six pods back on the old sha in 30 s once ArgoCD saw the revert (Kubernetes even reused the old ReplicaSets).
- Why a sha, never `main-latest`: a moving tag makes git lie (same text, different image) and makes `IfNotPresent`
  serve stale images; a sha names exactly one image, so the git history *is* the deploy history.
- **App of apps:** I apply one Application by hand (`seatlock-root`); it syncs every Application in `argocd/apps/`.
  Adding monitoring in P15 is a file in git, not a `kubectl apply`.
- **The CI credential is least-privilege:** a fine-grained token for `seatlock-gitops` only, handed to git through a
  `GIT_ASKPASS` script that reads it from the environment (never in a URL, `.git/config` or the log). The token that
  can change what runs cannot touch the app repos, and the checkout token every build uses cannot deploy.
- The bump retries a push rejected because main moved on (fetch, reset, re-apply; 3 attempts); any other push error
  fails at once. It refuses to *create* the key (a typo would write a key the chart ignores). yq dropped the blank
  lines of the file in the first bump: the file now lives in yq's layout, so every bump is a 1-line diff.

**The prod approval that doesn't block the build server**
- An `input` step waits for a human. With `agent any` at the top of the Jenkinsfile it would hold the only executor
  for up to 15 minutes. So: top-level `agent none`; stage **CI** (`agent any`) holds the executor and its `post`
  block reports to Slack at once; stage **Prod approval** has `agent none`, so the build log shows the node released
  before `input` starts.
- `input` inside `timeout(15 min)`, only the admin may answer. **Approved, rejected or no answer: all recorded**
  (build description, env var, Slack) **and the build stays green**: dev was deployed; prod was simply not approved.
  Only aborting the whole build ends ABORTED. Until P16 there is no prod, so the step deploys nothing and says so.
- Proven in three builds: #10 approved, #11 rejected, #12 nobody answered, timed out after 15 min, and while it
  waited, the `seatlock-gitops` job **built on the single executor**: the waiting approval held none.

**The chart, designed for interviews and for P16**
- One value per fact: `publicUrl` drives the ingress host, the CSP's `wss://` and the refresh cookie's `Secure`;
  `s3.publicEndpoint` drives presigning, the CSP and the S3 ingress; `allowedOrigins` drives gateway CORS, the
  WebSocket origin check and MinIO's CORS. A host typo can't make them disagree.
- Infra behind `infra.enabled` (+ one switch each) and endpoints in values: on AWS a managed service replaces a
  component without touching templates. Infra is sync wave −1, apps wave 0, so Kafka is healthy before booking and
  notification create their topics (no topic Job: the services already declare them, `.DLT` included).
- The MinIO bucket is created by a PostSync hook that signs its S3 calls with `curl --aws-sigv4` (25 MB) instead of
  the AWS CLI image (673 MB): disk was the tightest resource.
- `helm lint --strict` + `helm template | kubeconform -strict` for five values combinations + the ArgoCD manifests,
  against Kubernetes 1.37 schemas and the CRD catalog pinned to a commit: 242 resources, in Jenkins for every branch.

**securityContext: what each line buys**
- `runAsNonRoot` + numeric uid (10001 / 101): the kubelet can verify it before starting the container.
- `readOnlyRootFilesystem`: a compromised process can't drop tools or rewrite the app; the places that must be
  written are emptyDirs (Java `/tmp` in memory: Tomcat, JVM perf data, Netty's native library; nginx's rendered
  config, temp and cache dirs).
- `capabilities.drop: [ALL]` + `allowPrivilegeEscalation: false` + seccomp `RuntimeDefault`: no capabilities even
  for setuid binaries, a syscall filter. Checked in the pod: CapEff 0, NoNewPrivs 1, Seccomp 2, `touch /x` fails.
- `automountServiceAccountToken: false`: none of the apps calls the Kubernetes API, so a stolen pod has no API
  credentials. `enableServiceLinks: false`: no `<SVC>_PORT` variables (Kafka's image turns every `KAFKA_*` variable
  into config: `KAFKA_PORT=tcp://…` would break it).
- The one exception, documented: Kafka's start script writes its config into `/opt/kafka/config` next to files it
  reads, so its root filesystem stays writable (still non-root, no capabilities).

**NetworkPolicies: default deny, then the real flows**
- One policy denies all ingress *and* egress for every pod of the release; one allows DNS; then each real flow
  (client → server:port) is written once in a list and rendered twice: as egress on the client and ingress on the
  server, because with default deny both directions need a rule. Optional entries for Prometheus (P15), a load-test
  namespace and catalog → S3:443 on AWS.
- Off on minikube: its CNI (kindnet) doesn't enforce NetworkPolicy, so turning them on would only *look* secure.
  On in `values-aws.yaml`: k3s enforces them; the live proof (a denied curl) is a P16 item.

**Secrets: honest about what they are**
- The chart never contains a secret; it names Secrets that a script creates from `.env` (values through stdin, never
  on a command line). A Kubernetes Secret is base64, not encryption, and minikube doesn't encrypt etcd: fine for
  throwaway local values only. P16: encryption at rest on k3s; P17: External Secrets from SSM Parameter Store, with
  the same Secret names so the chart doesn't change.

**HTTPS on a laptop: TLS, SigV4 and the cookie**
- mkcert creates a local CA, trusted by the system and Chrome (`mkcert -install`), and one certificate for
  `seatlock.local`, `s3.`, `argocd.`, `mail.`; TLS ends at the ingress. Trade-off: that CA key could sign any name for
  this laptop's browsers, so it never leaves the machine.
- **SigV4 signs the Host header.** catalog talks to MinIO at `http://minio:9000` but presigns upload URLs for
  `https://s3.seatlock.local`, the host the browser uses; the ingress passes Host unchanged, so MinIO verifies the
  signature. Signed for the internal name, the browser couldn't even resolve it; sent to the public name, the
  signature wouldn't match.
- With https the refresh cookie gets `Secure` (derived from `publicUrl`), keeping `HttpOnly`, `SameSite=Strict`,
  `Path=/api/v1/auth`. The CSP allows exactly `wss://seatlock.local` and `https://s3.seatlock.local`. Measured: 0 CSP
  violations in the full journey.
- `TRUSTED_PROXIES=1` now means "the ingress": a client that sends 14 different fake `X-Forwarded-For` headers still
  lands in one rate-limit bucket (10 × 401, then 429).

**HPA + two replicas, and the proof**
- booking scales 1–2 on CPU (requests set, so "70 %" means 70 % of 250m); the Deployment has no `replicas` field, or
  ArgoCD and the HPA would fight. A PDB with `maxUnavailable: 1` (not `minAvailable: 1`, which blocks every drain
  with one replica).
- Two replicas are safe by design: the hold sweeper relies on `@Version` (one replica wins), the outbox relay on
  `FOR UPDATE SKIP LOCKED`, the STOMP fan-out on Redis pub/sub.
- Proof: in-cluster k6 drove booking to 225 % of its CPU request → 2 replicas; then **100 different users held the
  same seat at the same moment on fresh connections: exactly 1 × 201 and 99 × 409**; the per-pod counters showed
  both pods answered (47 + 52 conflicts); the database held one active hold. The load ran in the cluster on purpose:
  through the ingress, every request comes from one IP and the gateway's per-IP rate limit would cap it.

**Registry access: the trade-off**
- Nexus' Docker port is bound to 127.0.0.1, which the minikube node (a container) can't reach. I joined the Nexus
  container to the `minikube` Docker network with the alias `nexus` and allowed plain HTTP for exactly
  `nexus:8092` (`--insecure-registry`, a containerd `hosts.toml`). Nothing is published to the LAN; the cost is that
  the node and pods can reach all of Nexus' ports (authenticated) over a host-only bridge. Rejected: publishing
  192.168.49.1:8092 from the dev-tools compose, which fails whenever the minikube network doesn't exist.

**ingress-nginx is retired: why it's still here**
- Upstream archived it in March 2026 (no more security fixes); minikube still ships it as its default ingress addon.
  I kept it for the local cluster (host-only network) because the chart takes `className` and annotations from
  values; k3s on AWS (P16) ships Traefik, so the production path never depends on it. Saying this out loud beats an
  interviewer finding it.

**Renovate, but no pipeline storm**
- Renovate opens weekly, grouped PRs for base images (tag + digest, including `FROM ${ARG}` defaults via a regex
  manager), the CI tool images, the ArgoCD chart, Maven and npm, never automerged. Jenkins discovers `renovate/*`
  branches but never builds them automatically (a build strategy): a person starts the run before merging. Trivy is
  the real test of a base-image bump.

### Likely questions (short model answers)
1. **"Why GitOps instead of `helm upgrade` from Jenkins?"** Then the cluster's state lives in a pipeline log, Jenkins
   needs cluster credentials, and drift goes unnoticed. With GitOps the desired state is a reviewed commit, the
   cluster pulls it (CI never holds cluster credentials), drift is corrected automatically, and rollback is
   `git revert`. I proved each: a deploy, a revert, and a hand edit reverted in a second.
2. **"You edited the Deployment by hand and ArgoCD didn't revert it. Is self-heal broken?"** No. ArgoCD's diff is
   three-way, like `kubectl apply`: it reverts fields that git manages (my changed replica count and image were back
   in a second) but an extra env var that git never declared isn't drift by its rules. If you need "nothing but git",
   you replace (`Replace=true`) or lock the namespace down with RBAC/admission policy, so people can't edit at all.
3. **"How does your manual approval avoid blocking the build server?"** `input` runs in a stage with `agent none`, so
   it holds no executor; it's wrapped in `timeout`. While build #12 waited, another job ran on our single executor.
   A timeout or rejection is recorded, not a failure: dev is deployed, prod simply wasn't approved.
4. **"What does `readOnlyRootFilesystem` break, and how did you handle it?"** Anything that writes outside volumes:
   Tomcat's work dir, the JVM's perf data, Netty unpacking its native library (needs exec on `/tmp`), nginx's
   envsubst config and temp files. Each got an emptyDir; Kafka, which writes config next to its shipped files, is the
   one documented exception. Verified with `touch /x` in each pod.
5. **"Your HPA made ArgoCD report Degraded on every rollout. Why, and what did you do?"** A new pod has no CPU sample
   for a minute or two, so the HPA reports "unable to compute replicas", and ArgoCD's built-in check calls that
   Degraded: the first sync on a fresh cluster even failed and retried. I added a Lua health override: "no metrics
   yet" is Progressing; any other scaling failure stays Degraded, so real problems still show. Tested offline with
   `argocd admin settings resource-overrides health`, then on the next rollout: Progressing → Healthy, sync on the
   first attempt. The trade-off: a metrics-server that never comes back would look "Progressing" forever, so P15
   alerts on it.

### Gotchas
- **nginx's `resolver` ignores resolv.conf's search domains:** `gateway:8080` works in Docker, not in Kubernetes;
  use the Service's full name.
- **Service links:** Kubernetes injects `<SVC>_PORT=tcp://…` for every Service; the `apache/kafka` image turns every
  `KAFKA_*` variable into config. `enableServiceLinks: false`.
- **A running build's `build.xml` already has a provisional `<result>`**: wait for `Finished:` in the log.
- **`kubectl apply` without `-n` in a script** sends the object to the context's namespace (my first k6 Job sat in
  `default` without its ConfigMap).
- **Playwright's `getByLabel` is a substring match:** "Movie" also matches "Find a movie". Use `exact: true`.
- **`context.cookies(url)` filters by path:** a cookie with `Path=/api/v1/auth` is missing from `cookies('/')`.
- **An Anaconda `curl` brings its own CA list:** mkcert's CA in the system store doesn't help it.
- **ArgoCD 3.x doesn't store per-resource health in the Application** (it's in its cache): read the controller log
  or the CLI, not `.status.resources[].health`.
- **A job created by JCasC during Jenkins' start can lose its first build and its scan trigger**; one restart fixes
  it.
- **yq rewrites a whole file** (blank lines go): keep files CI edits in yq's layout.

### Follow-ups
- **P15:** kube-prometheus-stack as an ArgoCD app; `serviceMonitor.enabled=true`; alerts (HPA without metrics for
  long, replicas at max, restarts, the Redis breaker); memory for it on a 6 GB node.
- **P16:** Traefik equivalents of the ingress annotations and an HSTS decision; ECR pull access from the instance
  role and "approved" → bump `values-aws.yaml`; the NetworkPolicy proof on k3s; encryption at rest.
- **P17:** External Secrets instead of `k8s-secrets.sh`, same Secret names.

## P15 – Observability: metrics, dashboards, alerts, logs

### Why, for interviews

**The stack, and why each piece**
- **kube-prometheus-stack** (Prometheus Operator, Prometheus, Alertmanager, Grafana, kube-state-metrics,
  node-exporter), **Loki** for logs, **Alloy** to ship them (Promtail is deprecated). Every piece is an ArgoCD app with
  its chart version pinned and its values in `seatlock-gitops/monitoring/`: monitoring is deployed exactly like the
  app, by commit.
- SeatLock's own monitoring config lives in **the app's chart**, next to the code it observes: two ServiceMonitors
  (the five services' `/actuator/prometheus`, the three exporters), one PrometheusRule (23 alerts) and six dashboards
  as JSON → ConfigMaps that Grafana's sidecar loads. A team that changes a metric changes its alert in the same repo.
- Exporters for what doesn't speak Prometheus: PostgreSQL (as a read-only `pg_monitor` role, never the owner),
  Redis (its own Deployment, so `redis_up=0` is reported while Redis is down) and Kafka (consumer lag from the
  broker's side, visible even while the consumer is down).

**Metrics design: RED for services, USE for resources, business metrics for the domain**
- **RED** per service: rate and errors from `http_server_requests_seconds_count`, duration as **p95 from histogram
  buckets**. Without buckets a Micrometer timer exports only count/sum/max: an average, never a percentile. I added
  **nine fixed SLO buckets** (25 ms … 10 s) in one shared file for every service: not Micrometer's ~70 default
  buckets, and each bucket is a threshold I would actually report on. Server-side histograms, unlike client-side
  percentiles, aggregate across replicas.
- **USE** for resources: JVM heap/GC/threads, Hikari's waiting threads, container memory against its limit, Redis
  memory against maxmemory, the host disk.
- **Business:** holds created / 409 conflicts / expired, bookings by status, checkout p95 per outcome, outbox age,
  dead letters, WebSocket sessions, rate-limit decisions. Three were new in P15: the latency buckets, the outbox's
  **oldest pending age** (a count can't tell "busy" from "stuck"; an age can), and
  `seatlock_gateway_rate_limit_total{policy, outcome=allowed|rejected|fail_open}`. Before it, "Redis is down, so
  login brute-force limiting is OFF" (fail-open) was counted nowhere.
- **Cardinality rule:** labels only from closed sets (status, outcome, policy, topic, route template). Never a user,
  seat, show or hold id, and never the raw URL path: `uri` is the route template (`/api/v1/shows/{showId}/holds`).
  Result: 8.2k series for all of SeatLock, 45k for the whole cluster, about 1,000 samples/s, and 35 MB of TSDB after
  the full verification run.

**Alert design: symptoms, a runbook for each, and tests**
- 23 alerts in four groups: availability (service down or missing, Redis down, breaker not closed, rate limiter
  failing open), RED (5xx ratio, p95 per service and per gateway route, checkout p95), messaging (outbox age, dead
  letters, consumer lag, refunds) and Kubernetes (restarts, OOMKilled, HPA at max or blind, disk, PVC).
- Each has `severity` (critical = users affected now, warning = within the hour), a summary and description with the
  numbers, and a **`runbook_url`** to `docs/runbooks.md#<alert>`: meaning, first commands, causes, fix, when it
  resolves. The Slack message links to it.
- Thought-through details:
  - `for:` durations so one bad scrape doesn't page;
  - a **minimum-traffic guard** on the 5xx ratio (1 error of 1 request is 100 %);
  - `absent()` for "the service has no target at all", because `up == 0` can't fire when the target disappears;
  - the breaker alert is **"not closed for 1 min"**: while Redis is down the breaker cycles open → half-open (10 s) →
    open, and an alert on `state="open"` would keep resetting its timer;
  - inhibitions: critical silences warning, and RedisDown silences RateLimiterFailOpen. RedisDown deliberately does
    **not** silence the breaker alerts, which say which services run on their fallback.
- **Alerts are code, so they get unit tests:** `promtool test rules` feeds synthetic series and asserts the exact
  firing labels and Slack text, plus the quiet cases (low traffic, a closed breaker, an old OOM kill). CI also runs
  `promtool check rules` and `amtool check-config`, with Prometheus and Alertmanager at the versions the chart
  deploys. The operator's validating webhook is switched off (cert Jobs + caBundle drift fight ArgoCD); CI validates
  instead.

**The alert that could never fire (F16): why drills matter**
- HostDiskLow selected `node_filesystem_avail_bytes{mountpoint="/"}`. The promtool test passed, because I fed it
  invented series with that label. On minikube the node's root is overlayfs, which node-exporter doesn't report: no
  series, no alert, ever, and nothing looked wrong. I found it by looking at what node-exporter really emitted
  (7 bind mounts of the same disk, none of them `/`). Fixed to one series per real device, with a test that uses the
  **real** label set.
- Lesson: a test proves the logic, not the input. So every alert I could trigger safely was proven **live**.

**The drills: proof, not hope**
- A maintenance mode first: ArgoCD's self-heal would scale Redis back within a second, so `make argocd-pause`
  switches self-heal off (root app first, because it manages the dev app) and leaves a reason annotation, and
  `make status` prints a red PAUSED line. Each drill script installs a trap on EXIT/ERR/INT/TERM that always restores
  the component and resumes self-heal. Resume re-applies the root app, explicitly removes the annotations (a
  three-way merge would keep them) and fails on any out-of-sync resource.
- Results:
  - **Redis → 0:** RedisDown and RedisCircuitBreakerOpen fired in about 2 min and resolved 1 min after Redis came
    back. The new metric counted **104 requests that went through with no rate-limit check** during the outage.
  - **catalog → 0:** SeatlockServiceMissing fired after its 2-minute `for:` and resolved 15 s after the pod was back.
  - **Mailpit → 0, then a booking:** the two emails failed every retry, went to the `.DLT` topics, and
    NotificationDeadLetters fired, then resolved when they left its 10-minute window.
  - Every step was measured, not eyeballed: Prometheus' alert state and Alertmanager's own Slack counters (16 sent,
    0 failed).

**Logs: correlationId across services, without exploding Loki**
- The services already log one JSON object per line with `correlationId` (gateway → services → Kafka header →
  notification's MDC). Alloy parses it. Loki indexes **labels only**, so labels are the few bounded dimensions
  (namespace, app, container, pod, level), and `correlationId`/`logger` are **structured metadata**: stored with the
  line, filterable (`| correlationId="…"`), never in the index. One stream per request id would kill Loki.
- In the verification, one browser checkout's id showed, in order: booking (checkout started, payment approved,
  booking confirmed), the gateway's access log, then notification's "Sent CONFIRMED email", across Kafka. A Grafana
  dashboard takes the id the app's error toast shows as "Ref".
- Alloy reads logs through the Kubernetes API, not `/var/log/pods`: the kubelet writes those files root-only, so the
  usual DaemonSet needs root and a hostPath. Mine runs non-root, read-only, with no capabilities, as one Deployment,
  and RBAC limited to `pods/log` in two namespaces. The chart's default ClusterRole could read **every Secret in the
  cluster**.

**Security found by looking (F21)**
- Grafana serves its own `/metrics` on the UI port, so through the public Ingress anyone could read
  `grafana_build_info{version="13.3.2"}`: a CVE shopping list. Now basic auth from a Secret, and Prometheus scrapes
  with the same Secret. Proven: 401 without credentials, 401 with wrong ones, 200 with the right ones, still 22/22
  targets.
- Prometheus and Alertmanager have no Ingress at all (they have no authentication); port-forward only. Grafana: login
  only from a Secret; anonymous access, sign-up and org creation off (sign-up answers 401); secure cookie.

**Memory and the OOMKills, stated honestly (F15, F22)**
- Budget: a 7 GiB minikube node (raised live from 6 with `docker update`, no recreate) that already ran SeatLock
  (~3.7 GiB). One replica each, Prometheus 2 days / 1.5 GB, Loki 48 h without its memcached caches, gateway or
  canary, Alloy as one small Deployment, the control-plane and API-server scrapes off with reasons. Measured: the
  monitoring namespace uses **~950 MiB**, the node 5.1 GiB, and its own OOM count stayed **0**.
- But two containers were OOMKilled on the way. **Grafana's sidecars** (96 Mi limit): steady at 20 Mi, but their
  first LIST of every dashboard ConfigMap in the cluster peaked far higher (fixed: 256 Mi). The **ArgoCD
  application controller** (P14's 512 Mi): 6 kills while diffing kube-prometheus-stack's huge CRDs (server-side
  apply), fixed with 1 Gi; it peaked at 342 MiB in a forced re-sync of everything. The lesson: limits sized for
  steady state fail at startup and on big diffs. Measure the peaks, not the averages.
- The host: SonarQube stopped while monitoring ran (CI builds only), MemAvailable never below 2.1 GB, and disk was
  the tightest resource (8.4 GB free at the low point, against an 8 GB stop rule).

**Why no tracing (yet)**
- The P15 brief didn't ask for it, and it didn't fit the budget: Tempo plus an OpenTelemetry agent in five JVMs is
  ~0.5–0.8 GiB more on a node with ~1.9 GiB free. correlationId plus Loki answers "what happened to this request,
  across services" (logs, not timings per hop). The next step is Micrometer Tracing → OTLP → Tempo, with the trace
  id in the logs and exemplars on the latency histograms.

**Smaller findings that make good stories**
- **F14:** a quality gate "hung" for 10 min, build ABORTED. SonarQube had refused the webhook to Jenkins: its
  allow-list said 172.21/16, while recreating the devtools network had given it 172.20/16. Fixed by pinning the
  subnet in compose and a check in `make status` that compares the two.
- **F17:** node-exporter crash-looped after my fix. The chart already passes the flag I added, and node-exporter
  refuses a repeated flag. PodRestarting and TargetDown fired: the monitoring caught its own misconfiguration.
- **F18:** kafka-exporter reports `-1` for partitions the group never committed on: a sentinel, not lag. The
  dashboard showed "lag −4", and worse, `sum by topic` would hide real lag (101 + (−1) + (−1) = 99, below the
  threshold). `clamp_min(…, 0)`, with a test that uses the sentinel.
- **F19/F20/F23:** count only alerts that page (`info` goes to the null receiver); show 0 % instead of "No data" when
  there are no 5xx (`or 0 * total`).

### Likely questions (short model answers)
1. **"How do you choose what to alert on?"** Symptoms users feel (errors, latency, a service gone, emails not sent)
   and a few causes that need action before users feel them (outbox age, consumer lag, disk, OOM). Every alert needs
   an owner action, so every alert has a runbook. If I can't write the runbook, it's a dashboard panel, not an
   alert. Info-level signals never page.
2. **"How do you know an alert works?"** Three layers. `promtool test rules` proves the expression and the message
   (firing and quiet). CI checks syntax and the Alertmanager config. And live drills prove the real input exists: my
   disk alert passed its unit test and still could never fire, because the label it selected doesn't exist on
   minikube. Only looking at real data showed that.
3. **"What is cardinality and how did you control it?"** Every unique label combination is a time series held in
   memory. User ids or raw paths as labels make series grow with traffic until Prometheus dies. I allow only
   closed-set labels and route templates, use fixed 9-bucket histograms instead of ~70, and keep request ids out of
   metrics and out of Loki's index (structured metadata). 8.2k series for the whole app.
4. **"Walk me through finding one failed request."** The user sees an error toast with a Ref (the correlationId).
   In Grafana's Logs dashboard I paste it and get every line from every service in time order: the gateway's access
   log with the route and status, booking's saga steps, the outbox relay, the email, because the id travels in HTTP
   headers, the MDC, the outbox row and the Kafka header. The RED dashboard says how many requests were like it.
5. **"Why p95 from histograms and not averages or client-side percentiles?"** Averages hide the slow tail users
   remember. Client-side percentiles can't be added up across replicas (the p95 of two p95s isn't a p95); histogram
   buckets can, and `histogram_quantile` computes the percentile in Prometheus. The cost is a few series per bucket,
   so I chose nine buckets at the thresholds that matter.

### Gotchas
- **Prometheus 3 range selectors are left-open:** a sample exactly at the window's start isn't in it (`(t-10m, t]`).
  One rule test failed until I moved its eval time.
- **`increase()` extrapolates** to the window's edges: one event can show as 1.05. I format counts with
  `printf "%.0f"` in alert text.
- **POSIX `sh` ignores `set -e` in functions called from an `&&` list:** `render && check` let a failing `helm
  template` pass. Plain sequential calls fixed it.
- **The pinned schema set has no schema for the CustomResourceDefinition kind itself** (its schema is recursive):
  kubeconform skips it explicitly, with the reason in the script.
- **`pkill -f pattern` matches the shell running it** when the pattern is on its own command line.
- **Grafana renders only the panels in view:** a headless screenshot needs a viewport tall enough for the whole
  dashboard, not scrolling.

## P16 – AWS: Terraform, Ansible, k3s, GitOps prod

### Why, for interviews

**The shape: one cheap node, everything as code, money only while it runs**
- **Terraform, two stacks with separate state:**
  - `shared` lives as long as the project: ECR, the CI's least-privilege push policy, the budget.
  - `prod` can be destroyed and recreated: VPC, k3s node, Elastic IP, auto-stop, posters bucket.
  - The state lives in S3 with S3's native lock file. That bucket is the one thing created by hand: Terraform can't
    create the bucket that holds its own state.
- **Ansible configures the host:**
  - hardening, a pinned k3s (checksum-verified), secrets encryption at rest, graceful shutdown;
  - ECR pulls through the **instance role** (kubelet credential provider, no long-lived pull secret);
  - Traefik with Let's Encrypt, ArgoCD, the Secrets.
  - A second run reports `changed=0`: that is the idempotency proof.
- **The app is deployed exactly like dev, by ArgoCD from git.** A green build pushes to Nexus and ECR. My approval in
  Jenkins tags `prod-<sha>` in ECR (a manifest `put-image`, no layer upload) and commits the sha to
  `values-aws.yaml`. Rollback is a `git revert`.
- **Why not EKS, NAT, a load balancer or RDS?** Each one costs more per month than the whole stopped environment. A
  single m7i-flex.large (the only 8 GiB type the Free plan allows) costs ≈ $0.13/h running and ≈ $6.9/month
  stopped (EBS + Elastic IP). I spent **$2.36** in a week of building and verifying.
- **Cost guard rails:**
  - a budget with credits **not** subtracted (otherwise it would never alert);
  - a nightly EventBridge Scheduler stop whose role may only stop **this** instance;
  - an idle-CPU alarm;
  - a script that reads the real instance state before every plan, so a stop done by those safety nets never makes
    the next `apply` start the instance again (drift handling).

**Security choices worth explaining**
- **Exposure:**
  - Port 80 is open only for the ACME challenge and the redirect.
  - 443, SSH and the k3s API accept only the operator's IP. A "demo" switch opens 443.
  - IMDSv2 is required, with hop limit 2.
- **NetworkPolicy on k3s:** default deny, plus the flows SeatLock needs. **Only catalog** may reach the instance
  metadata service (it presigns S3 URLs with the role's credentials), and S3 is reachable only through the S3
  prefix-list CIDRs.
- **Proven with probes, not assumed.** Allowed: gateway → auth, catalog → IMDS (a real IMDSv2 token, HTTP 200),
  catalog → S3. Timed out: web → postgres, another namespace → booking, booking → IMDS/S3/internet.
- **Secrets at rest:** k3s encrypts them (aescbc). Proof: the raw row in k3s' datastore starts with
  `k8s:enc:aescbc:v1:`.
- **CI least privilege:** the CI user's broad AWS-managed ECR policy was removed once CloudTrail showed every action
  CI really used was in the narrow policy.

**Things I found by measuring**
- **A NetworkPolicy gap on pod start (F-P1):** my first probes leaked. A brand-new pod has unrestricted egress for
  under a second, until kube-router puts its IP into the policy sets. I measured it: open at 0 s, closed from 1 s on.
  App JVMs need 10+ s before their first connection, so it's documented, not fixed. Cilium-style CNIs close this.
- **The idle alarm could never fire (F-A1):** I had guessed 3 % CPU. The measured idle of k3s, Kafka, PostgreSQL,
  ArgoCD and five JVMs was 17.4–18 % (Kafka alone ~190m), so I set 20 %, with the trade-off said out loud. A
  network-based "no traffic" alarm would be better.
- **A clean STOP/START:** the same data, the same poster, the same certificate serial, no new ACME issuance (the
  ACME storage is on a volume). Redis and Mailpit start empty by design.

### Likely questions (short model answers)
1. **"Refresh-token rotation logged your users out on AWS but not locally. Why, and how did you fix it?" (F-J1)**
   - **The design:** every refresh rotates the token, and a rotated token presented again means a copy exists. That
     is reuse detection from the OAuth security BCP, so the whole token family is revoked.
   - **The bug:** the SPA refreshes on every page load. A reload while that refresh is in flight sends the *old*
     cookie again, because the browser hasn't stored the new one yet. On localhost that window is microseconds; at
     ~300 ms India→Sydney it's easy to hit, so the user was logged out.
   - **The fix is a reuse grace window**, like Auth0's "reuse interval" and Okta's grace period: a just-rotated token
     is accepted **once** within 10 s. A second reuse, or any reuse later, still revokes the family. "Once" is one
     atomic SQL compare-and-set that also checks the family is still active, so a logged-out session can't be
     revived.
   - **Hashes only:** I store only SHA-256 hashes, so I can't return "the" successor. Instead I issue a fresh one in
     the same family, and both die together on logout or reuse.
   - **The trade-off:** a thief who replays within 10 s isn't detected that one time. That's why it's short and
     single-use.
   - **Tests:** a 2-request race (both 200) and a 10-request race (2 succeed, then the family is revoked).
2. **"SSH to your server timed out, but the website worked from the same laptop. What was going on?" (F-N1)**
   - The security group allowed my IP as a /32, as checkip reported it. Comparing the source IPs the node actually
     saw showed that my mobile carrier's CGNAT picks **a different public IP per destination port**: web traffic
     left from 152.58.6.205, SSH arrived from 152.58.7.169.
   - So 443 matched my /32 and 22/6443 didn't.
   - **Fix:** a "hotspot mode" that allows the carrier's /14 for SSH and kubectl during a session, and a strict /32
     again before I leave. Both are one `make` target that may only change the SG rules.
   - **Lesson:** "what's my IP" is per flow behind CGNAT, and a timeout (not a refusal) is the signature of a
     firewall drop.
3. **"Your image pushes to ECR kept failing. How did you make CI reliable over a bad uplink?"**
   - **Symptom:** uploads of 100+ MB layers over a phone hotspot to Sydney hit timeouts and connection resets, each
     time on a different layer, and the build failed.
   - **Pushes:** one image at a time instead of parallel; 5 attempts with growing pauses; a per-layer log (present /
     mounted / uploaded), so a retry is visible rather than silent.
   - **Cleanup:** after a failed push, the ECR tags are removed, so a half-pushed `<sha>` never looks deployable.
   - **Timeout:** raised to 150 min, because the whole pipeline (including the approval wait) was hitting it.
   - **Blob mounting** took the push from ~41 min for one image to **5.5 min for all six, 0 retries**.
4. **"What is ECR blob mounting and why did it matter?"**
   - My four Spring images share the same OS and JRE layers. By default each repository gets its own upload of
     those layers.
   - With cross-repository blob mounting (an ECR registry setting since 2026), the client tells ECR "this layer
     exists in `seatlock/gateway`", and ECR links it instead of receiving it again. 9 of each image's layers were
     mounted, and only the app layers were uploaded.
   - **The IAM detail:** mounting needs `ecr:GetDownloadUrlForLayer` on the **source** repository. CloudTrail shows a
     `MountLayer` event, but that isn't an IAM action, so I checked the docs before removing the broad policy.
5. **"Tell me about a production-ish incident you debugged." (the clock jump)**
   - **Symptom:** mid-session, every AWS call failed (Terraform, the CLI, the CI's ECR login), and Jenkins stopped
     scanning branches.
   - **Cause:** `timedatectl` showed the laptop clock **5 h 30 min fast** after a suspend. The hardware clock is kept
     in local time for a Windows dual boot, and after resume it was read as UTC. AWS rejects requests signed with a
     skewed clock. Jenkins had stamped its last scan in the future, so it waited for "the next 2 minutes" hours away.
   - **Fix:** sync the clock, then a manual "Scan now".
   - **Prevention:** "`timedatectl` before any AWS call" is now in the README and runbooks. Nothing was applied while
     the clock was wrong, because the guard rails refuse to run without a valid AWS identity.

### Gotchas
- **Let's Encrypt staging → production doesn't re-issue by itself:** Traefik keeps serving a valid staging certificate
  that covers the host. Move the staging storage aside and trigger a router reload (I deleted the web pod). **Not** a
  Traefik restart: with `externalTrafficPolicy: Local`, port 80 refuses connections for the first seconds, and the
  first HTTP-01 attempt fails.
- **Kubernetes 1.37's kubelet rejects `--shutdown-grace-period` as a flag:** k3s crash-looped 51 times. It belongs
  in a kubelet config drop-in.
- **A STOMP-over-WebSocket client must offer the `v1x.stomp` subprotocols.** Spring answers with one, and a client
  that offered none must fail the connection (close code 1002). CONNECT also needs the bearer token.
- **The admin API can't delete a show that has started** (correct domain rule): clean test data up the same day.
- **The AWS CLI omits `KeyCount: 0` / `Contents` for an empty bucket listing:** count with
  `length(Contents || [])`.
- **CloudTrail `lookup-events` pages at 50:** a `--max-results` cap silently hid most of a month's events until I
  let the CLI paginate.
- **`pgrep -f` matches the shell that runs it** when the pattern is on its own command line (it killed my shell
  again).

## P17 – Secrets: SSM Parameter Store + External Secrets

### Why, for interviews

**The shape: one source of truth, values never stored on the way**
- **Before P17,** Ansible wrote the three app Secrets on AWS from files on my laptop. The values were only where I
  had last put them, and a rotation meant re-running Ansible.
- **Now SSM Parameter Store is the source of truth** (`/seatlock/prod/*`, SecureString with the AWS-managed key).
  Terraform writes it, External Secrets Operator (ESO) reads it, and it renders **the same Secret names and keys** as
  before. The chart's Deployments didn't change, and the migration adopted the live Secrets with no value change
  (same object uid, same hashes, owner now the ExternalSecret).
- **Terraform without the values in its state:** the parameters use write-only arguments (`value_wo`), and the input
  variables are `ephemeral`. AWS receives the value, but the state and the saved plan never contain it; I proved
  that with a search of both. The catch: Terraform can't tell that a value changed, so a committed
  `value_wo_version` per secret says so. A rotation is then a commit with a number in it, never a value.
- **Its own stack and state** (`stacks/secrets`): start, stop and myip plan the `prod` stack many times a day and
  must never need a secret.
- **Why Parameter Store, not Secrets Manager:** standard parameters are free, while Secrets Manager costs $0.40 per
  secret per month. Its extras (managed rotation, cross-region replicas) do nothing for one node. The KMS decrypts
  stay inside the free tier.

**Who can read a secret**
- **The node's instance profile, nobody else:** no access key on the cluster. The ClusterSecretStore has no `auth`
  block, so ESO uses the SDK's default chain, which ends at IMDSv2.
- **The policy is narrow in two directions:**
  - only `/seatlock/prod/*`, not `/seatlock/*`;
  - only from the node's Elastic IP (`aws:SourceIp`, taken from the EIP resource in Terraform, never a literal).
    Instance credentials copied off the node are useless for SSM anywhere else. The IAM simulation shows prod allowed
    from the EIP, denied from another address, and `/seatlock/dev/*` denied.
- **Inside the cluster:** k3s has no IRSA, so every pod that reaches IMDS gets the node role. That's why the
  NetworkPolicies matter: only catalog may reach IMDS (for S3), and its policy blocks SSM. ESO is the only pod that
  reaches both.
- **A cluster-wide store limited to one namespace:** a ClusterSecretStore needs cluster-wide Secret RBAC for ESO, so
  its `conditions` let only ExternalSecrets in `seatlock-prod` use it. An ExternalSecret in `default` was refused.

**Rotation that is a git change**
- **ESO refreshes every hour** (`make aws-secrets-sync` = now), but a pod reads env vars only at start.
- **So each Secret has a `revision` in the values file,** rendered as a pod annotation only on the services that
  read that Secret. Bumping it is a commit; ArgoCD then rolls exactly those services.
- **Why not Reloader?** It's another pod, and it would restart the services on a DB password change *before* the
  `ALTER ROLE` has run. The runbook has the order.
- **The admin password reaches the login:** before P17, the seeder only ever *created* the admin, so a rotated secret
  would have changed nothing. Now auth compares the configured password with the stored hash at startup. On a
  mismatch, it replaces the hash (compare-and-set, so two replicas can't both win) and revokes the admin's refresh
  tokens, in one transaction. After the commit it writes one audit line ("admin password synced from secret store; N
  refresh tokens revoked", never a value) and counts `seatlock_auth_admin_password_synced_total`.
- **Fail-safe:** if the email or password is empty or missing, it never touches the existing admin (a WARN without
  values, and startup continues). A USER with that email is never promoted. A restart without a change writes no
  audit line and leaves the counter at 0, which the 18 Dec proof showed on prod.
- **The drill, on prod:** version 1 → 2, then the new password got 200, the old one 401 and both old sessions 401.
  There was one audit line (6 tokens revoked), and only auth-service restarted. Then back with 2 → 3.

**Things I found by measuring**
- **W1, the IAM simulator denied everything, S3 and ECR included.** The account is in an AWS organization whose
  policy restricts regions. The simulator needs `aws:RequestedRegion` in its context, which every real request
  carries; with it, the role was allowed.
- **W4, the login rate limit could be multiplied** (fixed, verified on prod): the gateway keyed the `auth` bucket by
  user id whenever a request carried a valid token, login included. Every account an attacker registered gave them
  another 10 login attempts from the same IP. Login and register are now always keyed by the client IP.
  - **On prod (18 Dec):** limits read from the deployment (burst 60, 6 tokens per request, 1 token/s = 10 at once,
    then 1 every 6 s). Three accounts, registering and logging in with their own tokens, shared one counter:
    `X-RateLimit-Remaining` fell 54 → 0 across all of them, 12 requests passed (10 + 2 refilled in 13 s), then 429
    for any account and for a new register. Redis held one key, `auth:ip:<client IP>`, and no per-user key.
  - **Spoofing:** a client-supplied `X-Forwarded-For: 1.2.3.4` did not reset the limit. The gateway trusts exactly
    one proxy (`TRUSTED_PROXIES=1`), so it reads the entry Traefik appends, never the ones the client wrote.
- **Ansible on the wrong PATH:** Anaconda's `ansible-playbook` came first and had no collections. It failed only at
  the first task that needed one. `aws.sh` now pins the pipx install and checks its collections before it connects.

### Likely questions (short model answers)
1. **"How do you keep secrets out of Terraform state?"**
   - Normally you can't: any value you pass to a resource lands in the state in plain text. Encrypting the state
     bucket helps, but everybody who can read it sees every secret.
   - Terraform 1.11+ has **write-only arguments**: `value_wo` is sent to the provider and never stored. With
     `ephemeral` variables, the value isn't in a saved plan either.
   - The cost: Terraform can't detect a changed value. A `value_wo_version` you bump by hand tells it to write again.
     I keep those numbers in a committed map, so the history shows *when* a secret was rotated but never the value.
   - I proved it: in the state every parameter has `has_value_wo=true` and an empty `value`. A search of all three
     states, the plan file and git for the four values found nothing.
2. **"Why External Secrets and not Sealed Secrets or SOPS?"**
   - With Sealed Secrets or SOPS, the encrypted value lives in git, and rotation means re-encrypting and committing.
     The decryption key then becomes the secret to protect.
   - With ESO, git holds only *where* a value is (`/seatlock/prod/jwt-secret`), and AWS holds the value, its access
     policy and an audit trail. The cluster authenticates with the instance role, with no key to distribute.
   - The trade-off: one more controller (35-38 MiB here) and a runtime dependency on SSM. But Secrets persist in the
     cluster, so an SSM or ESO outage doesn't stop running pods or a restart. It only delays a rotation.
3. **"What happens if someone steals the node's credentials?"**
   - From inside a pod: only pods that can reach IMDS get them. The NetworkPolicies allow that for catalog (to presign
     S3 URLs) and ESO only, and catalog can't reach SSM.
   - From outside: the SSM statement requires `aws:SourceIp` = the node's Elastic IP, so the stolen keys can't read
     a parameter from anywhere else. The IAM simulation shows exactly that.
   - It's defence in depth, not a cure: on the node itself the role can read prod's secrets. The real fix is per-pod
     identity (IRSA/EKS Pod Identity), which k3s doesn't have.
4. **"You rotate the JWT secret. What breaks?"**
   - All four services verify HS256 with the same key (gateway, auth, catalog, booking). Until all four have rolled,
     some return 401 for tokens that others signed, so rotate in a quiet moment.
   - It does **not** log everyone out. Refresh tokens are opaque and stored as hashes, not JWTs, so only the
     15-minute access tokens become invalid, and the SPA refreshes silently. To force a logout, the runbook revokes
     all refresh tokens as an extra step.
   - Better later: a key id (`kid`) and two active keys, so a rotation has no 401 window.
5. **"How do you restart only the pods whose secret changed?"**
   - The chart puts `seatlock.dev/secret-<name>-revision` on each pod template, but only on Deployments that reference
     that Secret. It works that out from their own `secretKeyRef`s, so there's no second list to forget.
   - Rotation is then: new value in SSM → `aws-secrets-sync` → revision + 1 in `values-aws.yaml` → ArgoCD rolls
     exactly those Deployments. The rollout is in git with a reason, and a `git revert` undoes it.
   - Reloader would restart pods the moment a Secret changes. For the DB password that's too early: the new password
     works only after `ALTER ROLE`, so the order of steps belongs to the operator.

### Gotchas
- **ESO adopts an existing Secret** that no other ExternalSecret owns (`creationPolicy: Owner`). That's what makes an
  in-place migration possible, but deleting the ExternalSecret then deletes the Secret: hence `Prune=false` in ArgoCD
  and `deletionPolicy: Retain`.
- **ESO copies the ExternalSecret's labels to the Secret,** ArgoCD's instance label included, unless
  `target.template.metadata` is written out. ArgoCD would then show the Secret as its own resource and try to prune it.
- **No admission webhook** (one pod instead of three): an invalid ExternalSecret is caught by kubeconform in CI and
  ArgoCD's sync status, not at `kubectl apply`.
- **A NetworkPolicy can't name SSM:** ESO's egress is "public 443 except private and link-local ranges". A VPC
  interface endpoint would allow a tighter rule, but it costs money.
- **"which ansible-playbook" is not "which collections":** check the collections with the `ansible-galaxy` *next to*
  the binary you run, so both see the same Python environment.
