# Setting up the lab

From a fresh machine to a running flash sale, then the load test and the chaos run. The README is the short reference
(services, APIs, configuration); this is the walk-through.

## 1. The machine

- **OS:** Linux. The lab runs on one laptop with 6 cores and 30 GB of RAM (`loadtest/RESULTS.md`, Lab).
- **Memory:** the scaled stack's memory limits add up to about 6.4 GB:

  | Service | Each | Count |
  | --- | --- | --- |
  | sale-api | 512 MB | 3 |
  | waiting-room | 512 MB | 2 |
  | order-service | 512 MB | 2 |
  | kafka | 1 GB | 1 |
  | postgres | 512 MB | 1 |
  | prometheus | 512 MB | 1 |
  | redis | 256 MB | 1 |
  | gateway | 256 MB | 1 |
  | grafana | 256 MB | 1 |
  | gateway-metrics | 64 MB | 1 |

  The load test adds k6, at up to 8 GB. Count on 8 GB free for the stack, and 16 GB with the load test.
- **CPU:** 4 cores run the stack. The load test's latency numbers assume 6, with k6 capped at 2 of them.
- **Disk:** a few GB for the images, plus Maven's cache in `~/.m2`.

## 2. Install the tools

- **Docker Engine with Compose v2.** The lab uses Docker 29.8 and Compose 5.5. Rootless Docker works: the lab runs
  rootless, and the scripts allow for it.
- **A JDK 21 or newer,** for the build and the tests. Maven isn't needed: `./mvnw` downloads the pinned version.
- **Python 3,** for `loadtest/run.sh` and `loadtest/chaos.sh` (they read k6's summary).
- **curl,** for `scripts/check-gateway.sh`, which also reads `docker compose ps`.

Check them:

```bash
docker --version && docker compose version
java -version
python3 --version
```

## 3. Get the code

Clone the repository, then work from its root: every command and script here runs from there.

## 4. Choose secrets and ports (optional for the lab)

`docker-compose.yml` has lab-only defaults for the secrets, so the stack starts as it is. Anything but a lab on your
own machine should set its own values in a `.env` file at the repo root. Compose reads it, and git ignores it.

```bash
cat > .env <<EOF
WR_SECRET=$(openssl rand -hex 32)
PAYMENT_WEBHOOK_SECRET=$(openssl rand -hex 32)
POSTGRES_PASSWORD=$(openssl rand -hex 16)
GRAFANA_ADMIN_PASSWORD=$(openssl rand -hex 16)
EOF
```

Two ports are published, both on 127.0.0.1 only:

| What | Port | Move it with |
| --- | --- | --- |
| the gateway (the sale page and the API) | 8080 | `GATEWAY_PORT=8088` |
| Grafana | 3000 | `GRAFANA_PORT=3001` |

If either port is taken on your machine, set its variable in `.env` or before each `docker compose` command.
`GATEWAY_BIND=0.0.0.0` lets your LAN reach the gateway. Every other setting is in the README, Configuration.

## 5. Build and run the tests

```bash
./mvnw verify
```

- **What it runs:** the unit tests and the Testcontainers tests, against a real Redis, Postgres and Kafka started in
  Docker. It takes several minutes the first time, while Maven and the test images download.
- **Expect:** `BUILD SUCCESS`, about 250 tests.
- **On rootless Docker,** a test container sometimes fails to map its port ("address already in use"). The test
  containers retry their start three times; if a run still fails that way, run it again.

## 6. Start the stack

Start it scaled as `SPEC.md` scales it:

```bash
docker compose up --build -d --scale sale-api=3 --scale waiting-room=2 --scale order-service=2
docker compose ps
```

- **The first time:** it builds the three service images and pulls the rest, which takes a few minutes.
- **Healthy:** wait until `docker compose ps` shows every service healthy, usually within a minute of the containers
  starting. `kafka-init` exits once it has made the topics, which is expected. `gateway-metrics` has no healthcheck
  (its image has nothing to run one with).
- **Always pass the `--scale` options**, also when bringing a single service back. A plain
  `docker compose up -d <service>` scales it back to one replica. Add `--no-deps`, so the services it depends on aren't
  recreated (docs/RUNBOOK.md).

## 7. Check it works

```bash
scripts/check-gateway.sh                                  # GATEWAY_URL=http://localhost:8088 if you moved the port
```

- **Expect:** 15 lines starting `yes` and exit status 0.
- **What it checks:** the edge works. The page is served, `GET /sale` is cached, and the token check refuses a bad
  token. Internal paths aren't routed, a burst from one IP is rate limited, an admitted user can reserve and pay, and
  only the gateway and Grafana publish a port.
- **Run it on a fresh sale** (step 10): it buys a unit.

Then by hand:

1. Open <http://localhost:8080>.
2. Enter a user id, for example `alice`, and join. The page shows your place, then admits you within a second or two.
3. Reserve, then pay. The mock provider declines about 5% of payments; try another user id if it does.

## 8. Look at the dashboard

Open <http://localhost:3000>, dashboard "Flash sale". It is readable without a login. The admin login is `admin`,
with `GRAFANA_ADMIN_PASSWORD` (its lab default is in `docker-compose.yml`). What each panel shows: README,
Observability. Firing alerts show in the "Firing alerts" panel. Each one names its section of `docs/RUNBOOK.md`.

To check the record matches Redis after some sales:

```bash
scripts/check-record.sh --events                          # SALE_STOCK=... if you changed the stock
```

## 9. Run the load test and the chaos run

Both start from a fresh stack. **They delete the volumes (`docker compose down -v`), and with them any sale in
progress.**

```bash
loadtest/run.sh        # 10,000 users against 100 units; about 6 minutes
loadtest/chaos.sh      # 10,000 users at 10,000 units while redis, a sale-api and postgres fail; about 7 minutes
```

- **Expect:** exit status 0. `run.sh` ends with the edge latency checks and k6's thresholds (its latency ones
  reported, not judged); `chaos.sh` ends with "chaos run passed".
- **Output:** k6's log, its summary and a CPU and memory sample every 5 s go to `loadtest/out/` and
  `loadtest/out-chaos/` (the chaos run's timeline too).
- **Reading the results:** `loadtest/RESULTS.md` and `docs/CHAOS.md`. k6's own latency thresholds cross on a shared
  machine; N5 is judged at the gateway.
- **Ports:** both scripts pass your environment through, so `GATEWAY_PORT=8088 loadtest/run.sh` works.

## 10. Start a new sale

Redis keeps its data in a volume, so a restart, or `docker compose up --build` after a run, continues the same sale.
For a fresh one:

```bash
docker compose down -v
docker compose up --build -d --scale sale-api=3 --scale waiting-room=2 --scale order-service=2
```

That deletes the Redis, Postgres and Kafka volumes. Reset all three together, never Redis alone. Postgres keeps the
last sale's paid orders, and its backstop counts every one of them against the new sale's stock, so after a
`FLUSHALL` the new sale's payments are rejected there. Those users are told they paid, but have no order in the
record, and their events go to the DLQ.

## 11. Stop

```bash
docker compose down        # stop, keeping the data
docker compose down -v     # stop and delete the volumes
```

## Troubleshooting

- **A port is already in use:** move the gateway with `GATEWAY_PORT` or Grafana with `GRAFANA_PORT` (step 4).
- **A service stays unhealthy:** read its log with `docker compose logs <service>`. Most often a dependency isn't up
  yet; give it a minute. `docs/RUNBOOK.md` covers each outage.
- **Fewer replicas than expected:** a `docker compose up` without the `--scale` options, or recreating a service's
  dependencies, scales them back to one. Bring them back with the full command in step 6.
- **A Java service restarts under load:** it may have hit its 512 MB limit. `docker stats` shows the memory, and
  `docs/CHAOS.md` describes the one case seen and its fix.
- **The load test reports k6's thresholds as crossed:** expected on a shared machine. The run is judged by the
  gateway's own timings and the post-run checks (loadtest/RESULTS.md).
- **`./mvnw verify` fails with "address already in use"** on rootless Docker: run it again (step 5). Stop the
  stack first (`docker compose down`) if it is running: many containers at once make it more likely.
