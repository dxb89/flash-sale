# Status

## Milestones

| Milestone | State | Check result |
| --- | --- | --- |
| M1 Skeleton and infrastructure | done (merged 2026-11-26) | see below |
| M2 Waiting room | done (merged 2026-11-26) | see below |
| M3 Sale API and the stock gate | done (merged 2026-11-26) | see below |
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

## M3 verification (2026-11-26)

- Check: the 5,000-reserve test (`SaleServiceTest`, real Redis 7.4.12 and Kafka 3.9.2) passed 20 runs in a row, 13 to
  18 s each: exactly 100 successes, stock 0, 100 active holds, stock + active holds = 100, and exactly 100
  `reservation.created` events on Kafka.
- Found on the way: the first 20-run loop hung on run 6 for 49 minutes. All six virtual-thread carriers were blocked,
  because Spring's `ResourceScriptSource` re-read `lua/reserve.lua` under a lock on every call. Fixed by
  `LuaScripts.load` in `common` (each script read once at startup, test in `LuaScriptsTest`); waiting-room moved to it
  too. After the fix: 20/20, no hang (each run capped at 3 minutes); 20/20 again after the review fixes below.
- `./mvnw verify`: 26 tests in `common`, 48 in `waiting-room`, 54 in `sale-api`. Covered: every branch of the reserve
  script; replay with the same key (no second event); a second key gets `already_reserved` with the hold; paid users
  refused; no valid access token → no Redis key written; key, start-time and token checks; the sold-out flag for 1 s,
  and under it a winner's replay and `already_reserved` for a holder, without re-arming the flag; publish failure →
  `sale:retry` (counted), and an event not acked within 100 ms is in `sale:retry` before the reserve answers (broker
  paused); republished oldest first; dropped and lost events counted; the view's statuses (a pure `SaleStatus.of`),
  and the last known stock with Redis down (paused); startup preload keeps a running sale's stock; startup loads the
  stock; settings validation; ArchUnit layers with a `domain` package; every env var in the README.
- Each of these was broken on purpose and its tests failed, then passed once restored: the `s <= 0` stock check, the
  idempotency replay, the paid check, the publish, the sold-out flag, the start check, the push to `sale:retry`, the
  startup preload; and the replay and holder answers under the flag failed before their fixes.
- Stack, empty volumes (`down -v`), `--scale sale-api=3 --scale waiting-room=2`, all healthy, driven from a separate
  container on the Compose network: 150 users joined, were admitted and reserved in parallel across the three sale-api
  replicas at 100 units: 100 × 201, 50 × 409, stock 0, 100 holds, each hold with one distinct `reservation.created`
  event, `sale:retry` empty. A retry of a winner's reserve just after sell-out got its original 201 (the first run,
  before the replay fix, got 409); a holder retrying with a new key got 409 `already_reserved` with the hold; exactly
  100 distinct events on the topic (duplicates: see Open items); after a restart of all three sale-api replicas the
  stock stayed 0 and each logged that it kept it; no token → 401; `GET /sale` shows `sold_out` with `Cache-Control:
  max-age=1, public`.

## Open items

- Static Compose test (only the gateway publishes a port; every service has a healthcheck and a memory limit):
  add in M6, when the gateway exists.
- ArchUnit layer test: in `waiting-room` since M2 and `sale-api` since M3; add the same test to `order-service`
  (M4).
- Service health: `waiting-room` and `sale-api` cover Redis (M2, M3). Kafka has no Spring Boot health indicator,
  and sale-api stays healthy without Kafka on purpose (events wait in `sale:retry`). `order-service` gains Redis
  and Postgres health in M4 and M5.
- Metrics registered in Micrometer but not yet served over HTTP: `waiting_room.admitter.last_completed` (M2),
  `sale_api.retry_republisher.last_completed`, `sale_api.events.retried`, `.dropped`, `.lost`, `.warmup_failed` and
  `sale_api.view.stale` (M3). Actuator exposes only `health`
  until the Prometheus endpoint and the alerts arrive in M8.
- Events lost with no retry left (`shortcut:` in `EventDelivery`, counted as `sale_api.events.lost` where the
  process lives to count it): one popped from `sale:retry` by an instance that crashes before sending it; one whose
  publish fails while Redis is down too; one whose instance dies within the 100 ms it waits for the broker's ack. The
  reconciler (M5) recreates the record.
- Publish wait (100 ms) at a cold start: on freshly started sale-api replicas, the first burst of 50 parallel
  reserves had 18 to 50 of 100 sends unconfirmed within 100 ms (warm or fresh broker alike; 50 before the producer
  warm-up at startup was added). Those events went to `sale:retry` as well, so the topic held duplicates: 118 to 150
  events, always exactly 100 distinct `eventId`s, none lost. Tune `PUBLISH_WAIT` in M7 against measured latency.
- For M5's consumer: a `reservation.created` republished from `sale:retry` can arrive after the same user's
  `order.paid` (M4), and an event can arrive twice (a late original and its republished copy share an `eventId`).
  Invariant 6 covers both: dedupe by `eventId`, ignore a stale transition.
- Redis command and connect timeouts are 1 s in `sale-api` since M3 (Lettuce's default is 60 s); `waiting-room` still
  has the default, to align when its next change lands.
