package lab.flashsale.orderservice.service;

import lab.flashsale.common.PayApi;

/** The user has no active hold to pay: it expired, was released, or never existed. */
public final class HoldExpiredException extends RuntimeException {

  public static final String CODE = PayApi.EXPIRED;

  public HoldExpiredException() {
    super(CODE, null, false, false);
  }
}
