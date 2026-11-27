package lab.flashsale.waitingroom.domain;

/** The queue at one moment: the last position handed out and the admitted cursor. */
public record QueueLevels(long lastPosition, long admitted) {

  /** Users who joined and are not admitted yet. */
  public long waiting() {
    return Math.max(0, lastPosition - admitted);
  }
}
