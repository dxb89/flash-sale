package lab.flashsale.saleapi.port;

import java.util.Optional;
import lab.flashsale.saleapi.domain.Hold;

/** What the stock gate decided for one reserve call. */
public sealed interface ReserveOutcome {

  /** A new hold: one unit left stock. */
  record Reserved(Hold hold) implements ReserveOutcome {}

  /** The same idempotency key reserved before: the original hold, nothing changed. */
  record Replayed(Hold hold) implements ReserveOutcome {}

  record SoldOut() implements ReserveOutcome {}

  /** The user already holds a unit; empty while payment or release is removing that hold. */
  record AlreadyHolds(Optional<Hold> hold) implements ReserveOutcome {}

  record AlreadyPaid() implements ReserveOutcome {}
}
