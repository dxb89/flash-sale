package lab.flashsale.common;

/** Every Kafka topic name the services share. */
public final class Topics {

  /** Reservation and order events, keyed by userId so one user's events stay in order. */
  public static final String ORDERS = "flash-sale.orders";
  /** Events that failed processing after their retries. */
  public static final String ORDERS_DLQ = "flash-sale.orders.dlq";

  private Topics() {}
}
