package lab.flashsale.orderservice.domain;

/** The consumer group that writes the orders topic into Postgres: its listener and its backlog gauge name it. */
public final class RecordConsumer {

  public static final String GROUP = "order-writers";

  private RecordConsumer() {}
}
