# SeatLock: audit of P0–P2, done 4 Dec 2026

P0–P2 (scaffold and infra, auth-service, catalog-service, `common`) were built before plan reviews were introduced.
P3–P7.1 then set stricter patterns. This audit read the **code** of `common`, auth-service, catalog-service and the
P0 build/infra (not the handoff docs). It checked them against CLAUDE.md decisions 1–10, the P0–P2 prompts and the
later patterns: booking's housekeeping job and lock-failure handling, versioned caches, the Redis breaker, metrics
naming and the ProblemDetail style.

**Result:** no CRITICAL findings, 2 HIGH, 6 MEDIUM, 11 LOW. Every HIGH and MEDIUM finding and 9 of the LOW ones
were fixed, one small commit each. L10 was skipped (decision D2), and L11 was recorded for P16. While running the
full build, the audit also found two pre-existing flaky ITs (P6/P7); they were fixed first, because `./mvnw verify`
has to be green before every commit.

## Decisions (approved 4 Dec 2026)
- **D1:** no catalog → booking call: booking already calls catalog, so it would be a cyclic dependency. H2 covers
  only what catalog can decide alone. The proper fix is a stretch item: a **show-cancellation saga over Kafka**.
  catalog publishes `show.cancelled`; booking cancels and refunds every booking of that show and emails the users.
- **D2:** L10 (correlationId in service ProblemDetails, typed problem types for MVC errors) skipped in this pass;
  open item for P12.
- **D3:** L2 included. Note for P8: the frontend must refresh tokens **single-flight**, with one in-flight refresh
  shared by all requests and Web Locks / BroadcastChannel across tabs.

## Findings and status

| # | Sev. | Finding | Status | Commit |
|---|---|---|---|---|
| — | (extra) | `StructuredLoggingIT` (auth) passed only when it was the first IT class in the JVM: Logback is initialised once, and Boot skips re-initialising it while an earlier cached context is open. `BackendFailureIT` (gateway) used a port freed by `new ServerSocket(0)` as the "down" backend; the gateway's own `RANDOM_PORT` could get that port and proxy to itself until it answered 429. | Done: logging system reset before the class's context; "down" backend on port 1 (privileged, always refused) | `4a5071f` |
| H1 | HIGH | Changing a movie's duration left its shows' stored `end_time` stale, so the screen's no-overlap rule (EXCLUDE constraint) no longer matched reality. | Done: 409 `duration-locked` while the movie has shows; other fields stay editable | `742bcac` |
| H2 | HIGH | A show could be moved to another screen or movie, or changed or deleted after it started, orphaning booking's seats and bookings. | Done (a)+(b): movie and screen are fixed (409 `show-locked`); started shows are read-only (409 `show-started`). (c), checking bookings before edits, is the D1 stretch saga | `613d295` |
| M1 | MEDIUM | Theatre edit, screen rename and movie update did not evict `show-seating`, so new bookings stored old names for good (booking's `ShowSnapshot`). A theatre's city change did not evict `?city=` search pages. | Done: missing evictions added, plus a write → cache table in `CacheNames` | `74c4b55` |
| M2 | MEDIUM | Unbounded public search parameters, and every combination cached in the shared `noeviction` Redis that holds seat locks. | Done: `@Size(max = 100)` on every text filter; title searches (`q`) are not cached | `9b00e21` |
| M3 | MEDIUM | The replaced poster was deleted from S3 *inside* the transaction; a failed commit left the movie pointing at a deleted object. | Done: `PosterObjects.deleteAfterCommit` (afterCommit synchronization); deleting a movie also deletes its poster after commit | `a06a7bc` |
| M4 | MEDIUM | Presigned URLs used the S3 endpoint catalog itself calls, which the browser cannot reach from a container or cluster. | Done: optional `S3_PUBLIC_ENDPOINT`, used only by the presigner | `dcc1a1b` |
| M5 | MEDIUM | Expired and revoked refresh tokens were never deleted (open item since P1). | Done: hourly `RefreshTokenHousekeeping`, index on `expires_at` (V3) | `f80d6e3` |
| M6 | MEDIUM | Compose published unauthenticated Redis and Kafka (and the rest) on 0.0.0.0; Docker's iptables rules bypass ufw. | Done: every port bound to 127.0.0.1. Checked first that nothing needs them from outside: Testcontainers, the Jenkins container, minikube (stopped), `run-local.sh`, `smoke.sh` | `f0f35a5` |
| L1 | LOW | JWT: `jti`, `email` and `name` not required; a future `iat` accepted; messages quoted token content; no algorithm-confusion tests. | Done: all required, `iat` checked with skew, no token text in messages. Tests for HS384/HS512 with the shared secret, an RS256 header, each missing claim, future `nbf`/`iat` | `926f5a3` |
| L2 | LOW | Every revoked refresh token that came back counted as reuse, so a stale token after logout raised a false alarm. | Done: `revoked_reason` (V4); only a ROTATED token revokes the family and logs the WARN | `7e9b43a` |
| L3 | LOW | `ADMIN_PASSWORD`/`ADMIN_EMAIL` not validated; an existing USER account with the admin email was logged as "Admin account already exists"; seeder untested beyond the happy path. | Done: `@Validated` `AdminProperties`; WARN "not promoted"; `AdminUserSeederTest` (7 tests, including "never logs email or password") | `f7f9f06` |
| L4 | LOW | BCrypt ran inside `@Transactional`, holding a pooled connection for ~100 ms per login. | Done: no transaction in `AuthService`; each DB step has its own short one | `38d72a8` |
| L5 | LOW | Missing negatives: mass assignment, expired access token, expired refresh token. | Done (tests only) | `3dfbb46` |
| L6 | LOW | Screen `FOR UPDATE` had no lock timeout; a lock failure was a 500. | Done: `SET lock_timeout = '3s'` (`DB_LOCK_TIMEOUT`) on every pooled connection; 409 `concurrent-update` | `d39af11` |
| L7 | LOW | No auth domain metrics for dashboards and alerts. | Done: `seatlock_auth_logins_total{outcome}`, `seatlock_auth_refresh_reuse_total` | `f5f41ab` |
| L8 | LOW | Showtimes without `?date=` were cached under `date=`, so yesterday's list could be served just after midnight. | Done: the controller resolves "today" before the cached call | `a2c1cdc` |
| L9 | LOW | `.env.example` listed only secrets; `.gitignore` missed keystores. | Done | `f41dc13` |
| L10 | LOW | Service ProblemDetails have no `correlationId` (the gateway's do); MVC's own errors have `type: about:blank`. | **Skipped** (D2): touches booking too; open item for P12 | — |
| L11 | LOW | Unconfirmed uploads stay in the bucket; only the declared content type is checked, not the file's magic bytes (admin-only). | **Not changed:** bucket lifecycle rule in P16 (Terraform); magic bytes documented | — |

**Accepted trade-offs (documented, unchanged):**
- `/register` returns 409 for a taken email, so registration reveals which emails exist; it is rate-limited.
- No per-account lockout; the gateway rate-limits by IP.
- The refresh token travels in the JSON body, not an httpOnly cookie (to be decided in P8).
- `GET /theatres` is unpaginated.
- Title search is `LIKE '%q%'` without trigram indexes (small table).

## Different from the plan
- **An extra first commit** (`4a5071f`) for the two flaky ITs, found by the first full `./mvnw verify` of the audit.
  Neither was caused by audit code.
- **M1: movie update does not evict `movie-shows`.** After H1 the duration can no longer change under shows, and
  showtimes hold no other movie field. The `CacheNames` table says so.
- **M2 also bounds** the `city` filter of `GET /theatres` and of showtimes.
- **L6 uses PostgreSQL's `lock_timeout`** on every pooled connection (`connection-init-sql`), not a JPA lock-timeout
  hint. PostgreSQL has no `FOR UPDATE WAIT n`, so the hint is not a reliable way to bound the wait.
- **H2's started-show rule** means movies with past shows can no longer be deleted (shows are history). That is
  intended, and the smoke test is unaffected because its show is 7 days ahead.
- **L2 does not solve two tabs refreshing at the same moment:** the second request still looks like reuse. That is
  the P8 single-flight note (D3).

## Verification
- Full root `./mvnw verify` before every commit (≈ 3 minutes each). The flaky-IT fix and H1 were verified together,
  as one working tree, then committed separately.
- Final `./mvnw clean verify`: **618 tests**, all green. Per module, unit + IT: common 39; gateway 47 + 152;
  auth 22 + 31; catalog 52 + 77; booking 76 + 100; notification 8 + 14.
- `make infra-up` with the new port bindings: all containers healthy; `ss -ltn` shows 5432, 6379, 9092, 8086, 1025,
  8025, 9002 and 9003 on `127.0.0.1` only.
- `scripts/smoke.sh` against all five services from their JARs: **PASSED**, cleanup included. Its
  refresh-after-logout produced **no** "reuse detected" WARN (L2), and `/actuator/prometheus` showed the new
  `seatlock_auth_*` series (L7).
- Manual checks through the gateway (scratch script in the style of `api.http`): **15/15 OK.**
  - **H1:** a duration change returns 409 `duration-locked`; a title change returns 200.
  - **H2:** another screen or another movie returns 409 `show-locked`; a new start time returns 200.
  - **M1:** the seating info cached in Redis is evicted by a theatre rename, and a checkout right after stores the new
    theatre name.
  - **M2:** a 101-character `q` returns 400; a title search leaves no Redis key; city browsing is still cached.
  - **M3:** replacing a poster deletes the old object, the redirect serves the image, and deleting the movie deletes
    its object.
- **Cleanup afterwards:**
  - All JARs stopped.
  - Catalog data deleted through the API.
  - Test users (`@example.invalid`) and all refresh tokens deleted.
  - bookingdb rows of the test shows deleted.
  - Redis at 0 keys, Mailpit emptied, MinIO bucket empty.
  - Kafka untouched.
  - Baseline: the bootstrap admin only.
- auth's local `authdb` now has V3 (index) and V4 (`revoked_reason`). Existing databases migrate on the next start.

## Open items (from this audit)
- **Stretch (D1):** show-cancellation saga over Kafka, catalog `show.cancelled` → booking cancels, refunds and
  emails. Until then, an upcoming show with bookings can still be deleted or re-timed in catalog.
- **P8 (D3):** single-flight token refresh in the Axios interceptor, coordinated across tabs (Web Locks or
  BroadcastChannel).
- **P12 (D2):** `correlationId` in every service's ProblemDetail, and typed `ProblemTypes` instead of `about:blank`
  for MVC's own errors.
- **P12/P14:** set `S3_PUBLIC_ENDPOINT` wherever catalog runs in a container (compose apps, Helm values).
- **P16:** bucket lifecycle rule for poster uploads that are never confirmed.
- Developers' existing `.env` files: nothing new is required. `S3_PUBLIC_ENDPOINT` and `DB_LOCK_TIMEOUT` are
  optional.
