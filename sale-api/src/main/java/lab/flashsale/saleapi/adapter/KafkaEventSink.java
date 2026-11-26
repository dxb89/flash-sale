package lab.flashsale.saleapi.adapter;

import java.util.concurrent.CompletableFuture;
import lab.flashsale.common.Topics;
import lab.flashsale.common.event.EventCodec;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.saleapi.port.EventSink;
import org.springframework.kafka.core.KafkaTemplate;

/** Sends events to the orders topic, keyed by userId so one user's events stay in order. */
public final class KafkaEventSink implements EventSink {

  private final KafkaTemplate<String, String> kafka;

  public KafkaEventSink(KafkaTemplate<String, String> kafka) {
    this.kafka = kafka;
  }

  @Override
  public void warmUp() {
    kafka.partitionsFor(Topics.ORDERS); // creates the producer and fetches the topic's metadata
  }

  @Override
  public CompletableFuture<Void> send(SaleEvent event) {
    try {
      return kafka.send(Topics.ORDERS, event.userId(), EventCodec.encode(event)).thenApply(sent -> null);
    } catch (RuntimeException e) { // send() itself throws when the broker's metadata is unavailable (max.block.ms)
      return CompletableFuture.failedFuture(e);
    }
  }
}
