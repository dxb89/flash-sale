# Status

## Milestones

| Milestone | State | Check result |
| --- | --- | --- |
| M1 Skeleton and infrastructure | done (merged 2026-11-26) | see below |
| M2 Waiting room | done (merged 2026-11-26) | see below |
| M3 Sale API and the stock gate | done (merged 2026-11-26) | see below |
| M4 Payment, sweeper and release | done (merged 2026-11-26) | see below |
| M5 Kafka to Postgres pipeline | done (merged 2026-11-27) | see below |
| M6 Edge gateway | done (merged 2026-11-27) | see below |
| M7 Load test and invariants | done (merged 2026-11-27) | see below |
| M8 Observability and chaos | done (merged 2026-11-27) | see below |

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
  in `waiting-room`, 61 in `sale-api`, 44 in `order-service`; the order-service suite passed 5 runs in a row. Two full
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

## M5 verification (2026-11-26)

- Check (`scripts/check-record.sh --events`, exit 0; it exits 1 on any mismatch, seen by decrementing `sale:stock` by
  hand): after a full reserve and pay run, Postgres matched Redis exactly, compared by reservation id sets: the paid
  reservations equal `sale:paid`, the reserved rows equal `sale:holds`, the orders equal the paid reservations, every
  `reservation.created` has exactly one row, stock + holds + paid = 100, and `sale:paid-count` equals the paid users.
  Stack: empty volumes, `--scale sale-api=3 --scale waiting-room=2 --scale order-service=2`, `HOLD_TTL_S=15`, 20%
  failing and 20% pending payments, driven from a separate container; 100 × 201, 50 × 409; 70 payers 53 × 200, 17 ×
  402. Right after paying: Redis stock 17, holds 30, paid 53 (`sale:paid-count` 53); Postgres reserved 30, paid 53,
  orders 53. After the holds expired and two reconciler passes: holds 0 / reserved 0, paid 53; no repairs, no refunds,
  no drift warnings. DLQ empty, no errors. Warnings: cold-start duplicates only, all skipped by the consumer as
  already processed: 33 `reservation.created` (sale-api), 8 `order.paid` and 6 `reservation.released` (order-service's
  first payments and sweeper burst, past the 100 ms wait). Earlier runs also logged a declined payment applied twice
  (a pay retry and its webhook), counted as stale. A run before the round-2 fixes also showed 4 `reservation.released`
  cold-start duplicates from order-service's sweeper burst, all skipped. Earlier runs of the same Check, before the
  review fixes, matched too (50 and 55 paid); one logged a reconciler release ignored as stale, the safe side of
  reading Postgres first.
- `./mvnw verify` green: 37 tests in `common`, 48 in `waiting-room`, 61 in `sale-api`, 84 in `order-service`.
- The prompt's four tests, through the real listener container, Kafka and Postgres (`PipelineTest`): a duplicate
  delivery is applied once; an out-of-order event is ignored (`EventRecorderTest`, plus every stale move in
  `TransitionsTest`); a poison message lands in the DLQ and the next event is still recorded; stopping the consumer
  mid-batch (500 events, polls of 5) and redelivering everything from offset 0 leaves exactly 500 rows and 500
  processed events. Also: with Postgres paused for 10 s nothing goes to the DLQ and the event is recorded once it is
  back; a paid order past the sale stock is rejected by the backstop and goes to the DLQ, and the error policy is
  pinned attempt by attempt (`PipelineErrorHandlerTest`: an undecodable event or an integrity violation on the first
  attempt, a statement timeout after three retries, Postgres unreachable never); the backstop admits exactly 5 of 20
  concurrent paid inserts at a sale stock of 5; a paid or released event that comes first creates the row; a user can
  hold again after a release but cannot be recorded as paying twice.
- Reconciler (`ReconcilerTest`): records a hold and a payment whose events were lost (the payment with the provider's
  reference), releases a reserved row whose hold ended, refunds a succeeded charge with no order and no hold (and not
  one whose hold is live or paid), releases holds the sweeper missed by more than 10 s but not ones just expired,
  reports invariant drift from one atomic snapshot (0, then -1 after a unit is removed), counts holds it released for
  the sweeper, goes on with the pass when one repair fails (counted), and logs any paid reservation only one side has;
  it reads the provider's charges before holds and paid, so a payment landing mid-pass is never refunded (a test lands
  one exactly between the reads; with the old order it was refunded); repairs only a gap seen on two passes in a row
  as the same kind of gap (a hold gap last pass does not confirm a payment gap now), so an `order.paid` still in Kafka
  is not overwritten with a guessed reference and time (tested); and measures the paid gap reading Redis again after
  Postgres, so a payment recorded mid-pass is no gap (tested). Its deciding is a pure `ReconcilePlan` with its own
  tests; it looks statuses up in one query per pass.
- Each of these was broken on purpose and its tests failed: the duplicate check, the backstop, the backstop's advisory
  lock, released overriding paid, the transient-error rule (once the test's database timeouts were short enough for
  retries to happen inside the outage; at first they were not, and the mutation survived), the refund guard for live
  holds, the release of stale reserved rows, the per-repair catch, and the integrity-violation rule (the handler test,
  not the end-to-end one, catches that).
- Found on the way: `sale:paid` held the order id, which can't be traced to its reservation (now the reservation id,
  approved); the reconciler's first pass raced the sweeper and warned about holds it had not missed (now a 10 s
  grace); a concurrent insert of the same reservation would have been an integrity violation (now `ON CONFLICT DO
  NOTHING` and a retryable concurrency failure), so integrity violations can go straight to the DLQ; container starts
  that failed were rootless Docker failing to map a host port (`RootlessKit PortManager.AddPort(): listen tcp4
  0.0.0.0:33670: bind: address already in use`), here once a dozen test containers were up; the order-service health
  test now shares `PaymentHttpTest`'s context, three containers fewer, and every test container now gets three start
  attempts (`withStartupAttempts(3)`); the suite passed after that, though no run has yet shown a retry saving a
  start.

## M6 verification (2026-11-27)

- Check, on a fresh `docker compose up --build` from empty volumes with `--scale sale-api=3 --scale waiting-room=2`
  (`GATEWAY_PORT=8088`: Gitea holds 8080 on this machine), after the code review's fixes: `scripts/check-gateway.sh`
  passed all 15 checks. An unauthenticated reserve gets 401 `{"error":"invalid_token"}` at the gateway, and pay, a
  forged token and a queue token get 401 too; an admitted user joined, was admitted, reserved and paid through the
  gateway. Also: the sale page is served; `GET /sale` is fetched once then cached, and a query string does not bypass
  the cache; a burst of 60 joins from one IP is rate limited (429); `/internal/*`, `/webhooks/*` and `/actuator/*` are
  not routed (404); only the gateway publishes a host port (`docker compose ps` showed it on 127.0.0.1:8088, the
  127.0.0.1 default `ComposeFileTest` pins). `scripts/check-record.sh --events` passed afterwards. Probes: with
  sale-api stopped, `GET /sale` answered 200 from the cache, `X-Cache: STALE`, logged `cache=STALE`; ten pays with a
  valid token opened no new connection to waiting-room (keep-alive held), while rejected tokens still close some (not
  a hot path).
- `./mvnw verify` green: 39 tests in `common` (with the new `ComposeFileTest`), 48 in `waiting-room`, 61 in
  `sale-api`, 86 in `order-service`. `ComposeFileTest` failed when sale-api was given a published port.
- Found on the way: the token check's subrequest went out as the original POST, and with a Host header `waiting_room`
  that Tomcat rejects (a location with its own `proxy_set_header` lines inherits none from the server, so nginx sends
  the upstream's name): every reserve got 503 until the upstreams were named like the services and the subrequest sent
  GET. The same inheritance had dropped its keep-alive header (found in review; set again). The gateway's healthcheck
  called `localhost`, which resolved to IPv6 (now 127.0.0.1). `location = /sale`, having its own `add_header`, had
  dropped the security headers (now one included file).

## Security audit, end of M6 (2026-11-27)

- Scope: every class in `docs/SECURITY.md`, the whole repo, at the M6 commit on branch `m6-gateway` (on main
  `cc4b1e2`; its final id is the one merged). Design pass: the gateway is the only way in; a token and a userId travel
  join (`X-User-Id`, read only there) → queue token → access token → reserve and pay, where the gateway and then each
  service verify it and take the user from `sub`. The invariants in `CLAUDE.md` still hold for the M6 change, which
  only routes and limits.
- Scans: gitleaks 8.24.3 (`zricethezav/gitleaks:v8.24.3`) over the whole history: 13 findings in the commits on main,
  all the generic-api-key pattern and all false positives (12 test fixtures with made-up keys, 1 README `curl
  localhost:8082/actuator/health`), recorded in `.gitleaksignore` with their reasons; the two such lines in the M6
  commit carry an inline `gitleaks:allow` with the reason (fingerprints name a commit, which an amend changes); rerun:
  no leaks. OWASP dependency-check: not run, by the user's decision (it needs the NVD database, slow without an API
  key); open for the M8 audit.
- 1 Authentication: two findings, accepted by the user for the lab (F2, F8). Otherwise checked, nothing found:
  HMAC-SHA256 compared in constant time; `typ`, `sub` and `exp` checked; a queue token is refused as an access token
  at the gateway (probed by the check script) and in each service; `WR_SECRET` and `PAYMENT_WEBHOOK_SECRET` have no
  default outside Compose, and a service without them does not start.
- 2 Access control: checked, nothing found (reserve and pay rejected without a valid token at the gateway, 401, and
  again in sale-api and order-service; an `X-User-Id` header on reserve through the gateway was ignored, the hold went
  to the token's user; `/internal/*`, `/webhooks/*`, `/actuator/*` not routed).
- 3 Resource exhaustion: two findings fixed (F1, F7), one accepted by the user for the lab (F6). Otherwise: per-IP
  `limit_req` on every route, request bodies capped at 1 KB (a 4 KB body got 413), 5 s for a client to send its
  request and 10 s to read the answer, and a timeout on every outbound call (gateway 2/5/10 s, Redis 1 s, Kafka 1 s
  and 100 ms, Postgres 2 s and 5 s, order-service 5 s, webhooks 5 s).
- 4 SQL injection: checked, nothing found (every statement in main code is a static string with bound parameters).
- 5 Integrity: one finding, open for production (F3). Otherwise: consumers decode events into validated records and
  act through the transitions on the stored state, and the backstop rejects paid orders past the sale stock; JSON
  only; the webhook is authenticated before it is read.
- 6 Secrets and failing safe: one finding, accepted for the lab (F4). Otherwise: no tokens or secrets in log calls or
  error bodies, secrets masked in config `toString`, the gateway's access log has no Authorization header, and an
  unreachable token check answers 503 (fails closed).
- 7 Hardening: one finding, fixed (F5); see also F3. Java services run as `app`, the gateway as uid 101; only the
  gateway publishes a port, and every service has a memory limit (`ComposeFileTest`); the gateway hides its version.
- 8 Supply chain: one finding, open (F10); dependency-check not run (see Scans). Images and the Maven wrapper are
  pinned.
- 9 Cryptography: checked, nothing found (reservation, event and order ids from `UUID.randomUUID()` or derived from
  one; HMAC keys at least 32 bytes; the mock's outcome draws use `ThreadLocalRandom`, which decides nothing
  security-relevant).
- 10 Logging and alerting: one finding, open for M8 (F9).
- Findings, by who can trigger them, then cost:
  - F1 (anyone, availability; class 3), fixed: `GET /sale?anything` bypassed the 1 s cache, one request per distinct
    query string to sale-api (four queries, four MISSes). The cache key is now the path; the check script covers it.
  - F6 (anyone, availability; class 3), accepted by the user for the lab (2026-11-27): join is open to any `X-User-Id`
    (the lab's identity, SPEC.md), limited per IP; many IPs can grow `wr:users` (about 1 GB at 10M users). Production:
    real authentication (SPEC.md).
  - F7 (anyone, over time, availability; class 3), fixed at the user's decision: `processed_events` and the mock's
    `mockpay:*` keys only grew. The reconciler now forgets event ids older than 15 days (Kafka keeps an event up to 14
    days by default: 7 days' retention, deleted by whole 7-day segments), and the mock's keys expire after 7 days; a
    test covers each.
  - F5 (anyone on the LAN, exposure; class 7), fixed at the user's decision: the gateway published on every interface.
    It now binds to `GATEWAY_BIND`, 127.0.0.1 by default; `ComposeFileTest` pins that and failed without it.
  - F2 (anyone on the network path, token theft; class 1), accepted by the user for the lab (2026-11-27): no TLS at
    the edge, so tokens travel in clear. Production: terminate TLS at the gateway.
  - F4 (anyone who reads the repo and reaches the gateway, forged tokens and webhooks; class 6), accepted by the user
    for the lab (2026-11-27): `docker-compose.yml` carries lab-only defaults for `WR_SECRET`, `PAYMENT_WEBHOOK_SECRET`
    and `POSTGRES_PASSWORD`, so a token for any user can be signed; since F5 the gateway is reached from this machine
    only. Anything but the lab sets them in `.env`.
  - F8 (an admitted user, fairness; class 1), accepted by the user (2026-11-27), as the spec's status rule has it: a
    24 h queue token lets an admitted user mint fresh 5 min access tokens all day (noted in M2). Production: stop
    issuing a new access token while one is still valid.
  - F3 (only a compromised service, oversell or a corrupted record; class 5), open for production, by the user's
    decision (2026-11-27): Redis, Kafka and Postgres take any client on the Compose network (no Redis AUTH, Kafka
    PLAINTEXT without ACLs). A compromised container could change stock or forge events. Production: authentication
    and ACLs on each, separate networks.
  - F10 (whoever controls an image tag upstream, code running in a container; class 8), open, by the user's decision
    (2026-11-27): images are pinned by tag, not digest, so a re-tagged image would be pulled unnoticed. Fix: pin by
    digest; test: a static check that every `image:` carries `@sha256:`.
  - F9 (no attacker of its own: any of the above goes unnoticed for longer; class 10), open for M8, by the user's
    decision (2026-11-27): no alerts yet on bursts of 401 or 429 or on DLQ messages, and no trace id across services
    and Kafka headers. Fix and test in M8 (alert rules, a trace id asserted across a reserve).

## M7 verification (2026-11-27)

- Check, `loadtest/run.sh` from empty volumes (3 sale-api, 2 waiting-room), 10,000 virtual users against 100 units
  after a 45 s warm-up, on the final code and scripts: exit 0. Every post-run check passed (paid 100 = `SALE_STOCK` in
  Postgres and Redis, stock 0 and stock + holds + paid = 100, no user with two reservations at once or two orders,
  positions 1 to 10,300 none skipped, every reservation's user admitted, at most 340 positions out of queue order
  within a tolerance of 900, Redis and Postgres agree), k6's non-latency thresholds held (no 5xx, 429 or timeout in
  807,919 requests; no unexpected answer among the 804,031 judged per route, in either scenario; no negative stock
  seen), and N5 held at the gateway: p99 0 ms for `GET /sale`, 16 ms for status, 72 ms for reserve. N3: 99.84% of the
  users' requests never reached sale-api. Numbers, peaks, the spread over six runs and the cold start:
  `loadtest/RESULTS.md`.
- Decided by the user: the run raises the per-IP rates and bursts (every virtual user shares one IP); k6 runs capped
  at 2 cores; queue order is checked exactly for admission and within the delay of polling for reservation order; N5
  is judged by the gateway's own timings, since k6 on 2 cores adds up to a second to what it measures (at the gateway
  `GET /sale` p99 is under 1 ms, k6 sees about 1 s). k6's latency thresholds are reported as the client's view and
  cross; its other thresholds must hold. ADR 0007.
- Cold start (`WARMUP=0s`): every check passed and N5 held at the gateway, reserve at p99 226 ms against 300.
- Each check was seen failing on planted data, then passing once it was restored: sale:stock at -5, a paid count of
  101, a repeated queue position, admission past the last position, admission at 50 behind 70 reserving users (with
  the waiting room stopped, or the admitter moves the cursor on), a second active reservation for a paid user, a
  reserving user's position removed (the queue and order checks), and a queue-order tolerance of 30 against 290
  positions out of order. `run.sh` failed on a summary with the stock threshold crossed; `edge-latency.sh` failed with
  a 200 ms reserve limit against the cold run's 226 ms. `./mvnw verify` green (39, 48, 61, 86 tests);
  `ComposeFileTest` covers the k6 service. `scripts/check-gateway.sh` passes all 15 checks at the default limits on
  the final code.
- Publish wait: on a cold run, 8 of 210 events (4%) were not confirmed within the 100 ms reserve waits; they were
  republished from `sale:retry` and none was lost. 100 ms stays: reserve's p99 stays well inside its 300 ms.
- Found on the way, all fixed: nginx's 1,024 connections per worker (now 16,384, `gateway/nginx.conf`); the gateway's
  memory (90 MB of 128 MB, now 256 MB); the unbuffered access log; the fixed bursts, which cap one IP per millisecond
  at any rate (now `GATEWAY_BURST_*`, user-approved; my claim in M6 that a raised rate made them irrelevant was
  wrong); k6 out of memory at 4 GB while summing up (now 8 GB); Go in k6 throttled by its CPU limit (now
  `GOMAXPROCS=2`).

## M8 verification (2026-11-27)

- Check, `loadtest/chaos.sh` on a fresh stack (3 sale-api, 2 waiting-room, 2 order-service), 10,000 users at the
  design stock with slow admission (`SALE_STOCK=10000`, `ADMIT_PER_SEC=50`; decided by the user), on the final code:
  exit 0. The stock invariant held after every action, read atomically while users kept buying: 8,393 + 26 + 1,581,
  5,030 + 36 + 4,934, and 2,438 + 27 + 7,535, each = 10,000; no user saw a negative stock. Every post-run check
  passed, the DLQ empty and Redis and Postgres in agreement; 8,680 units sold; no container restarted. The dashboard
  showed each event: a mark per action (a failed mark fails the run); gateway 503s through the redis restart;
  sale-api's replicas 3 → 2 → 3; the consumer backlog rising through the postgres pause (to 10,797 in an earlier run)
  and draining. Details: `docs/CHAOS.md`.
- Decided by the user: Grafana on 127.0.0.1 only, with an anonymous viewer; the gateway measured from its own log
  through a syslog exporter; trace ids in logs with no tracing server; Prometheus rules with no Alertmanager, each
  unit-tested with promtool; the chaos load; Trivy in place of dependency-check; the per-replica cap on the gateway;
  the chaos run reports the measured order without judging it. ADR 0008.
- Metrics (SPEC.md, M8): queue depth (`waiting_room_queue_waiting`), the admitted cursor and its rate, reserve
  outcomes (`sale_api_reserves_total{outcome}`), stock (`sale_api_stock`), consumer backlog
  (`order_service_consumer_backlog`, from the broker), DLQ count. 21 alert rules, each naming its `docs/RUNBOOK.md`
  section and each with a promtool test (`scripts/check-alerts.sh`, which also checks the runbook links). A trace id
  travels from a request through sale-api to order-service and in Kafka headers (shown on the stack: one reserve and
  pay, the same trace id on `reservation.created` and `order.paid`).
- The M7 load test on the M8 stack (`loadtest/run.sh`): exit 0, N5 held at the gateway (p99 0 ms for `GET /sale`, 40
  ms status, 221 ms reserve, with 2 order-service), no unexpected answer in 794,383 requests, the DLQ empty.
- `./mvnw verify` green: 40 tests in `common`, 52 in `waiting-room`, 65 in `sale-api`, 89 in `order-service`. Each new
  test was seen failing first: the reserve-outcome and queue gauges against their pre-change code, the traceparent on
  order-service calls (without the injection) and on events (with Kafka observation off), the backlog with the
  earliest-offset rule broken, the Compose test with Grafana on every interface, an alert rule with its threshold
  raised, the runbook-link check with an anchor renamed, the record check with a row deleted, both
  cluster-id warm-up tests with the warm-up's branch removed, and the DLQ check with a message put in the DLQ.
  `scripts/check-gateway.sh` passes all 15 checks, now allowing Grafana's port.
- Found on the way, all fixed, in the order the runs showed them:
  - `docker compose run k6` (and `up` of a single service) recreates its dependencies unscaled after the Compose file
    changed; k6 now runs with `--no-deps`.
  - The journey started a new user on every failed join, a join storm; it now retries as the same user after 1 to 3 s.
  - The Kafka client's lag metric reads 0 while the consumer is stuck; order-service now reads the backlog from the
    broker.
  - The record check failed on a reservation the reconciler had correctly recorded after its event was lost; it now
    checks that every created event has a row.
  - The order check counted second reservations; it uses each user's first.
  - waiting-room crash-looped after the redis restart, out of memory five times per replica: the gateway now caps each
    replica at `GATEWAY_MAX_CONNS` (256). The JVMs' heap share went from 75% to 60% on the way; that alone didn't stop
    it.
  - Traced Kafka sends fetched the cluster id on the first send of a sale, under a lock: the event delivery's warm-up
    fetches it before traffic.
  - Grafana downloaded and installed unpinned plugins about a minute after each fresh start, which took most of a core
    during the sell-out and pushed reserve's p99 to 379 to 447 ms. Plugin downloads are off.
- Correction: the M6 and M7 Checks and runs had 1 order-service; SPEC.md scales it to 2, as M4 and M5 ran. The scale
  command (CLAUDE.md, the load-test scripts) had dropped it. The final M8 runs above have 2, and the M7 load test
  passes with 2 (`loadtest/RESULTS.md`, On the M8 stack).
- Correction: M4 to M7 recorded 68 tests in `sale-api`; there were 61. The count summed every report in `target/`,
  where earlier builds had left reports of renamed test classes (counted from clean builds of 1efec56 and fa0bfe1).
  Corrected above in this commit.

## Security audit, end of M8 (2026-11-27)

- Scope: every class in `docs/SECURITY.md`, the whole repo, at the M8 commit on branch `m8-observability` (on main
  `fa0bfe1`). Design pass: M8 adds what watches the stack. Prometheus, the exporter and Grafana sit on the Compose
  network; Grafana is the one new published port, on 127.0.0.1, its dashboard readable without a login. Each service's
  `/actuator/prometheus` is served on the Compose network only, and the gateway routes no `/actuator`. Trace ids
  travel in `traceparent` headers between the services and in Kafka records. The invariants in `CLAUDE.md` held
  through the chaos run (`docs/CHAOS.md`).
- Scans:
  - gitleaks 8.24.3 over the whole history: no leaks (the M6 ignore list stands).
  - Trivy 0.76.2 (`aquasec/trivy:0.76.2`) over every image the stack runs, HIGH and CRITICAL, in place of OWASP
    dependency-check (it needs an NVD API key from version 13; the user's decision). Our three images: 3 HIGH each at
    first, in the Kafka client's lz4-java and snappy-java, fixed by pinning both in the parent pom; none since. The
    gateway: nginx 1.27.5 had 3 critical and 65 high in OS packages; it moved to nginx 1.30.6, the stable line (the
    user's decision), which has 5 critical and 21 high still waiting on Alpine rebuilds. The others are on their
    newest tags: Postgres 16.16 (2 critical, 99 high), Redis 7.4.12 (1, 38), Grafana 13.2.7 (0, 14), Prometheus
    v3.16.0 (0, 2), k6 2.4.0 (0, 3), Kafka 3.9.2 (7, 69), and the log exporter v1.11.0, built with an old Go (4, 40).
    The user accepted these until upstream rebuilds (G1), rescanned each audit.
- 1 Authentication: checked, nothing new (the M6 findings F2 and F8 stand). Grafana's admin login has a lab default
  (G3).
- 2 Access control: checked. The gateway still routes no `/actuator`, `/internal` or `/webhooks`; the metrics
  endpoints are reachable on the Compose network without a login (folded into F3). Grafana's anonymous role is Viewer:
  it can read the dashboard and query Prometheus, nothing else (the user's decision).
- 3 Resource exhaustion: one finding fixed (G2). Otherwise: the access log copy goes over UDP, so a slow or dead
  exporter never blocks nginx; metric labels come from a fixed route map, so a client can't add series; Prometheus
  keeps 7 days.
- 4 SQL injection: checked, nothing found (the only new statement, the backlog's, reads offsets through Kafka's admin
  client; no SQL changed).
- 5 Integrity: checked, nothing new (F3 stands). A client's own `traceparent` was continued, so anyone could choose
  the trace ids in our logs (G4, fixed).
- 6 Secrets and failing safe: one finding, accepted (G3). Logs now carry trace ids, never tokens; a gauge that can't
  read its source reads NaN, never a stale or zero value.
- 7 Hardening: checked. Prometheus runs as nobody, Grafana as uid 472, the exporter as 65534 (its image would run as
  root), all with memory limits; Grafana publishes on 127.0.0.1 only (`ComposeFileTest`).
- 8 Supply chain: one finding fixed (G5), one accepted (G1); F10 (tags, not digests) stands. Every new image is pinned
  by version; the exporter's by an architecture tag (amd64), since its release is per architecture.
- 9 Cryptography: checked, nothing new (trace ids are not secrets; nothing decides on them).
- 10 Logging and alerting: F9 of the M6 audit fixed. Bursts of 401 and 429 and any DLQ message alert
  (`UnauthorizedBurst`, `RateLimitedBurst`, `DeadLettered`), and a trace id travels across the services and in Kafka
  headers. Every alert names its runbook section, and each has a promtool test.
- Findings, by who can trigger them, then cost:
  - G2 (anyone, availability; class 3), fixed: with nothing bounding a replica's requests in flight, a backlog of
    retrying users drove each restarted waiting-room out of memory, five times per replica in the chaos run. The
    gateway now caps each replica at `GATEWAY_MAX_CONNS` (the user's decision); the chaos run since had no restart.
  - G4 (anyone, log integrity; class 5), fixed: the gateway continued a client's `traceparent`, so a client chose the
    trace ids its requests were logged under. It now drops the header; each request starts its own trace at the first
    service.
  - G3 (anyone who reads the repo and reaches localhost, the dashboard's settings; class 6), accepted by the user for
    the lab (2026-11-27): Grafana's admin password has a lab default in `docker-compose.yml`
    (`GRAFANA_ADMIN_PASSWORD`), like F4.
  - G5 (whoever controls a plugin on grafana.com, code in the Grafana container; class 8), fixed: Grafana 13
    downloaded and auto-updated unpinned plugins at every fresh start. Plugin preinstall and auto-update are off; the
    bundled Prometheus source is used.
  - G1 (whoever can reach a vulnerable package; class 8), accepted by the user (2026-11-27): the high and critical
    findings in third-party images already on their newest tags, listed under Scans. Most are in OS packages the
    services don't call; the exporter's old Go is reachable only from the Compose network.
  - The M6 findings: F9 fixed (above). F2, F4, F6 and F8 stay accepted for the lab; F3 and F10 stay open, by the
    user's decision.

## Acceptance (2026-11-27)

- Acceptance criteria (SPEC.md, Testing): each met, by the run that shows it.
  - Paid never past `SALE_STOCK`, and stock + holds + paid = `SALE_STOCK` at every check: the post-run checks of every
    M7 and M8 run, and the atomic check after each chaos action.
  - No user with more than one reservation or order: one active reservation and one order per user in every post-run
    check.
  - Admission order: exact (every reserving user admitted, positions gap-free); reservation order within the delay of
    polling, 3 s of admissions, not the admission step size (CLAUDE.md, Rulings; ADR 0007).
  - 99% stopped before the stock gate at 10,000 users: 99.84% to 99.94% never reached sale-api
    (`loadtest/RESULTS.md`).
  - p99 at the default load, judged at the gateway (CLAUDE.md, Rulings): `GET /sale` under 1 ms, reserve 44 to 290 ms
    across the runs, on the lab machine in `loadtest/RESULTS.md`.
  - Restarting redis, killing a sale-api replica and pausing postgres for 30 s never broke the invariants:
    `docs/CHAOS.md`.
  - Postgres matches Redis after the reconciler runs, and the DLQ is empty in a normal run: `scripts/check-record.sh
    --events` after every run, and the DLQ check (added in M8) empty in the final load test (`loadtest/run.sh`).

## Open items

- Security audits: F3 and F10 are open, and F2, F4, F6, F8, G1 and G3 accepted for the lab (see the audits above).
  Trivy rescans every image at each audit; the log exporter is to be rebuilt with a current Go or replaced before
  production (G1).
- Once, at the start of an M7 run, 19 of the warm-up's 300 simultaneous joins got 503: the gateway timed out (2 s)
  connecting to a waiting-room replica. Not seen in the three full runs after it, or in ten bursts of 300 joins on a
  freshly restarted gateway, with Tomcat's accept queue at 100 or 1,024 alike. Not seen in the M8 runs either, where
  the gateway now also caps each replica's requests in flight.
- Reserve's p99 at the gateway ranged from 44 ms to 290 ms across six warm M7 runs, against N5's 300 ms: a sell-out
  bunched into one second meets a stock gate the warm-up can't warm. On the M8 stack it was 109 to 115 ms once Grafana
  stopped downloading plugins mid-run (`loadtest/RESULTS.md`).
- Metric names live in the classes that register them (entry jobs, services, config), not in each service's `domain`
  package as CLAUDE.md's layers ask; move them all, old and new, in a commit of their own (agreed in M8).
- A reserve that meets a Redis error reaches Spring's default 500 handler: it fails closed, but answers 500 with
  Spring's error body, not 503 `{"error":"unavailable"}` (docs/CHAOS.md, Open).
- ArchUnit layer test: in all three services (since M2, M3, M4).
- Service health: `waiting-room` and `sale-api` cover Redis (M2, M3); `order-service` covers Redis and Postgres
  (M4, M5). Kafka has no Spring Boot health indicator, and sale-api stays healthy without Kafka on purpose (events
  wait in `sale:retry`). With Postgres down, order-service reports DOWN while payments keep working.
- Every metric is served at `/actuator/prometheus` since M8 and scraped by Prometheus; the periodic jobs'
  last-completed gauges have alerts, and each alert its runbook section.
- Events lost with no retry left (`shortcut:` in `EventDelivery`, counted as `events.lost` where the
  process lives to count it): one popped from `sale:retry` by an instance that crashes before sending it; one whose
  publish fails while Redis is down too; one whose instance dies within the 100 ms it waits for the broker's ack. The
  reconciler recreates the record from Redis within two of its passes, about 60 s (since M5).
- Publish wait (100 ms) at a cold start: on freshly started sale-api replicas, the first burst of 50 parallel reserves
  had 18 to 50 of 100 sends unconfirmed within 100 ms (warm or fresh broker alike; 50 before the producer warm-up at
  startup was added). Those events went to `sale:retry` as well, so the topic held duplicates: 118 to 150 events,
  always exactly 100 distinct `eventId`s, none lost. Measured in M7: 4% of events on a cold 10,000-user run; 100 ms
  stays.
- The consumer handles what the producers can send since M5: a `reservation.created` republished after the same
  user's `order.paid` (fills the expiry only), the same event twice (skipped by `eventId`), and a
  `reservation.released` (`refunded`) after the sweeper's (`expired`) (ignored as stale).
- The mock provider settles pending charges from an in-process timer (`shortcut:` in `MockPaymentProvider`): a pending
  charge whose replica dies first stays pending, its hold expires, and the sweeper returns the unit. A real provider
  settles on its own side.
- Since M5 the reconciler refunds a succeeded charge that has no order and no hold (the mock's webhook gave up after
  three attempts and the hold expired), within 30 s.
- Redis command and connect timeouts are 1 s in every service (sale-api since M3, waiting-room and order-service
  since M4; Lettuce's default is 60 s).
