# Chaos

What `loadtest/chaos.sh` does to the stack, what was observed, and what it made us fix (SPEC.md, M8).

## The run

- **The load:** the k6 journey (`loadtest/journey.js`) with 10,000 users. The stock is the design target's, 10,000
  units, and admission is slow, 50 a second, so users keep reserving and paying for the whole run (decided by the
  user). It runs on a fresh stack with 3 sale-api, 2 waiting-room and 2 order-service replicas, on the lab machine
  `loadtest/RESULTS.md` describes.
- **The actions,** 40 s after the users start, about 20 s apart:
  1. restart redis;
  2. kill one sale-api replica, and start it again after 20 s (Docker doesn't restart a killed container; an
     orchestrator would replace it);
  3. pause postgres for 30 s.
- **The dashboard:** each action is marked on it (a red annotation, tag `chaos`).
- **The checks:** after each action, once the stack is healthy again, the stock invariant is read in one atomic Redis
  step while the users keep going. After the run comes every post-run check (`loadtest/check-invariants.sh`). The
  measured reservation order is reported there, not judged, because every action stops users for a while (decided by
  the user). The exact queue checks still decide.

## Run of 2026-11-27

`loadtest/chaos.sh` exit 0, on the final code, after the fixes below. (The runs before this one had 1 order-service:
the scale command missed it.)

| After | stock + holds + paid | The dashboard showed |
| --- | --- | --- |
| restart redis | 8,393 + 26 + 1,581 = 10,000 | gateway 503s for a few seconds (joins, status and reserves fail closed while Redis is away); no stale view was counted: the restart took about 2 s, and the gateway's cache answered nearly every view meanwhile |
| kill a sale-api replica | 5,030 + 36 + 4,934 = 10,000 | "Replicas up" for sale-api 3 → 2 → 3; reserves kept going on the two left |
| pause postgres 30 s | 2,438 + 27 + 7,535 = 10,000 | the consumer backlog rose (10,797 events in an earlier run, with 1 order-service) and drained after the unpause; payments kept working, because Redis decides |

- **Users:** 8,680 bought a unit during the run, and none saw a negative stock (the journey's `stock_seen`).
- **The stock invariant:** its drift stayed at 0 throughout.
- **After the run:** every post-run check passed. Paid 8,680 in Redis and Postgres alike; one reservation per user at
  a time and one order each; positions with none skipped, and every reservation's user admitted. Redis and Postgres
  agree.
- **The measured order:** at most 795 positions out of order across 8,723 users' first reservations, about 16 s of
  admissions, as long as the outages stopped users (reported).
- **Restarts:** no container restarted on its own.
- **In an earlier run (1 order-service, before the final fixes):**
  - the dashboard's marks were all there;
  - the alerts `ConsumerLagging` (from the pause), `GatewayErrors` (the restart) and `ReserveSlow` (reserve's p99
    over 300 ms across a run with outages in it) fired;
  - one reserve's event was lost with the killed replica, and the reconciler recorded it.

  `ServiceDown` didn't fire: the killed replica left Docker's DNS, and with it Prometheus's targets, within its 30 s.
  The new `ReplicaLost` (fewer replicas than in the last 10 minutes) covers that case; it was added after this run.

## What the runs found, and the fixes

1. **waiting-room crash loop after the redis restart.** Each restarted waiting-room took the whole backlog of retrying
   users at once, since nothing bounded its requests in flight. It grew from 50 MB to 500 MB in 30 s and was killed at
   its 512 MB limit, five times per replica. Paid units fell to about 1,700 for the run, against 8,827 since the fix.
   The invariants held throughout, because stock decisions fail closed, but this is failing, not degrading.
   - **Fix (decided by the user):** the gateway gives each waiting-room and sale-api replica at most
     `GATEWAY_MAX_CONNS` (256) requests at once (nginx `max_conns`); past that, it answers 503 `unavailable` at once.
   - **Since:** no restart, waiting-room's memory peaked at 342 MB.
2. **The JVM's heap share.** `MaxRAMPercentage=75` left 128 MB of a 512 MB container for everything outside the heap.
   It is now 60% in all three services. On its own this didn't stop the crash loop: the growth was outside the heap.
3. **Consumer lag read 0 through the postgres pause.** The Kafka client's `records-lag-max` updates only when the
   consumer polls, and a consumer stuck retrying one event doesn't. order-service now reads the backlog from the
   broker (`order_service_consumer_backlog`: each partition's newest offset less the group's committed one), and the
   lag alert and the dashboard use it.
4. **The record check failed on a correct repair.** `scripts/check-record.sh --events` required the created events
   and the rows to match exactly, so a reservation the reconciler recorded after its event was lost in the kill failed
   it. It now checks that every created event has a row, and counts rows recorded without one.
5. **The queue-order check counted second reservations.** A user who reserves again after a declined payment or an
   expired hold isn't out of turn. The check now uses each user's first reservation. M7's runs are unchanged by this,
   because their sell-out was over before any second reservation.
6. **k6 restarted the stack unscaled.** `docker compose run k6` starts k6's dependencies, and with a Compose file edited
   since the stack came up, it recreated them at one replica each. It now runs with `--no-deps`.
7. **The journey hammered joins.** A failed join ended the user's iteration, and k6 started a new user at once, so
   joins grew in a storm as the queue failed. The user now retries as the same person after 1 to 3 s, as on the sale
   page.

## Open

- **Redis errors on reserve.** A reserve that meets a Redis error reaches Spring's default 500 handler. It fails
  closed, but answers 500 with Spring's error body, not the gateway's 503 `{"error":"unavailable"}`.
- **A lost replica alerts through `ReplicaLost`,** added after the run: `ServiceDown` can't see a replica that leaves
  Docker's DNS within its 30 s.
