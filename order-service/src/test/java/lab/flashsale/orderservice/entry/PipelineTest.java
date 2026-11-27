package lab.flashsale.orderservice.entry;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import lab.flashsale.common.Topics;
import lab.flashsale.common.event.EventCodec;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.orderservice.config.PipelineConfig;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.domain.RecordConsumer;
import lab.flashsale.orderservice.service.EventRecorder;
import lab.flashsale.orderservice.support.StackContainers;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The consumer as it runs: the real listener container, error handler, Kafka and Postgres. */
@SpringBootTest(properties = {
    "order.secret=test-secret-0123456789abcdef-0123",
    "order.payment.webhook-secret=webhook-secret-0123456789abcdef-01",
    // Small polls, so stopping the consumer lands mid-batch rather than after everything was consumed.
    "spring.kafka.consumer.max-poll-records=5",
    // Short database timeouts, so attempts fail fast while Postgres is paused and the retry policy is exercised.
    "spring.datasource.hikari.connection-timeout=500",
    "spring.datasource.hikari.validation-timeout=250",
    "spring.datasource.hikari.data-source-properties.socketTimeout=1"})
@Import(StackContainers.class)
class PipelineTest {

  private static final Duration WAIT = Duration.ofSeconds(60);

  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired JdbcClient jdbc;
  @Autowired MeterRegistry meters;
  @Autowired KafkaListenerEndpointRegistry listeners;
  @Autowired KafkaContainer kafkaContainer;
  @Autowired PostgreSQLContainer postgres;

  private final String run = UUID.randomUUID().toString().substring(0, 8);

  @BeforeEach
  void listenerRuns() {
    MessageListenerContainer container = listeners.getListenerContainer(RecordConsumer.GROUP);
    if (!container.isRunning()) {
      container.start();
    }
  }

  @Test
  void aPoisonMessageLandsInTheDlqAndTheNextEventIsStillRecorded() {
    double before = meters.counter(PipelineConfig.DEAD_LETTERED).count();
    kafka.send(Topics.ORDERS, run + "-poison", "not an event " + run);
    UUID id = UUID.randomUUID();
    send(created(run + "-after", id));

    await(() -> reservations(id) == 1);
    assertThat(dlq()).anyMatch(value -> value.equals("not an event " + run));
    assertThat(meters.counter(PipelineConfig.DEAD_LETTERED).count()).isEqualTo(before + 1);
  }

  @Test
  void aPaidOrderPastTheSaleStockIsRejectedByTheBackstopAndGoesStraightToTheDlq() {
    double before = meters.counter(PipelineConfig.DEAD_LETTERED).count();
    jdbc.sql("UPDATE sale_settings SET value = (SELECT count(*) FROM orders) WHERE name = 'sale_stock'").update();
    UUID id = UUID.randomUUID();
    try {
      send(SaleEvent.of(run + "-over", id, Instant.now(),
          new EventPayload.OrderPaid(Hold.orderIdFor(id), "ref", Instant.now())));

      await(() -> meters.counter(PipelineConfig.DEAD_LETTERED).count() == before + 1);
      assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE reservation_id = :id").param("id", id)
          .query(Long.class).single()).isZero();
    } finally {
      jdbc.sql("UPDATE sale_settings SET value = 100 WHERE name = 'sale_stock'").update();
    }
  }

  @Test
  void aDuplicateDeliveryIsAppliedOnce() {
    SaleEvent event = created(run + "-dup", UUID.randomUUID());
    send(event);
    send(event);

    await(() -> meters.counter(EventRecorder.DUPLICATES).count() >= 1 && rowsFor(event) == 1);
    assertThat(rowsFor(event)).isEqualTo(1);
  }

  @Test
  void withPostgresDownEventsWaitInKafkaInsteadOfTheDlqAndAreRecordedWhenItIsBack() throws Exception {
    double dlqBefore = meters.counter(PipelineConfig.DEAD_LETTERED).count();
    postgres.getDockerClient().pauseContainerCmd(postgres.getContainerId()).exec();
    SaleEvent event = created(run + "-outage", UUID.randomUUID());
    try {
      send(event);
      Thread.sleep(10_000); // several failed attempts (about one a second) while Postgres can't be reached
      assertThat(meters.counter(PipelineConfig.DEAD_LETTERED).count()).isEqualTo(dlqBefore);
    } finally {
      postgres.getDockerClient().unpauseContainerCmd(postgres.getContainerId()).exec();
    }

    await(() -> rowsFor(event) == 1);
    assertThat(meters.counter(PipelineConfig.DEAD_LETTERED).count()).isEqualTo(dlqBefore);
  }

  /**
   * The crash this guards against: transactions committed, offsets not yet. The consumer is stopped mid-batch and
   * the group's offsets are reset to the start, so everything is delivered again; nothing may be lost or doubled.
   */
  @Test
  void stoppingTheConsumerMidBatchAndRedeliveringEverythingLosesAndDoublesNothing() throws Exception {
    List<SaleEvent> batch = new ArrayList<>();
    for (int i = 0; i < 500; i++) {
      batch.add(created(run + "-batch-" + i, UUID.randomUUID()));
    }
    batch.forEach(event -> kafka.send(Topics.ORDERS, event.userId(), EventCodec.encode(event)));
    kafka.flush();
    MessageListenerContainer container = listeners.getListenerContainer(RecordConsumer.GROUP);
    await(() -> batchRows() >= 50);
    container.stop();
    assertThat(batchRows()).isLessThan(500);

    try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
        kafkaContainer.getBootstrapServers()))) {
      await(() -> {
        try {
          return admin.describeConsumerGroups(List.of(RecordConsumer.GROUP)).all().get()
              .get(RecordConsumer.GROUP).members().isEmpty();
        } catch (Exception e) {
          return false;
        }
      });
      Map<TopicPartition, OffsetAndMetadata> earliest = new HashMap<>();
      admin.listConsumerGroupOffsets(RecordConsumer.GROUP).partitionsToOffsetAndMetadata().get()
          .forEach((partition, offset) -> earliest.put(partition,
              new OffsetAndMetadata(0)));
      admin.alterConsumerGroupOffsets(RecordConsumer.GROUP, earliest).all().get();
    }
    double duplicatesBefore = meters.counter(EventRecorder.DUPLICATES).count();
    container.start();

    await(() -> batchRows() == 500 && meters.counter(EventRecorder.DUPLICATES).count() >= duplicatesBefore + 50);
    assertThat(batchRows()).isEqualTo(500);
    assertThat(jdbc.sql("SELECT count(*) FROM processed_events WHERE event_id = ANY(:ids)")
        .param("ids", batch.stream().map(SaleEvent::eventId).toArray(UUID[]::new)).query(Long.class).single())
        .isEqualTo(500);
  }

  private SaleEvent created(String userId, UUID reservationId) {
    return SaleEvent.of(userId, reservationId, Instant.now(),
        new EventPayload.ReservationCreated(Instant.now().plusSeconds(600)));
  }

  private void send(SaleEvent event) {
    kafka.send(Topics.ORDERS, event.userId(), EventCodec.encode(event)).join();
  }

  private long rowsFor(SaleEvent event) {
    return reservations(event.reservationId());
  }

  private long batchRows() {
    return jdbc.sql("SELECT count(*) FROM reservation WHERE user_id LIKE :prefix").param("prefix", run + "-batch-%")
        .query(Long.class).single();
  }

  private long reservations(UUID id) {
    return jdbc.sql("SELECT count(*) FROM reservation WHERE id = :id").param("id", id).query(Long.class).single();
  }

  private List<String> dlq() {
    var config = Map.<String, Object>of(
        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaContainer.getBootstrapServers(),
        ConsumerConfig.GROUP_ID_CONFIG, "dlq-reader-" + UUID.randomUUID(),
        ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
        ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
        ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    List<String> values = new ArrayList<>();
    try (var consumer = new KafkaConsumer<String, String>(config)) {
      consumer.subscribe(List.of(Topics.ORDERS_DLQ));
      long deadline = System.nanoTime() + WAIT.toNanos();
      while (values.isEmpty() && System.nanoTime() < deadline) {
        consumer.poll(Duration.ofMillis(500)).forEach(record -> values.add(record.value()));
      }
    }
    return values;
  }

  private static void await(BooleanSupplier condition) {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("condition not met within " + WAIT);
      }
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
    }
  }
}
