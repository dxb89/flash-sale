# Flash Sale lab

A flash sale system that sells a fixed stock to a large crowd with no oversell and first-come, first-served order.
Java 21, Spring Boot 4.2, Redis, Kafka (KRaft) and Postgres on Docker Compose. `SPEC.md` is the full spec.

## Requirements

- Docker with Compose v2.
- A JDK 21 or newer for local builds and tests. Maven is not needed: `./mvnw` downloads the pinned version.
- Python 3 for `loadtest/run.sh` (it reads k6's summary).

## Run

Step by step, from a fresh machine to the load test: `docs/SETUP.md`.

```bash
./mvnw verify                      # build and run the tests
docker compose up --build -d       # the full stack; wait until `docker compose ps` shows every service healthy
docker compose up --build -d --scale sale-api=3 --scale waiting-room=2 --scale order-service=2  # as SPEC.md scales it
docker compose down                # stop (add -v to delete the Redis, Postgres and Kafka volumes)
```

Open the sale page at <http://localhost:8080> (`GATEWAY_PORT` if 8080 is taken on your machine; it listens on this
machine only unless `GATEWAY_BIND` says otherwise). The gateway and Grafana (on this machine only, Observability)
are the only services with a host port; check another service from inside the network, for example
`docker compose exec sale-api curl -s localhost:8082/actuator/health`. <!-- gitleaks:allow (a port and a path) -->

## Services

| Service | Port (compose network) | Role |
| --- | --- | --- |
| `waiting-room` | 8081 | Queue positions and access tokens |
| `sale-api` | 8082 | Sale view, reserve, pay entry |
| `order-service` | 8083 | Payment, expiry sweeper, Kafka consumer, Postgres |
| `redis` | 6379 | Stock gate and queue state (`appendfsync always`) |
| `postgres` | 5432 | Durable record |
| `kafka` | 9092 | Event pipeline; `kafka-init` creates `flash-sale.orders` and `flash-sale.orders.dlq` (12 partitions) |
| `gateway-metrics` | 4040 (syslog on 5531/udp) | The gateway's access log as Prometheus metrics |
| `prometheus` | 9090 | Scrapes every replica, evaluates the alert rules |
| `grafana` | 3000, published on 127.0.0.1 | The dashboard |

## Gateway

Nginx (`nginxinc/nginx-unprivileged:1.30.6-alpine`, non-root), config in `gateway/default.conf.template`, sale page in
`gateway/static/`. It serves the page and routes:

| Path | Goes to | At the edge |
| --- | --- | --- |
| `/queue/*` | waiting-room | rate limit `GATEWAY_RATE_QUEUE` per IP (burst `GATEWAY_BURST_QUEUE`) |
| `GET /sale` | sale-api | cached 1 s, counted in whole seconds, so a view can be up to 2 s old (one request to sale-api per expiry, whatever the query string; the last view while sale-api is slow or down, logged as `cache=STALE`), rate limit `GATEWAY_RATE_SALE` (burst `GATEWAY_BURST_SALE`); `X-Cache` shows nginx's cache status (HIT, MISS, EXPIRED, STALE, UPDATING) |
| `POST /sale/reserve`, `POST /sale/pay` | sale-api | the access token checked first (`auth_request` to waiting-room's `/internal/verify`; 401 without a valid one), rate limit `GATEWAY_RATE_RESERVE` (burst `GATEWAY_BURST_RESERVE`) |
| `/internal/*`, `/webhooks/*`, `/actuator/*`, other `/sale/*` | nowhere | 404 |

Over a limit: 429 `{"error":"rate_limited"}`; an upstream or the token check unreachable: 503 `{"error":"unavailable"}`.
Request bodies are capped at 1 KB (headers keep nginx's default limit), a client gets 5 s to send its request and 10 s
to read the answer, and the services' own error bodies pass through unchanged. Check it all from the host with
`scripts/check-gateway.sh` (`GATEWAY_URL` if not on :8080; exit status 1 on any failure).

## Load test

`loadtest/run.sh` runs the M7 load test: a fresh stack from empty volumes (3 sale-api, 2 waiting-room, 2
order-service), then the k6 journey (`loadtest/journey.js`), then the checks. It takes about six minutes and exits 1
if anything fails. Results and how to read them: `loadtest/RESULTS.md`; the method: `docs/adr/0007-load-test.md`.

- **The journey:** a 45 s warm-up of users who never touch the stock, then users ramping to 10,000. Each of these
  joins, then every 1 to 3 s looks at the sale and polls their place; once admitted and the sale is live, they
  reserve and pay. A user who finds it sold out keeps watching and tries again when a unit comes back.
- **The limits:** every virtual user shares one IP, so the script raises the gateway's per-IP rates and bursts.
- **k6:** runs in the Compose service `k6` (profile `loadtest`, 2 cores), straight to the gateway.
- **The checks:** `loadtest/check-invariants.sh` checks Redis and Postgres: paid never past `SALE_STOCK`, stock never
  negative, one reservation per user at a time and one order each, an empty DLQ, and queue order (exact for admission,
  within the delay of polling for reservation order). `loadtest/edge-latency.sh` checks N5 at the gateway: p99 under
  100 ms for `GET /sale` and `GET /queue/status`, under 300 ms for reserve. k6's latency thresholds are reported, as
  the client's view; its others (no unexpected answer, no negative stock seen) must hold.

Env for the run: `PEAK_VUS` (10000), `RAMP` (60s), `HOLD` (120s), `WARMUP` (45s; `0s` for a cold start). The k6
output stays in `loadtest/out/`.

## Observability

- **Dashboard:** Grafana at <http://localhost:3000> (`GRAFANA_PORT`; on this machine only), dashboard "Flash sale",
  readable without a login; the admin login is `admin` with `GRAFANA_ADMIN_PASSWORD`. It shows:
  - the sale: stock left, reserves by outcome, the queue and admission rate, the stock invariant's drift;
  - the edge, from the gateway's own log: answers by status, the share stopped before sale-api (N3), p99 per route
    (N5);
  - the pipeline: consumer lag, dead letters, lost and retried events;
  - health: replicas up, seconds since each periodic job completed, firing alerts;
  - chaos actions, as red marks.
- **Metrics:** each service serves them at `/actuator/prometheus` (not routed by the gateway); Prometheus scrapes every
  replica, found through Docker's DNS, every 5 s. The gateway sends its access log over syslog to `gateway-metrics`
  (prometheus-nginxlog-exporter), which serves it as `gateway_http_response_*` by route name, status and cache status.
- **Alerts:** rules in `observability/alerts.yml`, each naming its section of `docs/RUNBOOK.md`: a stale periodic job,
  a service down or a replica lost, the stock invariant broken, Redis unreachable, lost events, failed repairs, any
  DLQ message, consumer lag, bursts of 401 and 429, gateway 5xx, reserve's p99 over 300 ms, the gateway's metrics
  stopping. They show in Grafana's alert list; there is no Alertmanager. `scripts/check-alerts.sh` checks them and
  runs their unit tests (no stack needed).
- **Tracing:** every request gets a W3C trace id, carried from sale-api to order-service and in Kafka record headers
  (`traceparent`), and printed on every log line, so `docker compose logs sale-api order-service | grep <traceId>`
  follows one reserve or payment through. The gateway drops a client's own `traceparent`, so a trace starts at the
  first service. Spans aren't exported: there is no tracing server.

## Chaos

`loadtest/chaos.sh` runs the k6 journey at the design target's stock with slow admission (`SALE_STOCK=10000`,
`ADMIT_PER_SEC=50`), so units keep selling, and meanwhile restarts redis, kills one sale-api replica and starts it
again, and pauses postgres for 30 s. Each action is marked on the dashboard. After each, it checks the stock
invariant from one atomic Redis read, and after the run every post-run check. It exits 1 if any fails. What
happened and what was fixed: `docs/CHAOS.md`; how to recover from each outage: `docs/RUNBOOK.md`.

## Waiting room API

Users are identified by an `X-User-Id` header (1 to 64 letters, digits, `-`, `_`), read only on join.

| Call | Answer |
| --- | --- |
| `POST /queue/join` with `X-User-Id` | `{token, position}`; the same position on every rejoin; 400 for a bad user id |
| `GET /queue/status` with `Authorization: Bearer <token>` | `{state: "waiting", ahead, etaSeconds}` (`ahead`: users still waiting in front of you) or `{state: "admitted", accessToken, expiresAt}`; 401 for a bad token |
| `GET /internal/verify` with `Authorization: Bearer <accessToken>` | 200, or 401 (for the gateway's `auth_request`) |

## Sale API

Reserve takes the user from the access token's `sub`; an `X-User-Id` header is ignored.

| Call | Answer |
| --- | --- |
| `GET /sale` | `{item, price, currency, status, stock}`: `status` is `upcoming`, `live` or `sold_out`, `stock` is approximate; `Cache-Control: public, max-age=1` |
| `POST /sale/reserve` with `Authorization: Bearer <accessToken>` and `Idempotency-Key` | 201 `{reservationId, expiresAt}`; the same key again gets the same 201. 409 `{"error":"already_reserved"}` with the existing `reservationId` and `expiresAt` when known; 409 `sold_out`; 409 `not_started` before `SALE_START_AT`; 400 `invalid_idempotency_key` (missing, or not 1 to 64 letters, digits, `-`, `_`); 401 `invalid_token` |
| `POST /sale/pay` with `Authorization: Bearer <accessToken>` | 200 `{orderId}`; 202 `{"status":"pending"}` while the provider decides (repeat the call to learn the outcome; a repeat after success gets the same `orderId`); 410 `expired` (no active hold); 402 `payment_failed` (the hold is released; a repeat keeps answering 402 for `HOLD_TTL_S`); 503 `payment_unavailable` (order-service did not answer within 5 s; the hold is untouched); 401 `invalid_token` |

Each reserve publishes `reservation.created` to `flash-sale.orders` and waits up to 100 ms for the broker's ack; an
event that fails or isn't confirmed by then waits in the Redis list `sale:retry`, and each instance republishes from it
every second (a late original and its republished copy share an `eventId`, so consumers drop one). With Redis down,
`GET /sale` shows the last stock it read. After the stock gate says sold out, an instance
answers `sold_out` itself for 1 s without running the stock gate (a retry of a winning reserve still gets its original
201, and a user who holds or paid gets `already_reserved`), then asks the gate again, so units returned by expired holds are sold again.

On startup each instance sets `sale:stock` to `SALE_STOCK` only if it is unset, so a restart mid-sale keeps the stock;
it logs a warning when it keeps one. Redis keeps its data in a volume, so `docker compose up --build` after a run still
has that run's stock. To start a new sale, start from empty volumes with `docker compose down -v`. Flushing Redis
alone isn't enough: Postgres's backstop counts the last sale's paid orders against the new stock, and rejects the new
sale's payments.

## Order service API

Reached only on the Compose network; the gateway (M6) routes neither path.

| Call | Answer |
| --- | --- |
| `POST /internal/pay` with the user's `Authorization: Bearer <accessToken>` (sale-api forwards it) | Verifies the token again; charges the user's hold through the payment provider with the reservation id as idempotency key. 200 `{orderId}`, 202 `{"status":"pending"}`, 410 `expired`, 402 `payment_failed`, 401 `invalid_token` |
| `POST /webhooks/payment` with `X-Payment-Signature: <hex HMAC-SHA256 of the body>` | The provider's result for a pending charge: `{idempotencyKey, userId, reservationId, status, paymentRef}`. 204 once applied (a repeat changes nothing); 401 `invalid_webhook` for a bad signature or body |

A success marks the hold paid (`sale:paid:{userId}` holds the reservation id; the order id is derived from it) and publishes `order.paid`. A failure returns the
unit and publishes `reservation.released` (`payment_failed`). A success that arrives after the hold ended is refunded
through the provider and publishes `reservation.released` (`refunded`); the user gets no unit. Every second, each
replica's sweeper releases expired holds (`reservation.released`, `expired`); the release script lets one replica win
each hold.

The lab's payment provider is a mock inside order-service: each charge is decided once per idempotency key and kept in
Redis for 7 days (`mockpay:*`), so every replica sees the same charge. A pending charge settles after
`PAYMENT_WEBHOOK_DELAY_MS` and the mock posts the signed result to the replica's own webhook, up to three times.

## The record in Postgres

order-service also writes the sale into Postgres (Flyway migrations in `order-service/src/main/resources/db/migration`):

- **Consumer** (group `order-writers`) reads `flash-sale.orders` and applies each event in one transaction: it records
  the event id in `processed_events` (a redelivery is skipped), then moves the reservation only reserved → paid or
  reserved → released; anything else is ignored as stale and counted. The offset commits after the transaction.
  Postgres unreachable: the event is retried until it is back (the backlog waits in Kafka). An event that doesn't
  decode, or a paid order the backstop rejects: straight to `flash-sale.orders.dlq`. Anything else: three retries, then
  the DLQ. Every DLQ send is counted.
- **Backstop:** a trigger rejects a paid order past `sale_stock` (set from `SALE_STOCK` at startup, in
  `sale_settings`).
- **Reconciler**, every 30 s on each replica: releases holds expired more than 10 s ago (the sweeper missed them),
  records holds and payments whose events never arrived (a gap seen on two passes in a row, so an event still in Kafka
  is not overwritten), marks reserved rows whose hold is gone as released, refunds charges that succeeded with no
  order and no hold, and measures the stock invariant (from one atomic Redis read) and the Redis/Postgres gap, naming
  any paid reservation only one side has. It also forgets `processed_events` ids older than 15 days: Kafka keeps an
  event up to 14 days by default (7 days' retention, deleted in 7-day segments), so no redelivery outlives its id.

To look at the record: `docker compose exec postgres psql -U flashsale -d flashsale`. To check it matches Redis after
a run (the M5 Check): `scripts/check-record.sh --events` (exit status 1 on any mismatch; set `SALE_STOCK` if you
changed it).

## Configuration

| Variable | Default | Used by |
| --- | --- | --- |
| `SERVER_PORT` | 8081 / 8082 / 8083 | each Java service's HTTP port |
| `POSTGRES_PASSWORD` | `flashsale-lab` | `postgres` and `order-service` (lab only; set it in `.env` to change) |
| `WR_SECRET` | lab-only value in `docker-compose.yml`; none outside Compose | token signing key, at least 32 bytes; a service without it refuses to start |
| `ADMIT_PER_SEC` | 300 | `waiting-room`: users admitted per admission step (one step a second) |
| `ACCESS_TTL_S` | 300 | `waiting-room`: access token lifetime, seconds |
| `SALE_STOCK` | 100 | `sale-api`: units on sale, loaded into `sale:stock` at startup if unset (design target 10,000); `order-service`: the paid-orders limit its Postgres backstop enforces |
| `HOLD_TTL_S` | 600 | `sale-api`: how long a hold lasts, seconds; `order-service`: how long a declined payment is remembered for a repeat pay |
| `SALE_START_AT` | `1970-01-01T00:00:00Z` (live at once) | `sale-api`: ISO-8601 instant the sale opens; reserves before it get 409 `not_started` |
| `SALE_ITEM` | `Lab Edition Sneaker` | `sale-api`: item name shown by `GET /sale` |
| `SALE_PRICE` | `99.00` | `sale-api`: price shown by `GET /sale`, in EUR; `order-service`: what the provider charges |
| `GATEWAY_PORT` | 8080 | `gateway`: the host port it publishes |
| `GATEWAY_BIND` | `127.0.0.1` | `gateway`: the host address it publishes on (`0.0.0.0` lets the LAN in) |
| `GATEWAY_RATE_QUEUE` | `5r/s` | `gateway`: `/queue/*` requests per second per IP |
| `GATEWAY_RATE_RESERVE` | `2r/s` | `gateway`: reserve and pay requests per second per IP |
| `GATEWAY_RATE_SALE` | `20r/s` | `gateway`: `GET /sale` requests per second per IP (most are served from its 1 s cache) |
| `GATEWAY_BURST_QUEUE` | 20 | `gateway`: `/queue/*` requests one IP may send over its rate at once (nginx counts per millisecond, so also the most it gets through in one) |
| `GATEWAY_BURST_RESERVE` | 5 | `gateway`: the same for reserve and pay |
| `GATEWAY_BURST_SALE` | 40 | `gateway`: the same for `GET /sale` |
| `GATEWAY_MAX_CONNS` | 256 | `gateway`: requests one waiting-room or sale-api replica gets at once; past that on every replica, 503 `unavailable` at the edge |
| `GRAFANA_PORT` | 3000 | `grafana`: the host port it publishes, on 127.0.0.1 only |
| `GRAFANA_ADMIN_PASSWORD` | lab-only value in `docker-compose.yml` | `grafana`: the `admin` login; the dashboard itself is readable without one |
| `ORDER_SERVICE_URL` | `http://order-service:8083` | `sale-api`: where `POST /sale/pay` forwards to |
| `PAYMENT_DELAY_MS` | 200 | `order-service`: how long each mock charge takes |
| `PAYMENT_FAILURE_RATE` | 0.05 | `order-service`: share of mock charges declined (0 to 1) |
| `PAYMENT_PENDING_RATE` | 0.05 | `order-service`: share of mock charges answered pending, settled later by webhook |
| `PAYMENT_WEBHOOK_DELAY_MS` | 1000 | `order-service`: how long a pending mock charge takes to settle |
| `PAYMENT_WEBHOOK_SECRET` | lab-only value in `docker-compose.yml`; none outside Compose | `order-service`: the key webhooks are signed with, at least 32 bytes; without it the service refuses to start |
