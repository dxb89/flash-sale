package lab.flashsale.orderservice.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** One write to the record, decided by {@link Transitions}. */
public sealed interface RecordChange {

  /** A new reservation row; the expiry is unknown when a paid or released event creates it. */
  record InsertReservation(UUID id, String userId, ReservationStatus status, Optional<Instant> expiresAt)
      implements RecordChange {}

  /** Moves a reservation on, if it is still at {@code version} (it is locked, so it is). */
  record UpdateStatus(UUID id, ReservationStatus status, int version) implements RecordChange {}

  /** A reservation.created that came after a later event still knows the expiry. */
  record FillExpiry(UUID id, Instant expiresAt) implements RecordChange {}

  record InsertOrder(UUID orderId, UUID reservationId, String paymentRef, Instant paidAt) implements RecordChange {}
}
