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
