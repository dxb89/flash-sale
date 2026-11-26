package lab.flashsale.waitingroom.service;

import java.util.regex.Pattern;

/** A user id from the X-User-Id header: 1 to 64 letters, digits, '-' or '_' (SPEC.md, join). */
public record UserId(String value) {

  private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_-]{1,64}");

  public UserId {
    if (value == null || !FORMAT.matcher(value).matches()) {
      throw new InvalidUserIdException();
    }
  }
}
