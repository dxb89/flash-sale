# Status

## Milestones

| Milestone | State | Check result |
| --- | --- | --- |
| M1 Skeleton and infrastructure | done (merged 2026-11-26) | see below |
| M2 Waiting room | done (merged 2026-11-26) | see below |
| M3 Sale API and the stock gate | done (merged 2026-11-26) | see below |
| M4 Payment, sweeper and release | done (merged 2026-11-26) | see below |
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

## M4 verification (2026-11-26)

- Check: every test that touches stock ends with stock + active holds + paid = the sale stock (an `@AfterEach` in
  `RedisHoldStoreTest`, `PaymentServiceTest` and `PaymentHttpTest`); `./mvnw verify` green: 37 tests in `common`, 48
  in `waiting-room`, 68 in `sale-api`, 44 in `order-service`; the order-service suite passed 5 runs in a row. Two full
  runs started straight after those 5 failed before any test ran, at container startup (`testcontainers/ryuk`, then
  `apache/kafka`); the reruns on an idle Docker passed.
- The prompt's four tests: payment success (unit sold, `order.paid`, stock untouched); payment failure returns the
  unit (`reservation.released`, `payment_failed`); expired holds return their unit exactly once while two sweepers
  race (20 rounds of 50 holds: 50 releases a round, 1,000 events); a late payment on an expired hold is refunded
  through the provider's `refund(idempotencyKey)` and gives no unit (`reservation.released`, `refunded`).
- Also covered: a repeat pay after success gets the same order; a pending payment answers 202 and keeps the hold until
  the webhook settles it; a repeated webhook changes nothing (no refund of a good payment); a failed webhook returns
  the unit; a repeat pay after a decline answers `payment_failed` (`sale:payfail`, for `HOLD_TTL_S`), then `expired`
  once it lapses; a late decline for a hold already gone is not remembered against the user's newer hold; a declined
  webhook delivered twice releases once and counts the repeat as stale; a forged or unsigned webhook changes nothing;
  no valid access token charges nothing (in order-service and, before forwarding, in sale-api); the mock charges once
  per key across replicas, refunds once, and posts a signed webhook for a pending charge; sale-api maps every
  order-service answer, a slow or unreachable order-service gives 503; settings validation; ArchUnit layers in
  order-service.
- Found and fixed on the way: (1) `SPEC.md`'s release script lost a unit when the user re-reserved after a TTL expiry
  and before the sweeper ran (test first: stock + holds + paid = 9 of 10); the user approved the fix in the script and
  the spec. (2) A pay retry racing the webhook that paid it answered 410 (the full suite caught it once; a test then
  landed the confirm between the two reads deterministically); pay now reads the hold before paid.
- Each of these was broken on purpose and its tests failed: the release script's `ZREM` gate, the old
  skip-when-a-hold-key-exists release, the pay-confirm replay check, the refund, the release on failure, the webhook
  signature check, the sweeper publishing only its own releases, sale-api's token check before forwarding.
- Stack, empty volumes, `--scale sale-api=3 --scale waiting-room=2 --scale order-service=2`, `HOLD_TTL_S=15`,
  `PAYMENT_FAILURE_RATE=0.2`, `PAYMENT_PENDING_RATE=0.2`, all 7 Java replicas healthy, driven from a separate
  container: 150 users reserved (100 × 201, 50 × 409); 70 winners paid, repeating while 202: 44 × 200, 18 × 402, 8 ×
  410 (pending charges that settled as failed). Right after: stock 26, holds 30, paid 44, sum 100. After the 15 s
  holds expired: stock 56, holds 0, paid 44, sum 100. Events: 100 `reservation.created`, 44 `order.paid`, 56
  `reservation.released` (30 expired, 26 payment_failed); no refunds needed; `sale:retry` empty; no errors in the
  order-service logs. A paid user's repeat pay got the same order id, and a new reserve got `already_reserved`; pay
  with no hold got 410, with no token 401.
- Rerun after the code-review fixes, same stack and settings: 100 × 201, 50 × 409; 70 payers: 55 × 200, 15 × 402 and
  no 410 (a repeat after a decline now answers 402); stock + holds + paid = 100 right after paying (holds 30) and
  after expiry (holds 0); no warnings or exceptions in the order-service logs. (A run just before, with 54 × 200 and
  16 × 402, the same sums, and events matching Redis (54 paid, 46 released), logged two lines matching "exception"
  that were not kept; the rerun had none.)
- Rerun after code-review round 2 (late declines no longer remembered), same stack and settings: 100 × 201, 50 × 409;
  70 payers: 49 × 200, 21 × 402, no 410; stock + holds + paid = 100 right after paying (holds 30) and after expiry
  (holds 0); events exactly matching Redis: 100 `reservation.created`, 49 `order.paid`, 51 `reservation.released` (30
  expired, 21 payment_failed); a paid user's repeat pay got the same order id; no warnings, errors or exceptions in
  the order-service logs.

## Open items

- Static Compose test (only the gateway publishes a port; every service has a healthcheck and a memory limit):
  add in M6, when the gateway exists.
- ArchUnit layer test: in all three services (since M2, M3, M4).
- Service health: `waiting-room` and `sale-api` cover Redis (M2, M3). Kafka has no Spring Boot health indicator,
  and sale-api stays healthy without Kafka on purpose (events wait in `sale:retry`). `order-service` covers Redis
  since M4 and gains Postgres health in M5.
- Metrics registered in Micrometer but not yet served over HTTP: `waiting_room.admitter.last_completed` (M2);
  `sale_api.retry_republisher.last_completed` and `sale_api.view.stale` (M3); in every producer `events.retried`,
  `.dropped`, `.lost` and `.warmup_failed` (named `sale_api.events.*` in M3, shared since M4);
  `sale_api.pay.unavailable`, `order_service.sweeper.last_completed`,
  `order_service.retry_republisher.last_completed`, `order_service.payments.refunded` and
  `order_service.payments.stale` (M4). Actuator exposes only `health` until the Prometheus endpoint and the alerts
  arrive in M8.
- Events lost with no retry left (`shortcut:` in `EventDelivery`, counted as `events.lost` where the
  process lives to count it): one popped from `sale:retry` by an instance that crashes before sending it; one whose
  publish fails while Redis is down too; one whose instance dies within the 100 ms it waits for the broker's ack. The
  reconciler (M5) recreates the record.
- Publish wait (100 ms) at a cold start: on freshly started sale-api replicas, the first burst of 50 parallel
  reserves had 18 to 50 of 100 sends unconfirmed within 100 ms (warm or fresh broker alike; 50 before the producer
  warm-up at startup was added). Those events went to `sale:retry` as well, so the topic held duplicates: 118 to 150
  events, always exactly 100 distinct `eventId`s, none lost. Tune `PUBLISH_WAIT` in M7 against measured latency.
- For M5's consumer: a `reservation.created` republished from `sale:retry` can arrive after the same user's
  `order.paid`, and an event can arrive twice (a late original and its republished copy share an `eventId`). A late
  payment adds a `reservation.released` (`refunded`) after the sweeper's (`expired`) for the same reservation.
  Invariant 6 covers all three: dedupe by `eventId`, ignore a stale transition.
- The mock provider settles pending charges from an in-process timer (`shortcut:` in `MockPaymentProvider`): a pending
  charge whose replica dies first stays pending, its hold expires, and the sweeper returns the unit. A real provider
  settles on its own side.
- For M5's reconciler: the mock posts a webhook at most three times. If all three fail (say Redis is down, so the
  endpoint answers 500) and the user doesn't repeat pay before the hold expires, a succeeded charge is never applied
  or refunded: the sweeper releases the unit and a later pay finds no hold. The reconciler should refund succeeded
  charges that have no order (`shortcut:` in `MockPaymentProvider`).
- Redis command and connect timeouts are 1 s in every service (sale-api since M3, waiting-room and order-service
  since M4; Lettuce's default is 60 s).
