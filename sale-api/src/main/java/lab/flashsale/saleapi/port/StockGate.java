package lab.flashsale.saleapi.port;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.saleapi.domain.Hold;

/** The stock and holds, decided atomically in one place every instance shares. */
public interface StockGate {

  /** Sets the stock to {@code units} unless it is already set (a restart mid-sale keeps it). */
  boolean initStock(int units);

  /** Units neither held nor paid for. */
  long stock();

  /**
   * What the reserve script would answer before looking at stock, read without running it: a replay, already paid,
   * or an existing hold, in the script's order. Empty when the user has no claim yet.
   */
  Optional<ReserveOutcome> priorClaim(String userId, String idempotencyKey);

  /** Runs the reserve script: at most one hold per user, never below zero stock, replays per idempotency key. */
  ReserveOutcome reserve(String userId, String idempotencyKey, UUID reservationId, Duration ttl, Instant now);
}
