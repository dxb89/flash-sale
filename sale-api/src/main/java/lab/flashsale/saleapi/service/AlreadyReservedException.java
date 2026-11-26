package lab.flashsale.saleapi.service;

import java.util.Optional;
import lab.flashsale.saleapi.domain.Hold;

/** The user already holds a unit (returned when known) or has already paid for one. */
public final class AlreadyReservedException extends RuntimeException {

  public static final String CODE = "already_reserved";

  private final transient Optional<Hold> hold;

  public AlreadyReservedException(Optional<Hold> hold) {
    super(CODE, null, false, false);
    this.hold = hold;
  }

  public Optional<Hold> hold() {
    return hold;
  }
}
