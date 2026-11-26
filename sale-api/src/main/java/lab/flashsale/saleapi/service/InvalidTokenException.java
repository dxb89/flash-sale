package lab.flashsale.saleapi.service;

/** The access token is missing, malformed, forged, expired or of the wrong type. */
public final class InvalidTokenException extends RuntimeException {

  public static final String CODE = "invalid_token";

  public InvalidTokenException() {
    super(CODE, null, false, false);
  }
}
