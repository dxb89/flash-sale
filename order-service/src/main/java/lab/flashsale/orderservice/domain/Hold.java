package lab.flashsale.orderservice.domain;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/** A user's hold on one unit, until {@code expiresAt} unless paid. */
public record Hold(UUID reservationId, Instant expiresAt) {

  public UUID orderId() {
    return orderIdFor(reservationId);
  }

  /** The order id a payment of this reservation gets: derived, so every retry and webhook names the same order. */
  public static UUID orderIdFor(UUID reservationId) {
    return UUID.nameUUIDFromBytes(("order:" + reservationId).getBytes(StandardCharsets.UTF_8));
  }
}
