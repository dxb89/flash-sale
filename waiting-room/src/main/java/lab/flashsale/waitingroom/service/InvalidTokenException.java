package lab.flashsale.waitingroom.service;

/** The token is missing, malformed, forged, expired, of the wrong type, or names a user the queue doesn't know. */
public final class InvalidTokenException extends RuntimeException {

  public static final String CODE = "invalid_token";

  public InvalidTokenException() {
    super(CODE, null, false, false);
  }
}
