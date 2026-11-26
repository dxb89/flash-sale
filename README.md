# Flash Sale lab

A flash sale system that sells a fixed stock to a large crowd with no oversell and first-come, first-served order.
Java 21, Spring Boot 4.2, Redis, Kafka (KRaft) and Postgres on Docker Compose. `SPEC.md` is the full spec.

## Requirements

- Docker with Compose v2.
- A JDK 21 or newer for local builds and tests. Maven is not needed: `./mvnw` downloads the pinned version.

## Run

```bash
./mvnw verify                      # build and run the tests
docker compose up --build -d       # the full stack; wait until `docker compose ps` shows every service healthy
docker compose down                # stop (add -v to delete the Redis, Postgres and Kafka volumes)
```

Until the gateway arrives (M6), no service publishes a host port. Check a service from inside the network, for
example `docker compose exec sale-api curl -s localhost:8082/actuator/health`.

## Services

| Service | Port (compose network) | Role |
| --- | --- | --- |
| `waiting-room` | 8081 | Queue positions and access tokens |
| `sale-api` | 8082 | Sale view, reserve, pay entry |
| `order-service` | 8083 | Payment, expiry sweeper, Kafka consumer, Postgres |
| `redis` | 6379 | Stock gate and queue state (`appendfsync always`) |
| `postgres` | 5432 | Durable record |
| `kafka` | 9092 | Event pipeline; `kafka-init` creates `flash-sale.orders` and `flash-sale.orders.dlq` (12 partitions) |

## Configuration

| Variable | Default | Used by |
| --- | --- | --- |
| `SERVER_PORT` | 8081 / 8082 / 8083 | each Java service's HTTP port |
| `POSTGRES_PASSWORD` | `flashsale-lab` | `postgres` (lab only; set it in `.env` to change) |
