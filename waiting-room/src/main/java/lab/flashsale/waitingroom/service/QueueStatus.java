package lab.flashsale.waitingroom.service;

import java.time.Instant;

/** Where a queued user stands: still waiting, or admitted with an access token. */
public sealed interface QueueStatus {

  /** {@code ahead}: users still waiting in front; {@code etaSeconds}: admission steps until this user is in. */
  record Waiting(long ahead, long etaSeconds) implements QueueStatus {

    /** For a user at {@code position} beyond the cursor; one admission step runs about once a second. */
    static Waiting of(long position, long admitted, int admitPerSec) {
      long etaSeconds = Math.ceilDiv(position - admitted, admitPerSec);
      return new Waiting(position - admitted - 1, etaSeconds);
    }
  }

  record Admitted(String accessToken, Instant expiresAt) implements QueueStatus {}
}
