# 5. The record in Postgres: idempotent consumer, errors split by kind, a reconciler that follows Redis

Date: 2026-11-26
Status: Accepted

## Context

`SPEC.md` gives the tables, the consumer rules (one transaction per event, `processed_events`, valid transitions
only, offsets after commit, retries then the DLQ, pause while Postgres is down) and a reconciler. Four points needed
a decision, which the user made on 2026-11-26:

- `reservation.user_id UNIQUE` contradicts re-reserving after a release.
- `sale:paid` held the order id, which can't be traced back to its reservation.
- "Three retries, then the DLQ" contradicts "pause while Postgres is down".
- M4 left succeeded charges that never became an order.

## Decision

- **Schema:** `reservation.user_id` is not unique; a partial unique index allows one `paid` row per user. A
  `sale_settings` table holds `sale_stock` (from `SALE_STOCK` at startup) for the backstop trigger, which takes an
  advisory lock before counting paid orders.
- **Transitions** are one pure function (`Transitions.decide`): reserved → paid and reserved → released only; a paid
  or released event that comes first creates the row; a late created fills the expiry; everything else is stale,
  ignored and counted. The JDBC adapter locks the row (`SELECT … FOR UPDATE`) for the decision.
- **Errors:** transient (Postgres unreachable) retried with backoff until it is back; permanent (an undecodable
  event, an integrity violation such as the backstop) straight to the DLQ; anything else three retries, then the DLQ.
  A concurrent insert of the same row is a retryable concurrency failure, not an integrity violation.
- **`sale:paid` holds the reservation id**, so the reconciler can rebuild a lost paid order exactly.
- **Reconciler:** reads Postgres first, then Redis (a reserve between the reads is not mistaken for a lost hold),
  repairs through the same transitions without claiming an event id, and only a gap seen on two passes in a row (one
  seen once may be an event still in flight, whose payment reference and time a repair would only guess), releases
  holds the sweeper missed by more than 10 s, refunds succeeded charges with no order and no hold, and measures the
  invariant and the gap.

## Consequences

- Every replica's reconciler runs; each step is idempotent, so two at once repeat work but never disagree.
- A rebuilt paid order takes its payment reference from the provider's charge list; if the provider no longer lists
  it, the reference is "unknown (reconciled)".
- A released row rebuilt by the reconciler doesn't know why the hold ended (no reason column in the record).
