package lab.flashsale.saleapi.service;

/** The Idempotency-Key header is missing or not 1 to 64 letters, digits, '-' or '_'. */
public final class InvalidIdempotencyKeyException extends RuntimeException {

  public static final String CODE = "invalid_idempotency_key";

  public InvalidIdempotencyKeyException() {
    super(CODE, null, false, false);
  }
}
