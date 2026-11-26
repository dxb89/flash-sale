package lab.flashsale.waitingroom.service;

/** The user id is missing or not 1 to 64 characters of letters, digits, '-' and '_'. */
public final class InvalidUserIdException extends RuntimeException {

  public static final String CODE = "invalid_user_id";

  public InvalidUserIdException() {
    super(CODE, null, false, false);
  }
}
