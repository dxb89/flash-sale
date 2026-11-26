package lab.flashsale.saleapi.service;

/** The sale has not started yet. */
public final class NotStartedException extends RuntimeException {

  public static final String CODE = "not_started";

  public NotStartedException() {
    super(CODE, null, false, false);
  }
}
