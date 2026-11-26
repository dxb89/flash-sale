package lab.flashsale.orderservice.port;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.orderservice.domain.ActiveHold;
import lab.flashsale.orderservice.domain.ConfirmResult;
import lab.flashsale.orderservice.domain.ExpiredHold;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.domain.StockSnapshot;

/** Holds and payments in the shared Redis: every write is the release or pay-confirm script. */
public interface HoldStore {

  /** The reservation the user paid for, if they paid; its order id is {@code Hold.orderIdFor} it. */
  Optional<UUID> paidReservation(String userId);

  /** The user's active hold; empty when there is none or it is being removed. */
  Optional<Hold> hold(String userId);

  /** Runs the pay-confirm script for this reservation. */
  ConfirmResult confirmPaid(String userId, UUID reservationId);

  /** Notes that the user's payment for this reservation was declined, for {@code ttl}. */
  void recordFailure(String userId, UUID reservationId, Duration ttl);

  /** Whether the user's last payment was declined, within the time recordFailure gave it. */
  boolean paymentFailed(String userId);

  /** Runs the release script: true when this call returned the unit to stock. */
  boolean release(String userId, UUID reservationId);

  /** Every member of sale:holds. */
  List<ActiveHold> activeHolds();

  /** Every paid user, with the reservation they paid for. */
  Map<String, UUID> paidReservations();

  /** Stock, active holds and paid, read together. */
  StockSnapshot snapshot();

  /** Up to {@code limit} holds whose expiry is at or before {@code now}, oldest first. */
  List<ExpiredHold> expired(Instant now, int limit);
}
