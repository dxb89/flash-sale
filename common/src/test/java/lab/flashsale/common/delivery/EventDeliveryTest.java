package lab.flashsale.common.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.common.support.TestKafka;
import lab.flashsale.common.support.TestRedis;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.testcontainers.kafka.KafkaContainer;

class EventDeliveryTest {

  /** Nothing listens here: every send fails once max.block.ms passes. */
  private static final String NO_BROKER = "localhost:1";

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final RedisRetryList retryList = new RedisRetryList(redis);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final String userId = "retry-" + UUID.randomUUID();
  private final SaleEvent event = SaleEvent.of(userId, UUID.randomUUID(), Instant.parse("2026-11-26T10:00:00Z"),
      new EventPayload.ReservationCreated(Instant.parse("2026-11-26T10:10:00Z")));

  @BeforeEach
  void cleanRedis() {
    TestRedis.flush(redis);
  }

  @Test
  void aPublishThatFailsGoesToTheRetryListAndIsCounted() {
    var kafkaDown = new EventDelivery(new KafkaEventSink(TestKafka.newTemplate(NO_BROKER, 300)), retryList, meters);

    kafkaDown.publish(event);

    assertThat(retryList.pop()).contains(event);
    assertThat(meters.counter(EventDelivery.RETRIED).count()).isEqualTo(1);
  }

  /**
   * A reserve waits at most PUBLISH_WAIT for the broker's ack; an event still unconfirmed by then is in sale:retry
   * before publish returns, so an instance that dies right after loses nothing.
   */
  @Test
  void anUnconfirmedPublishIsInTheRetryListBeforePublishReturns() throws Exception {
    try (var kafka = new KafkaContainer("apache/kafka:3.9.2").withStartupAttempts(3)) {
      kafka.start();
      var delivery = new EventDelivery(new KafkaEventSink(TestKafka.newTemplate(kafka.getBootstrapServers(), 1000)),
          retryList, meters);
      delivery.publish(SaleEvent.of(userId, UUID.randomUUID(), event.occurredAt(), event.payload())); // metadata
      assertThat(redis.opsForList().size(RedisKeys.RETRY)).isZero();
      kafka.getDockerClient().pauseContainerCmd(kafka.getContainerId()).exec();
      try {
        long start = System.nanoTime();
        delivery.publish(event);
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(retryList.pop()).contains(event);
        assertThat(took).isLessThan(Duration.ofSeconds(1));
        assertThat(meters.counter(EventDelivery.RETRIED).count()).isEqualTo(1);
      } finally {
        kafka.getDockerClient().unpauseContainerCmd(kafka.getContainerId()).exec();
      }
    }
  }

  @Test
  void aRepublishSendsWaitingEventsOldestFirstAndEmptiesTheList() {
    SaleEvent second = SaleEvent.of(userId, UUID.randomUUID(), event.occurredAt().plusSeconds(1), event.payload());
    retryList.push(event);
    retryList.push(second);
    var delivery = new EventDelivery(new KafkaEventSink(TestKafka.newTemplate()), retryList, meters);

    assertThat(delivery.republishPending(10)).isEqualTo(2);

    assertThat(redis.opsForList().size(RedisKeys.RETRY)).isZero();
    assertThat(TestKafka.events(userId::equals, 2, Duration.ofSeconds(30), Duration.ZERO))
        .containsExactly(event, second);
  }

  @Test
  void aRepublishThatFailsPutsTheEventBackAndStops() {
    retryList.push(event);
    var kafkaDown = new EventDelivery(new KafkaEventSink(TestKafka.newTemplate(NO_BROKER, 300)), retryList, meters);

    assertThat(kafkaDown.republishPending(10)).isZero();

    assertThat(retryList.pop()).contains(event);
    assertThat(meters.counter(EventDelivery.RETRIED).count()).isEqualTo(1);
  }

  @Test
  void anUndecodableEntryIsDroppedAndTheRestStillGoOut() {
    redis.opsForList().leftPush(RedisKeys.RETRY, "not an event");
    retryList.push(event);
    var delivery = new EventDelivery(new KafkaEventSink(TestKafka.newTemplate()), retryList, meters);

    assertThat(delivery.republishPending(10)).isEqualTo(1);
    assertThat(redis.opsForList().size(RedisKeys.RETRY)).isZero();
    assertThat(meters.counter(EventDelivery.DROPPED).count()).isEqualTo(1);
  }

  @Test
  void aFailedWarmUpIsCountedAndDoesNotStopStartup() {
    var kafkaDown = new EventDelivery(new KafkaEventSink(TestKafka.newTemplate(NO_BROKER, 300)), retryList, meters);

    kafkaDown.warmUp();

    assertThat(meters.counter(EventDelivery.WARMUP_FAILED).count()).isEqualTo(1);
  }

  /** Traced sends: the warm-up fetches the cluster id the template tags spans with, before any send waits on it. */
  @Test
  void theWarmUpFetchesTheClusterIdForTracedSends() {
    var template = TestKafka.newTemplate();
    var fetches = new AtomicInteger();
    template.setKafkaAdmin(new KafkaAdmin(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
        TestKafka.CONTAINER.getBootstrapServers())) {
      @Override
      public String clusterId() {
        fetches.incrementAndGet();
        return super.clusterId();
      }
    });

    new EventDelivery(new KafkaEventSink(template), retryList, meters).warmUp();

    assertThat(fetches).hasValue(1);
    assertThat(meters.counter(EventDelivery.WARMUP_FAILED).count()).isZero();
  }

  @Test
  void aClusterIdThatCannotBeFetchedCountsAsAFailedWarmUp() {
    var template = TestKafka.newTemplate();
    var unreachable = new KafkaAdmin(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, NO_BROKER));
    unreachable.setOperationTimeout(1);
    template.setKafkaAdmin(unreachable);

    new EventDelivery(new KafkaEventSink(template), retryList, meters).warmUp();

    assertThat(meters.counter(EventDelivery.WARMUP_FAILED).count()).isEqualTo(1);
  }

  @Test
  void anEventIsCountedAsLostWhenKafkaAndTheRetryListAreBothDown() {
    var bothDown = new EventDelivery(new KafkaEventSink(TestKafka.newTemplate(NO_BROKER, 300)),
        new RedisRetryList(TestRedis.unreachableTemplate()), meters);

    bothDown.publish(event);

    assertThat(meters.counter(EventDelivery.LOST).count()).isEqualTo(1);
  }
}
