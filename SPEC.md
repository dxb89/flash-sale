# Flash Sale System: Build Spec for Claude Code (Java, Docker Compose)

Nov 25, 2026 · @Bach Do Xuan

## Goal and how to use this doc

Build a flash sale system in Java that sells 10,000 units to a very large crowd with no overselling and strict first-come, first-served order, running locally on Docker Compose as a home lab that imitates production.

How to use this doc with Claude Code:

1. Put this doc in the repo root as `SPEC.md` (export it as Markdown) and start Claude Code there.
2. Paste the prompt for the current milestone from the Milestones section. Do milestones in order, one per session or branch.
3. Each milestone ends with a runnable check. Do not start the next one until the check passes.

Scope:

- In scope: view the sale item, join a waiting room, reserve one unit for a limited time, pay for it, release unpaid holds.
- Out of scope: product catalog or search, shipping, returns, customer-requested refunds, order history, admin tools for creating sales (the sale is seeded from config).
- Lab scale: simulate about 10,000 users against 100 units by default. The design targets 10M users and 10K units, and the code must not depend on the smaller lab numbers.

## Requirements

The hard requirements are no oversell and first-come, first-served order under a 10M-user spike for 10K units.

Functional:

- **F1** A user can view the flash sale item: details, price, status (upcoming, live, sold out) and approximate remaining stock.
- **F2** While the sale is live, a user admitted from the waiting room can reserve one unit. The hold lasts a limited time (default 10 minutes).
- **F3** A user holding a reservation can pay and complete the purchase. If the hold expires or payment fails, the unit returns to the pool.

Non-functional:

- **N1 No oversell:** reserved plus sold never exceeds 10,000, even under crashes and retries.
- **N2 First come, first served:** order is decided by waiting-room position, then by arrival at the atomic reservation step.
- **N3 Spike tolerance:** at least 99% of requests are rejected or queued cheaply at the edge, before the Sale API or Redis stock gate.
- **N4 Idempotency:** reserve and pay calls are safe to retry. One reservation per user.
- **N5 Latency:** p99 under 100 ms for reads and under 300 ms for reserve, measured in the lab at the default load.
- **N6 Durability:** every reservation and order ends up in Postgres, exactly once, even if Kafka or the DB is briefly down.
- **N7 Observability:** metrics for queue depth, admitted rate, reserve success and reject counts, stock remaining, consumer lag.

## Architecture and request flows

Users pass the gateway, wait in the queue, reserve in Redis, and the result flows through Kafka into Postgres.

### At a glance

```mermaid
flowchart LR
  users(["Users"]) --> edge["Gateway<br/>the only way in"]
  edge --> queue["Waiting room<br/>who goes next"]
  edge --> sale["Sale API and order service<br/>reserve and pay"]
  queue --> redis[("Redis<br/>decides who wins")]
  sale --> redis
  sale --> kafka[["Kafka<br/>carries each result"]]
  kafka --> pg[("Postgres<br/>keeps the record")]
  watch["Prometheus and Grafana<br/>watch it all"] -.-> edge
  watch -.-> sale
```

### In detail

```mermaid
flowchart LR
  user(["Browser or k6"])
  operator(["Operator's browser"])

  subgraph compose["Compose network (only the gateway publishes a port, and Grafana on localhost)"]
    gw["Nginx gateway :8080<br/>static page, 1 s cache on GET /sale,<br/>limit_req, auth_request"]
    wr["waiting-room x2<br/>join, status, admitter"]
    sa["sale-api x3<br/>view, reserve, pay entry"]
    os["order-service x2<br/>payment, sweeper, reconciler,<br/>consumer, mock provider"]
    redis[("Redis<br/>stock gate and queue state<br/>appendfsync always")]
    kafka[["Kafka<br/>flash-sale.orders, 12 partitions<br/>+ flash-sale.orders.dlq"]]
    pg[("Postgres 16<br/>reservation, orders,<br/>processed_events")]
    gm["gateway-metrics<br/>access log as metrics"]
    prom["Prometheus<br/>scrapes every 5 s,<br/>alert rules"]
    graf["Grafana :3000<br/>dashboard, 127.0.0.1 only"]
  end

  user -->|HTTP| gw
  gw -->|"/queue/*"| wr
  gw -.->|"auth_request: /internal/verify"| wr
  gw -->|"/sale, /sale/reserve, /sale/pay"| sa
  wr <-->|"wr:* (join, admit scripts)"| redis
  sa <-->|"reserve script, sale:retry"| redis
  sa -->|"POST /internal/pay"| os
  os <-->|"pay confirm, release scripts"| redis
  sa -->|"reservation.created"| kafka
  os -->|"order.paid, reservation.released"| kafka
  kafka -->|"group order-writers"| os
  os -->|"Flyway, idempotent writes"| pg
  gw -.->|"access log, syslog"| gm
  prom -.->|"/actuator/prometheus"| wr
  prom -.->|"/actuator/prometheus"| sa
  prom -.->|"/actuator/prometheus"| os
  prom -.->|"/metrics"| gm
  graf -->|PromQL| prom
  operator -->|HTTP| graf
```

Only the gateway is exposed, and Grafana's dashboard on localhost. The Order service also reads and writes Redis holds for payment, expiry and reconciliation.

### Request flows

1. **Join:** the browser loads the static sale page, calls `POST /queue/join`, then polls `GET /queue/status` with jitter until admitted and receives an access token.
2. **Reserve:** `POST /sale/reserve` passes the gateway's token check. The Sale API runs the reserve Lua script, publishes `reservation.created`, and returns the hold with its expiry.
3. **Pay:** `POST /sale/pay` goes to the Order service, which confirms the hold in Redis, calls the payment provider, and publishes `order.paid`.
4. **Expire:** the sweeper returns unpaid holds to stock and publishes `reservation.released`.
5. **Record:** the Order service consumes events and writes `reservation` and `orders` rows to Postgres idempotently.

## Tech stack and repo layout

One language (Java 21) and one build (Maven multi-module) across all services, so shared code such as token signing and event types lives in one place.

| Concern | Choice | Notes |
| --- | --- | --- |
| Language and runtime | Java 21 | Virtual threads on for all HTTP servers |
| Framework | Spring Boot 4.2 (webmvc, actuator) | Use `spring.threads.virtual.enabled=true` |
| Build | Maven, multi-module | Parent pom pins versions |
| Redis client | Spring Data Redis with Lettuce | Lua scripts via `DefaultRedisScript` |
| Messaging | Spring Kafka | Broker: Apache Kafka 3.x in KRaft mode (single node) in Compose |
| Database | PostgreSQL 16 with Flyway | Migrations in `order-service/src/main/resources/db/migration` (Flyway's default location; Flyway's lock makes concurrent replicas safe) |
| Edge | Nginx | Static page, 1 s cache on `GET /sale`, `limit_req`, `auth_request` |
| Tests | JUnit 5 and Testcontainers | Real Redis, Postgres and Kafka in tests |
| Load test | k6 | Scripts in `loadtest/` |
| Metrics | Micrometer, Prometheus, Grafana | Added in the last milestone |

Repo layout:

```
flash-sale/
  pom.xml                  parent pom
  common/                  token signing, event records, Redis key names
  waiting-room/            Spring Boot service
  sale-api/                Spring Boot service (view, reserve, pay entry)
  order-service/           Spring Boot service (Kafka consumer, DB, payment, sweeper); owns the Flyway SQL
  gateway/nginx.conf       edge config and static sale page
  loadtest/                k6 scripts
  docker-compose.yml
  SPEC.md                  this document
```

## Service APIs and behavior

Users are identified by an `X-User-Id` header in the lab, read only by `POST /queue/join`. Replace it with real auth later. All tokens are HMAC-SHA256 signed (`body.mac`, base64url), with a `typ` field (`queue` or `access`), a `sub` field (the userId) and an `exp` timestamp. Every call after join takes the userId from the verified token's `sub`, never from a header, so an admitted user cannot act as someone else.

| Service | Endpoint | Behavior |
| --- | --- | --- |
| waiting-room | `POST /queue/join` | Idempotent per user. Returns `{token, position}`. `X-User-Id` must be 1 to 64 letters, digits, `-` or `_`; anything else gets 400 `invalid_user_id`. Position from Redis `INCR`, kept in a hash so a refresh keeps the same position. |
| waiting-room | `GET /queue/status` (Bearer queue token) | If `position <= admitted`: returns `admitted` plus a 5 minute access token. Else `waiting`, with `ahead` and an ETA. The admitted cursor is cached 200 ms per instance. |
| waiting-room | `GET /internal/verify` | Used by Nginx `auth_request`. 200 if the Bearer access token is valid, else 401. |
| waiting-room | admitter (scheduled) | Every 250 ms each instance tries `SET wr:tick NX PX 900`. The winner advances `wr:admitted` by `ADMIT_PER_SEC`, capped at the last joined position. |
| sale-api | `GET /sale` | Returns `{item, price, currency, status, stock}`: status `upcoming`, `live` or `sold_out`, stock approximate. Cacheable for 1 s. No auth. |
| sale-api | `POST /sale/reserve` (access token, `Idempotency-Key` of 1 to 64 letters, digits, `-` or `_` required, else 400 `invalid_idempotency_key`; before `SALE_START_AT`, 409 `not_started`) | Runs the reserve Lua script. Returns 201 `{reservationId, expiresAt}`, 409 `sold_out`, or 409 `already_reserved` with the existing `{reservationId, expiresAt}`. A retry with the same `Idempotency-Key` gets the original 201 response again. Publishes `reservation.created` only for a new reservation. |
| sale-api | `POST /sale/pay` (access token) | Checks the token, then forwards it to order-service (`ORDER_SERVICE_URL`, 5 s timeout). 200 `{orderId}`, 202 `{"status":"pending"}` while the provider decides, 410 `expired`, 402 `payment_failed`, 503 `payment_unavailable` when order-service does not answer. Safe to repeat: a repeat learns a pending outcome, a repeat after success gets the same `orderId`, and a repeat after a decline answers 402 `payment_failed` for as long as a hold lasts (`HOLD_TTL_S`), then 410. |
| order-service | `POST /internal/pay` (the user's access token, forwarded by sale-api and verified again) | Checks the hold, calls the payment provider with the reservation id as idempotency key, marks paid, deletes the hold. Publishes `order.paid`, or releases the hold on failure. |
| order-service | `POST /webhooks/payment` (signed: `X-Payment-Signature`, HMAC-SHA256 of the body with `PAYMENT_WEBHOOK_SECRET`) | Provider result for ambiguous payments. A success that arrives after the hold was released is refunded through the provider (`refund(idempotencyKey)`); the user gets no unit. Lab uses a mock provider inside order-service with configurable delay and failure rate. |
| order-service | sweeper (scheduled) | Every second, pops expired holds and runs the release Lua script. Publishes `reservation.released`. |

Rules that must hold:

- `/sale/reserve` and `/sale/pay` reject any request without a valid access token. Nginx checks it first, and the service checks again.
- One reservation per user. A second reserve returns the existing one with 409 `already_reserved`.
- Once the stock gate says sold out, each Sale API instance sets a local sold-out flag for 1 s and rejects without running the stock gate; a user with a claim still gets the script's answer through read-only lookups (a retry with the `Idempotency-Key` of a reserve that won gets its original 201; a user who holds or paid gets `already_reserved`). After the second it asks the gate again, so units returned by expired holds are sold.

## Data model, Redis keys and Lua scripts

Redis is the live source of truth during the sale. Postgres is the durable record, filled asynchronously. Redis runs with `appendfsync always`: with the default `everysec`, a restart can lose up to a second of reserves, putting units already handed out back into stock and overselling them.

Redis keys:

| Key | Type | Purpose |
| --- | --- | --- |
| `wr:seq` | integer | Last queue position handed out |
| `wr:users` | hash | userId to queue position (makes join idempotent) |
| `wr:admitted` | integer | Highest position admitted so far |
| `wr:tick` | string with TTL | One admitter wins per second |
| `sale:stock` | integer | Units left. Preloaded to 10,000 at startup |
| `sale:hold:{userId}` | string with TTL | The reservationId. Its existence means the user holds a unit |
| `sale:holds` | sorted set | reservationId and userId scored by expiry epoch ms, used by the sweeper |
| `sale:paid:{userId}` | string | The reservation id, set once paid (the order id is derived from it), so a user cannot reserve again, a repeated pay gets the same order, and the reconciler can rebuild a lost paid order |
| `sale:paid-count` | integer | Paid users, counted by the pay-confirm script, so stock, active holds and paid can be read in one atomic step |
| `sale:payfail:{userId}` | string with TTL | The reservation id of the user's last declined payment, kept for `HOLD_TTL_S`, so a repeat pay answers `payment_failed` |
| `mockpay:charge:{key}`, `mockpay:refund:{key}` | string | Lab only: the mock payment provider's charge and refund per idempotency key, shared by every order-service replica |
| `sale:idem:{userId}:{idempotencyKey}` | string with TTL | `reservationId:expiresAtMs` of the reserve this key created; lives as long as the hold |

Reserve script (atomic). KEYS: stock, `sale:hold:{userId}`, `sale:holds`, `sale:paid:{userId}`, `sale:idem:{userId}:{idempotencyKey}`. ARGV: reservationId, userId, ttlMs, nowMs.

```lua
local prior = redis.call('GET', KEYS[5])
if prior then return {2, prior} end
if redis.call('EXISTS', KEYS[4]) == 1 then return {-2} end
local h = redis.call('GET', KEYS[2])
if h then
  local e = redis.call('ZSCORE', KEYS[3], h .. ':' .. ARGV[2])
  return {-1, h .. ':' .. (e or '')}
end
local s = tonumber(redis.call('GET', KEYS[1]) or '0')
if s <= 0 then return {0} end
local exp = tonumber(ARGV[4]) + tonumber(ARGV[3])
local r = ARGV[1] .. ':' .. string.format('%d', exp)
redis.call('DECR', KEYS[1])
redis.call('SET', KEYS[2], ARGV[1], 'PX', ARGV[3])
redis.call('ZADD', KEYS[3], exp, ARGV[1] .. ':' .. ARGV[2])
redis.call('SET', KEYS[5], r, 'PX', ARGV[3])
return {1, r}
```

Return codes (first element; the second is `reservationId:expiresAtMs` where present): 2 replay of this key's earlier reserve (201, same body, no new event), 1 reserved (201), 0 sold out (409 `sold_out`), -1 already holds (409 `already_reserved` with the existing hold), -2 already paid (409 `already_reserved`). The replay check comes first so a retry gets the original answer.

Release script (sweeper and payment failure). Returns the unit at most once per hold, so a double release cannot inflate stock.

```lua
if redis.call('ZREM', KEYS[3], ARGV[1] .. ':' .. ARGV[2]) == 0 then return 0 end
if redis.call('GET', KEYS[2]) == ARGV[1] then redis.call('DEL', KEYS[2]) end
redis.call('INCR', KEYS[1])
return 1
```

The sorted-set removal is the gate: a unit returns to stock only if the member was still in `sale:holds`, so a double release or a race with payment cannot change stock twice. A hold whose key already expired by TTL is covered, because its member is still in the set until the sweeper removes it. Cover this with a test.

A member still in the set always holds a unit, so once the `ZREM` succeeds the unit goes back; the hold key is deleted only if it is this reservation's. (After a hold key expires by TTL, the user may reserve again before the sweeper runs; that newer hold stays, and the old unit still returns.)

Pay confirm script (KEYS: `sale:hold:{userId}`, `sale:holds`, `sale:paid:{userId}`, `sale:paid-count`; ARGV: reservationId, userId): if `sale:paid:{userId}` already holds this reservation id, return 2 (a repeat). If the hold matches and its `ZREM` succeeds, delete it, set `sale:paid:{userId}` to the reservation id, `INCR` `sale:paid-count`, and return 1; otherwise return 0 (the hold ended: refund). It never touches stock, and its `ZREM` is the same gate as the release script's, so a payment and a release of one hold never both win.

Postgres tables (Flyway `V1__init.sql`):

| Table | Columns |
| --- | --- |
| `reservation` | `id uuid PK, user_id text, status text, expires_at timestamptz, version int`; one `paid` row per user (a partial unique index), since a user may reserve again after a release |
| `orders` | `id uuid PK, reservation_id uuid UNIQUE, status text, payment_ref text, paid_at timestamptz` |
| `processed_events` | `event_id uuid PK, processed_at timestamptz` |

| `sale_settings` | `name text PK, value bigint`: `sale_stock`, written by order-service from `SALE_STOCK` at startup |

A final backstop: a trigger rejects inserting a paid order when `sale_stock` (10,000 at the design target) are already paid. It takes an advisory lock first, so concurrent inserts cannot both pass.

## Kafka event pipeline to Orders DB

Redis decides who wins. Kafka and Postgres record it reliably, with at-least-once delivery and idempotent writes.

Producing:

- Topic `flash-sale.orders`, 12 partitions, keyed by `userId` so one user's events stay ordered. The DLQ topic is `flash-sale.orders.dlq`.
- Event types: `reservation.created` (payload `expiresAt`), `order.paid` (`orderId`, `paymentRef`, `paidAt`), `reservation.released` (`reason`: `expired`, `payment_failed` or `refunded`).
- Every event is a Java record in `common`: `eventId (UUID), type, userId, reservationId, occurredAt, payload`.
- Producer config: `acks=all`, `enable.idempotence=true`, retries on.
- Lab simplification: publish right after the Redis call. If publishing fails, write the event to a Redis list `sale:retry` and a background task republishes it. The reconciler (below) repairs any remaining gap.

Consuming (order-service):

- Consumer group `order-writers`. Commit offsets only after the DB transaction commits.
- One transaction per event: insert into `processed_events` with `ON CONFLICT DO NOTHING`; if nothing was inserted, skip it as a duplicate. Otherwise upsert `reservation` or `orders`, applying only valid transitions (`reserved to paid`, `reserved to released`) and ignoring stale updates.
- Errors split by kind. Transient (Postgres unreachable): retried with backoff until it is back. Permanent (an event that does not decode, the backstop): straight to the DLQ. Anything else: 3 retries with backoff, then the DLQ. Every DLQ send increments a metric.
- If Postgres is down, consumers pause and Kafka holds the backlog. The user-facing flow keeps working because Redis is authoritative during the sale.

Reconciler (scheduled, every 30 seconds in the lab):

- Compare Redis holds and stock against Postgres `reservation` and `orders`. Create missing rows, release stale holds, and log any drift.
- Refund charges that succeeded at the provider but have neither a paid order nor a live hold (every webhook attempt failed and the hold expired), publishing `reservation.released` (`refunded`).
- Check the invariant `stock + active holds + paid orders = 10,000`, reading the three from Redis in one atomic step (a read-only script over `sale:stock`, `sale:holds` and `sale:paid-count`), so a reserve or payment in flight is never counted half. Alert and expose a metric if it breaks. Compare the paid reservations in Postgres with Redis separately, and log any reservation only one side has.

## Docker Compose spec

One `docker-compose.yml` runs the whole stack. Each Java service has a multi-stage `Dockerfile` (Maven build, then a slim JRE 21 image).

| Service | Image or build | Port | Depends on | Notes |
| --- | --- | --- | --- | --- |
| `gateway` | `nginxinc/nginx-unprivileged:1.30.6-alpine` (nginx 1.30 stable, non-root) | 8080 (`GATEWAY_PORT`, on `GATEWAY_BIND`, 127.0.0.1 by default) | waiting-room, sale-api | Static page, 1 s cache on `/sale` (nginx counts whole seconds: up to 2 s), `limit_req` per IP (`GATEWAY_RATE_QUEUE`, `GATEWAY_RATE_RESERVE`, `GATEWAY_RATE_SALE`, bursts `GATEWAY_BURST_*`; 429 `rate_limited`), at most `GATEWAY_MAX_CONNS` requests in flight per replica (503 `unavailable` past it), `auth_request` to `waiting-room /internal/verify` for `/sale/reserve` and `/sale/pay`; `/internal/*` and `/webhooks/*` not routed |
| `waiting-room` | build `./waiting-room` | 8081 | redis | Scale to 2 replicas; `ADMIT_PER_SEC=300` |
| `sale-api` | build `./sale-api` | 8082 | redis, kafka | Scale to 3 replicas |
| `order-service` | build `./order-service` | 8083 | postgres, redis, kafka | 2 replicas; runs consumer, sweeper, reconciler, mock payment |
| `redis` | `redis:7` | 6379 | none | `appendonly yes`, `appendfsync always`; stock gate and queue state |
| `postgres` | `postgres:16` | 5432 | none | Volume for data; Flyway runs from order-service |
| `kafka` | `apache/kafka` | 9092 | none | Single node in KRaft mode, topic auto-create off; create topics in an init container |
| `prometheus` and `grafana` | `prom/prometheus:v3.16.0`, `grafana/grafana:13.2.7` | 9090 internal; Grafana 3000 published on 127.0.0.1 (`GRAFANA_PORT`) | services | Added in the observability milestone: Prometheus scrapes every replica and evaluates the alert rules (no Alertmanager); Grafana shows the provisioned dashboard to an anonymous viewer |
| `gateway-metrics` | `ghcr.io/martin-helmich/prometheus-nginxlog-exporter/exporter:v1.11.0-amd64` | 4040 internal | gateway (syslog) | The gateway's access log as metrics: requests by route name, status and cache status, and nginx's request time |

Conventions:

- All config comes from environment variables with defaults in `application.yml`. Key variables: `WR_SECRET`, `ADMIT_PER_SEC`, `ACCESS_TTL_S`, `HOLD_TTL_S`, `SALE_STOCK`, `SALE_START_AT`, `SALE_ITEM`, `SALE_PRICE`, `ORDER_SERVICE_URL`, the gateway's `GATEWAY_PORT`, `GATEWAY_BIND`, `GATEWAY_RATE_*`, `GATEWAY_BURST_*` and `GATEWAY_MAX_CONNS`, Grafana's `GRAFANA_PORT` and `GRAFANA_ADMIN_PASSWORD`, and the mock provider's `PAYMENT_DELAY_MS`, `PAYMENT_FAILURE_RATE`, `PAYMENT_PENDING_RATE`, `PAYMENT_WEBHOOK_DELAY_MS`, `PAYMENT_WEBHOOK_SECRET`.
- Every service has a healthcheck (Spring Actuator `/actuator/health`) and `depends_on` uses `condition: service_healthy`.
- Scaling by `docker compose up --scale sale-api=3` must work, so services must not bind fixed host ports (only the gateway publishes 8080, and Grafana its dashboard on 127.0.0.1).
- Set memory limits (for example 512 MB per Java service) so lab behavior stays honest. Set `-XX:MaxRAMPercentage=60`: at 75%, waiting-room ran out of memory under the chaos run (docs/CHAOS.md).

## Milestones with ready-to-paste prompts

Eight milestones, each ending in a check you can run. Paste the prompt, let Claude Code finish, run the check, then move on.

### M1. Skeleton and infrastructure

```text
Read SPEC.md. Create the Maven multi-module project (common, waiting-room, sale-api, order-service) on Java 21 and Spring Boot 4.2, with virtual threads enabled. Add docker-compose.yml with redis, postgres and kafka (KRaft, single node) (healthchecks, volumes), a Dockerfile per service, and an init step that creates the Kafka topics. Each service exposes /actuator/health. Do not implement business logic yet.
```

Check: `docker compose up --build` brings every container to healthy.

### M2. Waiting room

```text
Implement the waiting-room service per the Service APIs section: token signing in common (HMAC-SHA256, typ, sub and exp), POST /queue/join (idempotent, Redis Lua), GET /queue/status, GET /internal/verify, and the admitter (SET NX PX tick, advance wr:admitted by ADMIT_PER_SEC capped at wr:seq). Add Testcontainers tests: unique positions under 2,000 concurrent joins, rejoin keeps position, forged and expired tokens rejected, admitted cursor never moves more than ADMIT_PER_SEC per step.
```

Check: tests pass, and with 2 replicas running the cursor still advances once per second.

### M3. Sale API and the stock gate

```text
Implement sale-api: GET /sale and POST /sale/reserve using the reserve Lua script from the Data model section, with Idempotency-Key handling, a local sold-out flag, and a startup step that preloads sale:stock. Verify access tokens by calling the shared verification code in common. Publish reservation.created to Kafka after a successful reserve (retry list on failure). Write a Testcontainers test that fires 5,000 concurrent reserve calls at 100 units and asserts exactly 100 successes and stock 0. Also test that a retry with the same Idempotency-Key gets the original 201 and publishes nothing new, and that the userId comes from the token's sub, not a header.
```

Check: the no-oversell test passes repeatedly (run it 20 times).

### M4. Payment, sweeper and release

```text
Implement order-service payment and expiry: POST /internal/pay with a mock payment provider (configurable delay and failure rate, idempotency key per reservation), the pay-confirm Lua script, release on failure, the sweeper using the release script, and POST /webhooks/payment. Wire sale-api POST /sale/pay to it. Tests: payment success, payment failure returns the unit, expired hold returns the unit exactly once, late payment on an expired hold is refunded through the provider's refund(idempotencyKey) and gives no unit.
```

Check: tests pass, and the invariant stock + active holds + paid = SALE\_STOCK holds after every test.

### M5. Kafka to Postgres pipeline

```text
Implement the Kafka consumer in order-service per the Kafka section: Flyway V1 migration, idempotent processing via processed_events, valid state transitions only, offset commit after the transaction, retries then DLQ, and the reconciler job. Tests with Testcontainers: duplicate event is applied once, out-of-order event is ignored, poison message lands in the DLQ, killing the consumer mid-batch loses nothing.
```

Check: after a full reserve and pay run, Postgres rows match Redis state exactly.

### M6. Edge gateway

```text
Add the Nginx gateway: serve a static sale page, proxy /queue/*, /sale and /sale/*, cache GET /sale for 1 second, rate limit per IP with limit_req, and use auth_request against waiting-room /internal/verify for /sale/reserve and /sale/pay. Only the gateway publishes a host port (8080). Make docker compose up --scale sale-api=3 --scale waiting-room=2 work.
```

Check: unauthenticated reserve returns 401 at the gateway, and an admitted user can reserve and pay through port 8080.

### M7. Load test and invariants

```text
Write k6 scripts in loadtest/: a user journey (join, poll status with jitter, reserve, pay) ramping to 10,000 virtual users against 100 units, with thresholds on p99 latency. Add a script that, after the run, checks Redis and Postgres: paid orders never exceed SALE_STOCK, no user has two reservations, stock is never negative, and queue order matches reservation order for admitted users. Produce a short results summary in loadtest/RESULTS.md.
```

Check: the post-run checks pass and thresholds hold. Record the numbers.

### M8. Observability and chaos

```text
Add Micrometer metrics (queue depth, admitted rate, reserve outcomes, stock remaining, consumer lag, DLQ count), Prometheus and Grafana in Compose with a provisioned dashboard. Add a chaos script that, during a k6 run, restarts redis, kills one sale-api replica and pauses postgres for 30 seconds, then reruns the invariant checks. Document the observed behavior and any fixes in docs/CHAOS.md.
```

Check: invariants hold after every chaos action, and the dashboard shows each event.

## Testing, acceptance criteria and open decisions

The project is done when all of these hold after the M7 load run and the M8 chaos run.

Acceptance criteria:

- [ ] Paid orders never exceed `SALE_STOCK`, and `stock + active holds + paid = SALE_STOCK` at every check.
- [ ] No user has more than one reservation or order.
- [ ] Users admitted earlier by queue position reserve before users admitted later, within the admission step size.
- [ ] At 10,000 virtual users, at least 99% of requests are served from the edge cache, the waiting room, or rejected before reaching the stock gate.
- [ ] p99 under 100 ms for `GET /sale` and under 300 ms for reserve at the default load, on the documented lab hardware.
- [ ] Restarting Redis, killing a Sale API replica, and pausing Postgres for 30 seconds never breaks the invariants.
- [ ] Postgres matches Redis state after the reconciler runs, and the DLQ is empty in a normal run.

Testing rules for Claude Code:

- Use Testcontainers (real Redis, Postgres and Kafka). Do not mock Redis for the stock gate, because the Lua scripts are the thing under test.
- Every concurrency test runs many iterations and asserts exact counts.
- Do not weaken a test to make it pass. If a test exposes a design problem, stop and explain it.

Open decisions, with the default to use unless told otherwise:

- Hold time: 10 minutes. Change with `HOLD_TTL_S`.
- Admission rate: 300 users per second in the lab. Change with `ADMIT_PER_SEC`.
- One unit per user: yes.
- Payment: a mock provider inside order-service. A real provider (for example Stripe test mode) can replace it behind the same interface.
- Sharding the Redis stock counter: not in the lab. Add it only if the load test shows Redis is the bottleneck.
- Moving to kind after Compose works: yes, later, with the same container images.
