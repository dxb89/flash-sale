# 7. The load test: one machine, one IP, latency judged at the edge

Date: 2026-11-27
Status: Accepted; since M8 the measured order counts each user's first reservation, and the chaos run reports it
without judging it (docs/CHAOS.md)

## Context

`SPEC.md` (M7) asks for a k6 journey ramping to 10,000 virtual users against 100 units, with thresholds on p99
latency, and post-run checks that paid orders never exceed the stock, no user has two reservations, stock is never
negative, and queue order matches reservation order. The lab is one 6-core machine: the load generator shares it
with the stack, and every virtual user has the same IP. The user decided the open points on 2026-11-27.

## Decision

- **One IP:** the run raises the gateway's per-IP rates and bursts (`GATEWAY_RATE_*`, `GATEWAY_BURST_*`); everything
  else runs as configured. The default limits stay checked by `scripts/check-gateway.sh`. Trusting a client-sent
  address (X-Forwarded-For) was rejected: it would put a trust rule into the production config.
- **Bursts as config:** nginx counts limits per millisecond, so a fixed burst caps one IP at burst + 1 requests per
  millisecond at any rate (the single-IP run got 0.03% 429s). This corrects ADR 0006, which kept them fixed.
- **k6 in Compose:** `grafana/k6:2.4.0` under the `loadtest` profile, capped at 2 cores with `GOMAXPROCS=2`, on the
  Compose network. Rootless Docker forwards the host port in user space, which would add its own latency.
- **Warm-up:** 45 s of users who never touch the stock, then the sale's users. Thresholds count only the latter, and
  the cold numbers are recorded too. This is the usual practice for JVM services: a sale opens on services that have
  been running.
- **N5 at the edge:** the gateway's own request time decides (`loadtest/edge-latency.sh`), as edge SLOs usually are.
  k6's latency thresholds stay as the client's view, since on this machine k6's own CPU adds up to a second; its
  other thresholds (no unexpected answer, no negative stock seen) must hold.
- **Queue order:** strict order between queue position and reservation time can't hold, because users learn of their
  admission by polling every 1 to 3 s, and returned units go to whoever asks next. The check is exact where Redis
  allows it:
  - every user has one position;
  - positions run 1 to `wr:seq` with none skipped or repeated;
  - admission never passed the last position;
  - every reservation's user was admitted.

  It is measured for the rest: in the first `SALE_STOCK` reservations, a user ahead in the queue may reserve after
  one behind by at most 3 s of admissions (3 x `ADMIT_PER_SEC` positions), and the largest such distance is reported.

## Consequences

- Latency numbers on this machine are an upper bound: the stack competes with k6 for CPU.
- The run proves the invariants at the lab's scale. 10K units and 10M users are a design target the lab doesn't
  reach.
- "Every reservation's user was admitted" checks positions against the admitted cursor at the end. The token check (M2)
  is what keeps anyone from reserving before their turn.
