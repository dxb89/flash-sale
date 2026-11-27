# Glossary

The domain words. Use them as written in code, tests and docs.

- **Sale stock** (`SALE_STOCK`): the fixed number of units on sale.
- **Stock** (`sale:stock`): units neither held nor paid for, as Redis counts them.
- **Stock gate**: the reserve Lua script, the one place that decides whether a user gets a unit.
- **Gateway**: the Nginx edge, the only service with a host port for users (Grafana has the one other, on localhost):
  it serves the sale page, routes `/queue/*` and `/sale*`, caches `GET /sale`, rate limits per IP and checks access
  tokens.
- **Sale page**: the static page the gateway serves, which joins, waits, reserves and pays through the gateway.
- **Queue position**: a user's place in the waiting room, from `INCR wr:seq`; a rejoin keeps it.
- **Admitted cursor** (`wr:admitted`): the highest queue position allowed to reserve. Only moves forward.
- **Admitter**: the scheduled job on every waiting-room instance that tries an admission step every 250 ms.
- **Admission step**: one advance of the admitted cursor, by at most `ADMIT_PER_SEC` and capped at `wr:seq`, taken by
  the instance holding the tick.
- **Tick** (`wr:tick`): the 900 ms lock (`SET NX PX`); whoever sets it takes the next admission step, so only one
  instance steps at a time.
- **Admitted user**: one whose queue position is at or below the admitted cursor; holds an access token.
- **Queue token / access token**: signed tokens (`typ` `queue` or `access`); the access token lets an admitted user
  reserve and pay.
- **Sold-out flag**: a sale-api instance's local note that the stock gate said sold out; for 1 s it answers
  `sold_out` without running the gate.
- **Idempotency key**: the client's `Idempotency-Key` for one reserve, kept with the hold in `sale:idem:*`.
- **Replay**: a reserve retried with the same idempotency key: it gets the original 201, changes nothing and publishes
  nothing.
- **Retry list** (`sale:retry`): events whose publish failed, waiting for the republisher.
- **Republisher**: the sale-api job that sends events from the retry list every second.
- **Hold** (reservation): one unit set aside for one user until it expires (`HOLD_TTL_S`) or is paid.
- **Active holds**: the members of `sale:holds`: holds that are neither paid nor released yet, including one whose key
  has expired but which the sweeper hasn't released.
- **Release**: returning a held unit to stock, at most once per hold (expiry or payment failure).
- **Paid** (order): a hold whose payment succeeded; the unit is sold. Its order id is derived from the reservation
  id, so every retry and webhook names the same order.
- **Pending payment**: a charge the provider has not decided yet; the hold stays until the webhook settles it.
- **Webhook**: the provider's signed call (`POST /webhooks/payment`) with the final result of a pending payment.
- **Late payment**: a payment that succeeds after its hold ended; it is refunded through the provider and the user
  gets no unit.
- **Stock invariant**: `stock + active holds + paid = SALE_STOCK`.
- **Sweeper**: the order-service job that releases expired holds.
- **Record**: Postgres's copy of the sale (reservation, orders), written from events; Redis decides, the record
  follows.
- **DLQ** (dead-letter queue, `flash-sale.orders.dlq`): events the consumer could not apply and stopped retrying.
- **Backstop**: the Postgres trigger that rejects a paid order past the sale stock, whatever else failed.
- **Drift**: a difference between Redis and the record, or a broken stock invariant, as the reconciler measures it.
- **Reconciler**: the order-service job that compares Redis with Postgres, repairs gaps and checks the stock invariant.
