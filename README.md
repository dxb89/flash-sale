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

## Waiting room API

Users are identified by an `X-User-Id` header (1 to 64 letters, digits, `-`, `_`), read only on join.

| Call | Answer |
| --- | --- |
| `POST /queue/join` with `X-User-Id` | `{token, position}`; the same position on every rejoin; 400 for a bad user id |
| `GET /queue/status` with `Authorization: Bearer <token>` | `{state: "waiting", ahead, etaSeconds}` (`ahead`: users still waiting in front of you) or `{state: "admitted", accessToken, expiresAt}`; 401 for a bad token |
| `GET /internal/verify` with `Authorization: Bearer <accessToken>` | 200, or 401 (for the gateway's `auth_request`) |

## Configuration

| Variable | Default | Used by |
| --- | --- | --- |
| `SERVER_PORT` | 8081 / 8082 / 8083 | each Java service's HTTP port |
| `POSTGRES_PASSWORD` | `flashsale-lab` | `postgres` (lab only; set it in `.env` to change) |
| `WR_SECRET` | lab-only value in `docker-compose.yml`; none outside Compose | token signing key, at least 32 bytes; a service without it refuses to start |
| `ADMIT_PER_SEC` | 300 | `waiting-room`: users admitted per admission step (one step a second) |
| `ACCESS_TTL_S` | 300 | `waiting-room`: access token lifetime, seconds |
