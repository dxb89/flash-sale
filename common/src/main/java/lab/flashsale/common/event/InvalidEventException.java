package lab.flashsale.common.event;

/** A message that is not a valid event: retrying cannot fix it. */
public final class InvalidEventException extends RuntimeException {

  public InvalidEventException(String reason) {
    super(reason, null, false, false);
  }
}
