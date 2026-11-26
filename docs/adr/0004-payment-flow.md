# 4. Payment flow: one charge per hold, settled by script, mock provider behind a real provider's port

Date: 2026-11-26
Status: Accepted

## Context

`SPEC.md` asks for `POST /sale/pay` forwarded to order-service, a payment provider called with an idempotency key, a
webhook for ambiguous results, release on failure, and a refund for a success that comes after the hold ended. It
leaves open how order-service learns the user, what pay answers while a result is pending, and how the lab's mock
behaves with two order-service replicas. The user decided each open point on 2026-11-26.

## Decision

- **Who pays:** sale-api checks the access token, then forwards it unchanged; order-service verifies it again and
  takes the user from its `sub` (CLAUDE.md, Invariant 5). No userId travels in a body.
- **One charge per hold:** the idempotency key is the reservation id, and the order id is derived from it
  (`UUID.nameUUIDFromBytes("order:" + reservationId)`). Every retry, every replica and every webhook therefore names
  the same charge and the same order.
- **Settled by script:** the pay-confirm script marks the hold paid only if its `sale:holds` member is still there,
  the same `ZREM` gate the release script uses, so a payment and a release never both win. It returns "already
  paid" for a repeat, so a second webhook can't refund a payment that went through. The release script returns the
  unit whenever its member was still in the set (`SPEC.md`'s first version lost a unit when the user had re-reserved
  after a TTL expiry).
- **Answers:** 200 `{orderId}`, 202 pending (repeat the call to learn the outcome), 410 `expired`, 402
  `payment_failed`, and from sale-api 503 `payment_unavailable` when order-service doesn't answer within 5 s.
- **A late success** is refunded through the provider and published as `reservation.released` (`refunded`).
- **The mock provider** sits behind a `PaymentProvider` port a real provider would implement. Each charge is decided
  once per key and kept in Redis (`mockpay:*`), so both replicas see one charge. A pending charge settles after a
  delay, and the mock posts the result to the webhook, signed with HMAC-SHA256 (`PAYMENT_WEBHOOK_SECRET`) like a
  real provider, up to three times.

## Consequences

- order-service needs `WR_SECRET` as well as sale-api.
- A pending charge whose replica dies before it settles stays pending: the mock settles from an in-process timer
  (`shortcut:` in `MockPaymentProvider`). The hold then expires, and the sweeper returns the unit. A real provider
  settles on its side.
- The mock posts webhooks to its own replica on localhost; a real provider posts to the public webhook URL, which
  the gateway must then route (it doesn't in the lab).
