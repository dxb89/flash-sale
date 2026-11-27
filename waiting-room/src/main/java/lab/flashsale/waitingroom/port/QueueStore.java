package lab.flashsale.waitingroom.port;

import java.time.Duration;
import java.util.OptionalLong;
import lab.flashsale.waitingroom.domain.QueueLevels;

/** The shared queue state every waiting-room instance reads and writes. */
public interface QueueStore {

  /** The user's queue position, handed out on first join and the same on every rejoin. */
  long join(String userId);

  /** The position the user holds, or empty if they never joined. */
  OptionalLong position(String userId);

  /** The admitted cursor: the highest position allowed to reserve. */
  long admitted();

  /** The last position handed out and the admitted cursor, read together. */
  QueueLevels levels();

  /**
   * Runs one admission step if no instance ran one within {@code tick}: advances the cursor by at most {@code step},
   * never past the last position handed out. Returns the cursor, or empty if another instance holds the tick.
   */
  OptionalLong tryAdmitStep(Duration tick, long step);
}
