# Status

## Milestones

| Milestone | State | Check result |
| --- | --- | --- |
| M1 Skeleton and infrastructure | done (merged 2026-11-26) | see below |
| M2 Waiting room | not started | |
| M3 Sale API and the stock gate | not started | |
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

## Open items

- Static Compose test (only the gateway publishes a port; every service has a healthcheck and a memory limit):
  add in M6, when the gateway exists.
- ArchUnit layer test: add in M2, with the first layered code.
- Service health doesn't cover Redis, Kafka or Postgres yet: their client starters arrive with the milestones that
  use them (M2, M3, M5), and their health indicators with them.
