package lab.flashsale.orderservice.service;

import lab.flashsale.common.PayApi;

/** The access token is missing, malformed, forged, expired or of the wrong type. */
public final class InvalidTokenException extends RuntimeException {

  public static final String CODE = PayApi.INVALID_TOKEN;

  public InvalidTokenException() {
    super(CODE, null, false, false);
  }
}
