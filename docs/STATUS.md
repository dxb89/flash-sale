# Status

## Milestones

| Milestone | State | Check result |
| --- | --- | --- |
| M1 Skeleton and infrastructure | done (merged 2026-11-26) | see below |
| M2 Waiting room | done (merged 2026-11-26) | see below |
| M3 Sale API and the stock gate | not started | |
| M4 Payment, sweeper and release | not started | |
| M5 Kafka to Postgres pipeline | not started | |
| M6 Edge gateway | not started | |
| M7 Load test and invariants | not started | |
| M8 Observability and chaos | not started | |

## M1 verification (2026-11-26)

- `./mvnw verify`: 3 tests (one health test per service) pass, on JDK 25 compiling with `--release 21`.
- `docker compose up --build` then `--wait`: every service healthy; `kafka-init` exits 0; `flash-sale.orders` and
  `flash-sale.orders.dlq` exist with 12 partitions; Redis reports `appendfsync always`; Java services run as `app`
  with a 512 MB cgroup limit, on Java 21. Memory limits: Redis 256 MB, Postgres 512 MB, Kafka 1 GB (heap 512 MB).

## M2 verification (2026-11-26)

- `./mvnw verify`: 16 token tests in `common`; 48 in `waiting-room` against a real Redis 7.4.12 (Testcontainers):
  2,000 concurrent joins get positions 1..2,000 exactly; 200 concurrent rejoins keep one position; 8 instances racing
  for 15 ticks advance the cursor exactly once per tick by at most `ADMIT_PER_SEC`, capped at `wr:seq`; forged,
  expired, wrong-type and unknown-user tokens rejected; the cursor cache holds 200 ms; a missing or
  short `WR_SECRET` or a non-positive `ADMIT_PER_SEC` or `ACCESS_TTL_S` stops startup; the next user in line
  sees `ahead: 0`; the admitter exports when it last completed; ArchUnit layer rules.
- Each Lua script, the MAC and expiry checks, the secret and access-TTL checks, the admitter gauge and the `ahead`
  arithmetic were broken on purpose; the matching tests failed, then passed once restored. Store and service suites
  passed 5 runs in a row.
- Stack, `--scale waiting-room=2`: joins through both replicas share one queue; with `wr:seq` at 100,000 the cursor
  rose 300 per step, 9 steps in 10 s (2,700) and 5 in 5 s after a rebuild, so one replica steps per tick;
  `/queue/status` returns `admitted` with an access token; `/internal/verify` is 401 without a token and for a
  queue token, 200 for an access token. After the review fixes, rebuilt: the third user in line sees `ahead: 2`,
  then `admitted` after one step; `ACCESS_TTL_S` reaches the container; the cursor rose 1,500 in 5 s
  (5 steps of 300); a bad user id gets 400 `invalid_user_id`.

## Open items

- Static Compose test (only the gateway publishes a port; every service has a healthcheck and a memory limit):
  add in M6, when the gateway exists.
- ArchUnit layer test: in `waiting-room` since M2; add the same test to `sale-api` (M3) and `order-service` (M4).
- Service health: `waiting-room` covers Redis since M2. `sale-api` and `order-service` gain Redis, Kafka and
  Postgres health with their client starters (M3, M4, M5).
- `waiting_room.admitter.last_completed` is registered in Micrometer since M2 but not served over HTTP: actuator
  exposes only `health` until the Prometheus endpoint arrives in M8, with the alert on a stale value.
