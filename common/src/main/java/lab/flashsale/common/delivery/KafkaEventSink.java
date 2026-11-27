package lab.flashsale.common.delivery;

import java.util.concurrent.CompletableFuture;
import lab.flashsale.common.Topics;
import lab.flashsale.common.event.EventCodec;
import lab.flashsale.common.event.SaleEvent;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;

/** Sends events to the orders topic, keyed by userId so one user's events stay in order. */
public final class KafkaEventSink implements EventSink {

  private final KafkaTemplate<String, String> kafka;

  public KafkaEventSink(KafkaTemplate<String, String> kafka) {
    this.kafka = kafka;
  }

  /**
   * Creates the producer and fetches the topic's metadata. With traced sends (the template's KafkaAdmin set), also
   * fetches the cluster id the template tags each span with: otherwise the template fetches it on a sale's first send,
   * under a lock every other send waits on, which stalled payments past 5 s in M8. KafkaAdmin caches it.
   */
  @Override
  public void warmUp() {
    kafka.partitionsFor(Topics.ORDERS);
    KafkaAdmin admin = kafka.getKafkaAdmin();
    if (admin != null && admin.clusterId() == null) {
      throw new IllegalStateException("Kafka cluster id not fetched");
    }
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
