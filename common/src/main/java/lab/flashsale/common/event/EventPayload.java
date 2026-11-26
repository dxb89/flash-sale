package lab.flashsale.common.event;

import java.time.Instant;
import java.util.UUID;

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

  /** The hold was paid: the unit is sold. {@code paymentRef} is the provider's reference for the charge. */
  record OrderPaid(UUID orderId, String paymentRef, Instant paidAt) implements EventPayload {
    @Override
    public EventType type() {
      return EventType.ORDER_PAID;
    }
  }

  /** The hold ended without a sale; its unit went back to stock (or already had, for a refund). */
  record ReservationReleased(ReleaseReason reason) implements EventPayload {
    @Override
    public EventType type() {
      return EventType.RESERVATION_RELEASED;
    }
  }
}
