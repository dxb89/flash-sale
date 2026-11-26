package lab.flashsale.orderservice.domain;

import java.util.Optional;
import java.util.UUID;
import lab.flashsale.common.event.EventPayload;

/**
 * The record's state machine (SPEC.md, Consuming): only reserved → paid and reserved → released move a reservation;
 * anything else is stale and ignored. Events of one reservation may come in any order (a republish from sale:retry,
 * the reconciler), so a paid or released event can create the row itself, and a late created only fills the expiry.
 */
public final class Transitions {

  private Transitions() {}

  public static Decision decide(Optional<ReservationRow> current, String userId, UUID reservationId,
      EventPayload payload) {
    return switch (payload) {
      case EventPayload.ReservationCreated created -> current
          .map(row -> row.expiresAt().isEmpty()
              ? Decision.stale("created after " + row.status().column(),
                  new RecordChange.FillExpiry(reservationId, created.expiresAt()))
              : Decision.stale("already " + row.status().column()))
          .orElseGet(() -> Decision.of(new RecordChange.InsertReservation(reservationId, userId,
              ReservationStatus.RESERVED, Optional.of(created.expiresAt()))));
      case EventPayload.OrderPaid paid -> {
        var order = new RecordChange.InsertOrder(paid.orderId(), reservationId, paid.paymentRef(), paid.paidAt());
        if (current.isEmpty()) {
          yield Decision.of(
              new RecordChange.InsertReservation(reservationId, userId, ReservationStatus.PAID, Optional.empty()),
              order);
        }
        ReservationRow row = current.get();
        yield row.status() == ReservationStatus.RESERVED
            ? Decision.of(new RecordChange.UpdateStatus(reservationId, ReservationStatus.PAID, row.version()), order)
            : Decision.stale("paid while " + row.status().column());
      }
      case EventPayload.ReservationReleased released -> {
        if (current.isEmpty()) {
          yield Decision.of(
              new RecordChange.InsertReservation(reservationId, userId, ReservationStatus.RELEASED, Optional.empty()));
        }
        ReservationRow row = current.get();
        yield row.status() == ReservationStatus.RESERVED
            ? Decision.of(new RecordChange.UpdateStatus(reservationId, ReservationStatus.RELEASED, row.version()))
            : Decision.stale(released.reason().wireName() + " while " + row.status().column());
      }
    };
  }
}
