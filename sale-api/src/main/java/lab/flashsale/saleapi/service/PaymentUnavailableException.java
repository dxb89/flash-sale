package lab.flashsale.saleapi.service;

/** order-service did not answer in time; the hold is untouched, so the call can be repeated. */
public final class PaymentUnavailableException extends RuntimeException {

  public static final String CODE = "payment_unavailable";

  public PaymentUnavailableException() {
    super(CODE, null, false, false);
  }
}
