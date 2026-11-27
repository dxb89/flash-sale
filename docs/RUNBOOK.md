# Runbook

How to recover from what the alerts in `observability/alerts.yml` report. Each alert's `runbook_url` points to one
section here. Look first at the Grafana dashboard (`http://localhost:3000`, "Flash sale", read-only without a login),
then at Prometheus's alert list through Grafana's Explore.

Commands run from the repo root on the Compose stack. Bring a service back with `--no-deps`, and a scaled one with
its usual count (sale-api 3, waiting-room 2, order-service 2): a plain `docker compose up -d <service>` scales it back
to one replica and can recreate the services it depends on, unscaled. `docker compose logs <service>` shows a
service's log; every line carries a trace id (`[traceId-spanId]`), so `docker compose logs sale-api order-service |
grep <traceId>` follows one request from reserve to payment and into the record.

What holds during any outage: stock decisions and token checks fail closed (CLAUDE.md, Degrade, don't fail), so an
outage can refuse users but never oversell. The invariants are checked after recovery by
`loadtest/check-invariants.sh` and `scripts/check-record.sh --events`.

## A periodic job is stale

Alerts: `AdmitterStale`, `SweeperStale`, `RetryRepublisherStale`, `ReconcilerStale`.

- **What it means:** a job on one instance stopped completing. The admitter: the queue stops moving on that instance,
  but another instance takes the tick within a second. The sweeper: expired holds keep their units until another
  replica or the reconciler releases them. A retry republisher: events wait in `sale:retry`. The reconciler: gaps
  between Redis and Postgres stay open.
- **Check:** is the instance up (`docker compose ps`)? Its log for the job's errors, for example Redis or Postgres
  timeouts. A job that throws doesn't record its completion, so a dependency outage shows here too.
- **Recover:** fix the dependency (the sections below). If the instance is up and its dependencies are fine, restart
  it: `docker restart <container>`. Every job is safe to run on any replica, and any number at once.
- **Confirm:** "Seconds since each job completed" on the dashboard drops back under the job's period.

## A service is down

Alerts: `ServiceDown`, `ServiceGone`, `GatewayErrors`.

- **What it means:** a replica stopped answering, or no replica of a service is up. The gateway re-resolves its
  upstreams every 10 s, so traffic moves to the replicas left. With none left: waiting-room down means joins and
  token checks fail (reserve and pay answer 503 at the gateway); sale-api down means `GET /sale` serves its last
  cached view and reserve answers 503; order-service down means pay answers 503 `payment_unavailable` and the hold is
  kept.
- **Check:** `docker compose ps`; the service's log; its health: `docker compose exec <service> curl -s
  localhost:<port>/actuator/health`.
- **Recover:** `docker compose up -d --no-deps --scale <service>=<usual count> <service>`; a dead container:
  `docker start <container>`.
- **Confirm:** "Replicas up" is back to the usual count, and "Answers by status" shows no 5xx.

## Redis is down

Alert: `StockGateUnreachable`.

- **What it means:** sale-api can't read the stock. Reserves fail closed (an error, never a unit given twice),
  `GET /sale` shows the last stock it read, joins and status fail, and events that fail to publish can't wait in
  `sale:retry`. Redis writes every command to its append-only file before answering (`appendfsync always`), so a
  restart loses no reserve.
- **Check:** `docker compose ps redis`; `docker compose exec redis redis-cli ping`.
- **Recover:** `docker compose up -d --no-deps redis` (or `restart`). The services reconnect on their own.
- **Confirm:** run `loadtest/check-invariants.sh` once the stack is back: stock + holds + paid = `SALE_STOCK`.

## Postgres is down

Alert: `ConsumerLagging`.

- **What it means:** the record falls behind. The user flow keeps working (Redis decides), the consumer pauses and
  retries until Postgres answers, and Kafka holds the backlog (Invariant 6). The reconciler's passes fail meanwhile.
- **Check:** `docker compose ps postgres`; `docker compose exec postgres pg_isready -U flashsale`.
- **Recover:** `docker compose up -d --no-deps postgres` (or `unpause` it). The consumer resumes from its last
  committed offset; every event is applied once (`processed_events`).
- **Confirm:** "Consumer lag" back to 0, then `scripts/check-record.sh --events`.

## The stock invariant is broken

Alert: `StockInvariantBroken`.

- **What it means:** stock + active holds + paid differs from `SALE_STOCK` in one atomic Redis read (Invariant 1).
  Either a unit was lost or one was handed out twice. Nothing in the services writes stock outside the three Lua
  scripts, so this is a bug or a manual change to Redis.
- **Check:** `scripts/check-record.sh --events`, which compares Redis with Postgres and names the reservations only
  one side has; `docker compose exec redis redis-cli GET sale:stock`, `ZCARD sale:holds`, `GET sale:paid-count`.
- **Recover:** stop selling first: set `SALE_START_AT` in the future and restart sale-api, so reserves answer
  `not_started`. Then compare the paid reservations in Postgres with `sale:paid:*` and correct Redis by hand from the
  record, keeping the sum at `SALE_STOCK`. Don't touch Postgres's paid rows: they are the durable record.
- **Confirm:** the drift on the dashboard is 0 for two reconciler passes (60 s).

## The record and Redis disagree

Alert: `ReconcilerRepairFailing`.

- **What it means:** the reconciler found a gap between Redis and Postgres (a hold or payment with no row, a row with
  no hold) and couldn't repair it, usually because Postgres or Redis failed mid-pass. It tries again every 30 s.
- **Check:** order-service's log for `repair failed`, and `scripts/check-record.sh --events`.
- **Recover:** fix the dependency that failed; the next passes repair the gap (a gap is repaired once it has been seen
  on two passes in a row).
- **Confirm:** `scripts/check-record.sh --events` passes.

## Events were lost

Alert: `EventsLost`.

- **What it means:** an event's publish failed and it couldn't wait in `sale:retry` either (Redis down too), or its
  instance died before the broker confirmed it. The decision itself is in Redis; only its record is missing.
- **Recover:** nothing to do: the reconciler recreates the record from Redis within two passes (about 60 s).
- **Confirm:** `scripts/check-record.sh --events` passes.

## An event went to the DLQ

Alert: `DeadLettered`.

- **What it means:** an event couldn't be applied: it didn't decode, the backstop rejected a paid order past the stock,
  or it failed three retries. Any DLQ message is alerted on (docs/SECURITY.md, class 10): a forged event shows up here.
- **Check:** read it: `docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server
  localhost:9092 --topic flash-sale.orders.dlq --from-beginning --property print.headers=true`. The headers carry the
  failure and its trace id.
- **Recover:** a backstop rejection means a unit was sold past the stock somewhere: treat it as
  [the stock invariant is broken](#the-stock-invariant-is-broken). An undecodable event is a producer bug or a forgery:
  find who sent it (the Compose network has no authentication, docs/STATUS.md, F3). A transient failure that ran out
  of retries: the reconciler repairs the record from Redis.
- **Confirm:** `scripts/check-record.sh --events` passes.

## The gateway's metrics stopped

Alert: `GatewayMetricsMissing`.

- **What it means:** the gateway's requests no longer reach `gateway-metrics`, so the edge alerts (bursts of 401 and
  429, 5xx, reserve's p99) can't fire. nginx resolves the exporter's address once, at startup; a recreated exporter
  with a new address gets nothing.
- **Check:** `docker compose ps gateway-metrics`, and Prometheus's `up{service="gateway"}`.
- **Recover:** `docker compose up -d --no-deps gateway-metrics`, then `docker compose restart gateway` so nginx
  resolves it again.
- **Confirm:** "Answers by status" on the dashboard moves again.

## A burst of 401 or 429

Alerts: `UnauthorizedBurst`, `RateLimitedBurst`.

- **What it means:** many requests with bad tokens (someone trying tokens, or a broken client), or one client far over
  its per-IP limit. The gateway already turns them away before any service runs.
- **Check:** which routes, on "Answers by status"; the gateway's log for the client addresses:
  `docker compose logs gateway | grep '" 401 '`.
- **Recover:** nothing, if the limits hold. A persistent source can be blocked at the network edge. If real users are
  being limited (the single-IP load test, a shared office NAT), raise `GATEWAY_RATE_*` and `GATEWAY_BURST_*`.

## Reserve is slow

Alert: `ReserveSlow`.

- **What it means:** reserve's p99 at the gateway has been over N5's 300 ms for five minutes.
- **Check:** "p99 at the gateway" and the replicas' CPU (`docker stats`); a sell-out bunched into one second reached
  290 ms in the M7 runs (`loadtest/RESULTS.md`). Redis latency: `docker compose exec redis redis-cli --latency`.
- **Recover:** scale sale-api (`--scale sale-api=<n>`); if Redis is the bottleneck, see SPEC.md's out-of-scope list
  (sharding the stock counter).
