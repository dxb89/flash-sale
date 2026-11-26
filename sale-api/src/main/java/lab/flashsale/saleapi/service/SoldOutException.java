package lab.flashsale.saleapi.service;

/** No stock left. */
public final class SoldOutException extends RuntimeException {

  public static final String CODE = "sold_out";

  public SoldOutException() {
    super(CODE, null, false, false);
  }
}
