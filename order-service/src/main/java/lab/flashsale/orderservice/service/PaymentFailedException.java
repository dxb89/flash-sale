package lab.flashsale.orderservice.service;

import lab.flashsale.common.PayApi;

/** The provider declined the payment; the hold was released. */
public final class PaymentFailedException extends RuntimeException {

  public static final String CODE = PayApi.PAYMENT_FAILED;

  public PaymentFailedException() {
    super(CODE, null, false, false);
  }
}
