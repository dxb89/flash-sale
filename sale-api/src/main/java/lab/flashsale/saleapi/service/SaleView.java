package lab.flashsale.saleapi.service;

import java.math.BigDecimal;

/** The public view of the sale; {@code stock} is approximate, since it changes with every reserve. */
public record SaleView(String item, BigDecimal price, String currency, SaleStatus status, long stock) {

  /** Payment is a mock, so the currency is fixed. */
  public static final String CURRENCY = "EUR";
}
