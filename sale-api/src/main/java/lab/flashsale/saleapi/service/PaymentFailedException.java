package lab.flashsale.saleapi.service;

import lab.flashsale.common.PayApi;

/** The payment was declined; the hold was released. */
public final class PaymentFailedException extends RuntimeException {

  public static final String CODE = PayApi.PAYMENT_FAILED;

  public PaymentFailedException() {
    super(CODE, null, false, false);
  }
}
