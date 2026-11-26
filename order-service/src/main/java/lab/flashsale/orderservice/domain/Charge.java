package lab.flashsale.orderservice.domain;

import java.math.BigDecimal;
import java.util.UUID;

/** One charge for one hold. The idempotency key is the reservation id: a retried charge is the same charge. */
public record Charge(String userId, UUID reservationId, BigDecimal amount) {

  public String idempotencyKey() {
    return keyFor(reservationId);
  }

  /** The provider's idempotency key for a reservation's charge (and its refund). */
  public static String keyFor(UUID reservationId) {
    return reservationId.toString();
  }
}
