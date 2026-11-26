package lab.flashsale.common;

/** The contract between sale-api and order-service's pay endpoint: route, answer fields and error codes. */
public final class PayApi {

  /** POST with the user's Bearer access token. */
  public static final String PATH = "/internal/pay";
  /** The field of a 200 answer. */
  public static final String ORDER_ID = "orderId";
  /** A 202 answer: {@code {"status":"pending"}}. */
  public static final String STATUS = "status";
  public static final String PENDING = "pending";

  /** Error codes, in {@code {"error": code}}. */
  public static final String INVALID_TOKEN = "invalid_token";
  public static final String EXPIRED = "expired";
  public static final String PAYMENT_FAILED = "payment_failed";

  private PayApi() {}
}
