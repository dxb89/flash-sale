package lab.flashsale.saleapi.service;

import java.time.Instant;

/** Where the sale stands (SPEC.md, F1). */
public enum SaleStatus {
  UPCOMING("upcoming"),
  LIVE("live"),
  SOLD_OUT("sold_out");

  private final String wireName;

  SaleStatus(String wireName) {
    this.wireName = wireName;
  }

  public String wireName() {
    return wireName;
  }

  /** Upcoming before the start, then sold out once no stock is left, live otherwise. */
  public static SaleStatus of(Instant now, Instant startAt, long stock) {
    if (now.isBefore(startAt)) {
      return UPCOMING;
    }
    return stock <= 0 ? SOLD_OUT : LIVE;
  }
}
