# 3. Event wire format: JSON envelope, one typed payload per event type

Date: 2026-11-26
Status: Accepted

## Context

`SPEC.md` fixes the envelope of every event on `flash-sale.orders`: `eventId, type, userId, reservationId,
occurredAt, payload`. It leaves the payload's shape open. Producers (sale-api, order-service) and the consumer
(order-service) are separate deployables, and CLAUDE.md asks that a Kafka message go through a validator into a
record, never a cast.

## Decision

- `SaleEvent` in `common` is the envelope; its payload is a sealed `EventPayload` with one record per event type
  (M3: `ReservationCreated(expiresAt)`; M4 and M5 add theirs). The type on the wire is the payload's.
- `EventCodec` in `common` is the only code that writes or reads the JSON: UUIDs and ISO-8601 instants as strings,
  the payload as a nested object. Decoding checks every field and throws `InvalidEventException` (a permanent error:
  straight to the DLQ) for anything malformed or of an unknown type.
- Kafka keys are the userId; values are the JSON string (`StringSerializer`).

The user chose a typed payload over a `Map<String, String>` (2026-11-26).

## Consequences

- Adding an event type means a new enum constant, payload record and two codec branches; the compiler flags a codec
  switch that misses one.
- A consumer running older code rejects a new type as invalid. Per CLAUDE.md, Invariant 10, deploy consumers that
  understand a new type before producers emit it.
- A hand-written codec instead of Jackson polymorphism: the format is visible in one file and tested byte for byte.
