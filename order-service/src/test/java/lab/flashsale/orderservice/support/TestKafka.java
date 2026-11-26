package lab.flashsale.orderservice.support;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import lab.flashsale.common.Topics;
import lab.flashsale.common.event.EventCodec;
import lab.flashsale.common.event.SaleEvent;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;

/** One real Kafka for the whole test run (the image the stack runs), started on first use. */
public final class TestKafka {

  public static final KafkaContainer CONTAINER = new KafkaContainer("apache/kafka:3.9.2").withStartupAttempts(3);

  static {
    CONTAINER.start();
  }

  private TestKafka() {}

  /** A producer configured like the service's (application.yml). */
  public static KafkaTemplate<String, String> newTemplate() {
    return newTemplate(CONTAINER.getBootstrapServers(), 1000);
  }

  public static KafkaTemplate<String, String> newTemplate(String bootstrapServers, int maxBlockMs) {
    Map<String, Object> config = Map.of(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
        ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
        ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
        ProducerConfig.ACKS_CONFIG, "all",
        ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true,
        ProducerConfig.MAX_BLOCK_MS_CONFIG, maxBlockMs);
    return new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(config));
  }

  /**
   * Every event on the orders topic whose userId matches, read from the start until {@code expected} are found or
   * {@code wait} passes; then reads on for {@code settle} more, to catch any extra event.
   */
  public static List<SaleEvent> events(Predicate<String> userId, int expected, Duration wait, Duration settle) {
    Map<String, Object> config = Map.of(
        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, CONTAINER.getBootstrapServers(),
        ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
        ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
        ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
        ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    List<SaleEvent> found = new ArrayList<>();
    try (var consumer = new KafkaConsumer<String, String>(config)) {
      consumer.subscribe(List.of(Topics.ORDERS));
      long deadline = System.nanoTime() + wait.toNanos();
      long settleUntil = Long.MAX_VALUE;
      while (System.nanoTime() < Math.min(deadline, settleUntil)) {
        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
          SaleEvent event = EventCodec.decode(record.value());
          if (userId.test(event.userId())) {
            found.add(event);
          }
        }
        if (found.size() >= expected && settleUntil == Long.MAX_VALUE) {
          settleUntil = System.nanoTime() + settle.toNanos();
        }
      }
    }
    return found;
  }
}
