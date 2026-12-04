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
