package lab.flashsale.orderservice.domain;

/** Stock, active holds and paid units, read in one atomic step; they add up to the sale stock (Invariant 1). */
public record StockSnapshot(long stock, long activeHolds, long paid) {

  /** How far the three are from the sale stock: 0 when Invariant 1 holds. */
  public long drift(long saleStock) {
    return stock + activeHolds + paid - saleStock;
  }
}
