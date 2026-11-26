package lab.flashsale.orderservice.port;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.orderservice.domain.ConfirmResult;
import lab.flashsale.orderservice.domain.ExpiredHold;
import lab.flashsale.orderservice.domain.Hold;

/** Holds and payments in the shared Redis: every write is the release or pay-confirm script. */
public interface HoldStore {

  /** The order of the user's paid hold, if they paid. */
  Optional<UUID> paidOrder(String userId);

  /** The user's active hold; empty when there is none or it is being removed. */
  Optional<Hold> hold(String userId);

  /** Runs the pay-confirm script for this reservation, recording {@code orderId} as the user's order. */
  ConfirmResult confirmPaid(String userId, UUID reservationId, UUID orderId);

  /** Notes that the user's payment for this reservation was declined, for {@code ttl}. */
  void recordFailure(String userId, UUID reservationId, Duration ttl);

  /** Whether the user's last payment was declined, within the time recordFailure gave it. */
  boolean paymentFailed(String userId);

  /** Runs the release script: true when this call returned the unit to stock. */
  boolean release(String userId, UUID reservationId);

  /** Up to {@code limit} holds whose expiry is at or before {@code now}, oldest first. */
  List<ExpiredHold> expired(Instant now, int limit);
}
