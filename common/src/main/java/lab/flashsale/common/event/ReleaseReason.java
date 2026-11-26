package lab.flashsale.common.event;

import java.util.Optional;

/** Why a hold ended without a sale. */
public enum ReleaseReason {
  /** The hold expired unpaid; the sweeper released it. */
  EXPIRED("expired"),
  /** The payment failed; the unit was released at once. */
  PAYMENT_FAILED("payment_failed"),
  /** A payment succeeded after the hold had ended; it was refunded, and the user gets no unit. */
  REFUNDED("refunded");

  private final String wireName;

  ReleaseReason(String wireName) {
    this.wireName = wireName;
  }

  public String wireName() {
    return wireName;
  }

  static Optional<ReleaseReason> fromWireName(String name) {
    for (ReleaseReason reason : values()) {
      if (reason.wireName.equals(name)) {
        return Optional.of(reason);
      }
    }
    return Optional.empty();
  }
}
