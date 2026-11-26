package lab.flashsale.common.event;

import java.time.Instant;

/** The part of an event that depends on its type; one record per event type. */
public sealed interface EventPayload {

  EventType type();

  /** A hold was created; it lasts until {@code expiresAt} unless paid. */
  record ReservationCreated(Instant expiresAt) implements EventPayload {
    @Override
    public EventType type() {
      return EventType.RESERVATION_CREATED;
    }
  }
}
