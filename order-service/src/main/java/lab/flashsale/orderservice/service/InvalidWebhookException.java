package lab.flashsale.orderservice.service;

/** The webhook's signature or body is not valid; nothing was applied. */
public final class InvalidWebhookException extends RuntimeException {

  public static final String CODE = "invalid_webhook";

  public InvalidWebhookException() {
    super(CODE, null, false, false);
  }
}
