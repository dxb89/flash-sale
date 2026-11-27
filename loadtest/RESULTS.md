# Load test results

How to run: `loadtest/run.sh` (README, Load test). Each run starts from empty volumes, then runs the journey and the
post-run checks.

## Lab

- **Machine:** one laptop, a 13th Gen Intel Core i5-13420H (6 cores visible) with 30 GB of RAM, Linux 7.0, rootless
  Docker 29.8.
- **Stack:** the whole stack and the load generator share it: 3 sale-api, 2 waiting-room, and 2 order-service as
  SPEC.md scales it. The M7 runs below had 1 order-service (the scale command missed it); the M8 runs have 2.
- **Load generator:** k6 2.4.0 in Compose's `k6` service, capped at 2 cores (`GOMAXPROCS=2`) and 8 GB.
- **Path:** k6 reaches the gateway on the Compose network, not through the host port, which rootless Docker forwards
  in user space.
- **Limits:** every virtual user shares k6's IP, so the run raises the gateway's per-IP rates and bursts
  (`GATEWAY_RATE_*`, `GATEWAY_BURST_*`). The default limits are checked by `scripts/check-gateway.sh`.
- **Stack config:** defaults otherwise: `SALE_STOCK` 100, `ADMIT_PER_SEC` 300, `HOLD_TTL_S` 600, the mock provider
  declining 5% and leaving 5% pending.

## How latency is judged

N5's targets are judged at the gateway: its own time per request (`$request_time`), from `loadtest/edge-latency.sh`.
This was decided by the user on 2026-11-27.

k6's thresholds are the client's view, and they cross on this machine because of k6, not the stack:
- At the gateway, warm, `GET /sale` has a p99 under 1 ms, and k6 measures about 900 ms.
- k6's sending and receiving times, microseconds normally, reach seconds.
- At 4 cores, k6's p99 fell to 18 ms for status and 170 ms for `/sale`. Its remaining tail matched its own CPU spikes,
  to 3 cores.

A load generator on its own machine would close the gap.

## Run of 2026-11-27 (warm)

10,000 virtual users against 100 units:
- a 45 s warm-up of 300 users who never touch the stock;
- 60 s ramp to 10,000 users, 120 s at 10,000, 10 s down;
- `loadtest/run.sh` exit 0, on the final code and scripts.

| p99 | Gateway (N5, judged) | k6 (client) | Target |
| --- | --- | --- | --- |
| `GET /sale` | 0 ms (below 1 ms; max 9 ms) | 2.29 s | 100 ms |
| `GET /queue/status` | 16 ms | 495 ms | 100 ms |
| `POST /sale/reserve` | 72 ms (max 208 ms) | 73 ms | 300 ms |

- **Volume:** 807,919 requests, 3,020 per second, with no 5xx, 429 or timeout (k6) and no 5xx at the gateway.
  No unexpected answer among the 804,031 k6 judged per route (the rest most likely ended as their
  users were stopped at the end of the run; not confirmed).
- **Reserve:** 1,016 reserve calls: 111 got a unit, and 905 were refused (409, sold out or already reserved).
- **Payment:** 100 paid, 11 declined. Each declined unit went back and was sold again.
- **The sell-out took 7 s:** 11, 65, 130, 175, 286, 348 and 1 reserves per second.
- **N3 (edge share):** 99.84% of the sale's users' 772,814 requests never reached sale-api:
  - 751,555 `GET /sale` answered from the gateway's cache;
  - 20,027 answered by the waiting room;
  - 1,232 reached sale-api: cache fills, reserves and pays.
- **Post-run checks:** every one passed:
  - paid 100 = `SALE_STOCK` in Postgres and Redis;
  - stock 0, and stock + holds + paid = 100;
  - no user with two reservations at once, and none with two orders;
  - positions 1 to 10,300, with none skipped and every reservation's user admitted;
  - in the first 100 reservations, at most 340 positions out of queue order, against a tolerance of 900;
  - Redis and Postgres agree.

**Spread between runs.** Reserve's p99 at the gateway depends on how bunched the sell-out is. Across six warm runs
of this setup it ranged from 44 ms to 290 ms. The 290 ms run sold out in 4 s, 119 reserves of them in one second.
The warm-up can't warm the stock gate itself without selling stock, so the sell-out always meets it cold. Status ran
10 to 22 ms, and `GET /sale` stayed under 1 ms.

**Peaks** (CPU as a share of one core):

| Container | CPU | Memory |
| --- | --- | --- |
| gateway | 75% | 90 MB |
| sale-api (one replica) | 164%, at JVM start | 338 MB |
| waiting-room | 167%, at JVM start | 273 MB |
| order-service | 156%, at JVM start | 345 MB |
| redis | 10% | 9 MB |
| postgres | 17% | 46 MB |
| k6 | 245% | 4.8 GB |

## On the M8 stack (2026-11-27)

The same run with M8's observability running beside it (Prometheus, Grafana, the gateway log exporter, trace ids,
the per-replica cap): `loadtest/run.sh` exit 0.

| p99 at the gateway | `GET /sale` | `GET /queue/status` | `POST /sale/reserve` |
| --- | --- | --- | --- |
| M8 stack, final code (2 order-service) | 0 ms | 40 ms | 221 ms (max 467 ms) |
| M8 stack, 1 order-service | 0 ms | 24 ms | 140 ms (max 300 ms) |
| M8 stack, 1 order-service, a run before | 0 ms | 28 ms | 115 ms (max 238 ms) |
| M8 stack, 1 order-service, an earlier run | 0 ms | 24 ms | 109 ms (max 441 ms) |

- **Volume:** 794,383 requests in the final run, with no unexpected answer. 100 paid. Every post-run check passed,
  the DLQ empty among them.
- **Found on the way there:** two earlier runs on this stack went over N5 for reserve (379 and 408 ms), and one had 73
  pays answered 503.
  - **Grafana's plugin downloads.** About a minute after a fresh start, Grafana 13 downloaded and installed plugins from
    grafana.com: an update of its Prometheus source, and five apps. That took most of a core, during exactly the
    sell-out. The downloads are now off (`GF_PLUGINS_PREINSTALL_DISABLED`, `..._AUTO_UPDATE`), and Grafana peaked at
    6% of a core in the run above. With Grafana and Prometheus stopped, reserve's p99 had been 221 ms. A 15 s scrape
    interval didn't help, so the scrapes weren't the cost.
  - **The cluster id fetch.** Traced Kafka sends make the template fetch the cluster id once, under a lock, through a
    new admin client. At the sell-out, every send waited on that fetch. The event delivery's warm-up, before traffic,
    now fetches it (a failure counts as a failed warm-up).
  - **The journey's joins.** A failed join now retries as the same user after 1 to 3 s, as on the sale page. It used
    to end the user and start a new one at once, a storm of joins whenever the queue failed. A user retries until the
    run ends.
  - **The stats log.** `loadtest/out/stats.log` now records every container's CPU each run. That is what showed
    Grafana.

## Cold start (the same run without the warm-up)

`WARMUP=0s`: the users arrive as the JVMs come up. Every check passed, and so did N5 at the gateway. Reserve
depends on the sell-out more than on the warm-up:

| p99 at the gateway | `GET /sale` | `GET /queue/status` | `POST /sale/reserve` |
| --- | --- | --- | --- |
| cold | 0 ms | 28 ms | 226 ms (max 296 ms) |
| warm (six runs) | 0 ms | 10 to 22 ms | 44 to 290 ms |

With a 30 s ramp instead of 60 s, the cold services' calls ran at a p99 near 1 s for the first 20 s, and 10 to 40 ms
after that. A real sale should open on services that have been running.

## Found while tuning

- nginx allows 1,024 connections per worker by default, too few for the crowd: `gateway/nginx.conf` raises it to
  16,384.
- The gateway reached 90 MB of its 128 MB at 10,000 users: its limit is now 256 MB.
- The per-request access log went to Docker's log pipe unbuffered: it now writes every 64 KB or every second.
- The gateway's bursts were fixed, and nginx counts per millisecond, so a single IP got 429s at any rate (0.03% of
  requests). They are now `GATEWAY_BURST_*`, raised for the run.
- At the start of one run, 19 of the warm-up's 300 simultaneous joins got 503: the gateway, with no kept-alive
  connections yet, couldn't connect to a waiting-room replica within its 2 s connect timeout. It didn't happen again,
  in the three full runs after it or in ten bursts of 300 joins on a freshly restarted gateway (Tomcat's accept queue
  at its default of 100 and at 1,024). The cause is unknown; it is an open item in `docs/STATUS.md`.
- k6 ran out of memory at 4 GB while building its summary. It keeps every sample for the percentiles: about 3 GB
  during the run, more at the end.
- Without `GOMAXPROCS=2`, Go in k6 used every core it could see, and the CPU limit throttled it. That stalled the
  requests it was timing, by seconds.
