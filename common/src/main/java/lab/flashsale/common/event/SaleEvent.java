package lab.flashsale.common.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One event on {@link lab.flashsale.common.Topics#ORDERS}. {@code eventId} is unique per event, so a consumer can drop
 * a redelivery; the type is the payload's.
 */
public record SaleEvent(UUID eventId, String userId, UUID reservationId, Instant occurredAt, EventPayload payload) {

  public SaleEvent {
    Objects.requireNonNull(eventId, "eventId");
    Objects.requireNonNull(userId, "userId");
    Objects.requireNonNull(reservationId, "reservationId");
    Objects.requireNonNull(occurredAt, "occurredAt");
    Objects.requireNonNull(payload, "payload");
  }

  public EventType type() {
    return payload.type();
  }

  /** A new event with a fresh random id. */
  public static SaleEvent of(String userId, UUID reservationId, Instant occurredAt, EventPayload payload) {
    return new SaleEvent(UUID.randomUUID(), userId, reservationId, occurredAt, payload);
  }
}
