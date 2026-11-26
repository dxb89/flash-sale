package lab.flashsale.saleapi.service;

import java.util.regex.Pattern;

/** The client's Idempotency-Key: 1 to 64 letters, digits, '-' or '_' (a UUID fits). */
public record IdempotencyKey(String value) {

  private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_-]{1,64}");

  public IdempotencyKey {
    if (value == null || !FORMAT.matcher(value).matches()) {
      throw new InvalidIdempotencyKeyException();
    }
  }
}
