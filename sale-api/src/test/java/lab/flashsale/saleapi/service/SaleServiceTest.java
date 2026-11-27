package lab.flashsale.saleapi.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.delivery.KafkaEventSink;
import lab.flashsale.common.delivery.RedisRetryList;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.EventType;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.saleapi.domain.Hold;
import lab.flashsale.saleapi.support.MutableClock;
import lab.flashsale.saleapi.support.TestKafka;
import lab.flashsale.saleapi.support.TestRedis;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.GenericContainer;

class SaleServiceTest {

  private static final int SALE_STOCK = 100;
  private static final Duration HOLD_TTL = Duration.ofMinutes(10);
  private static final Instant START = Instant.parse("2026-11-26T10:00:00Z");
  private static final Duration KAFKA_WAIT = Duration.ofSeconds(30);
  private static final Duration SETTLE = Duration.ofSeconds(2);

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final KafkaTemplate<String, String> kafka = TestKafka.newTemplate();
  private final MutableClock clock = new MutableClock(START);
  private final TokenSigner signer =
      new TokenSigner("test-secret-0123456789abcdef-0123".getBytes(StandardCharsets.UTF_8));
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final SaleService sale = new SaleService(TestRedis.stockGate(redis),
      new EventDelivery(new KafkaEventSink(kafka), new RedisRetryList(redis), new SimpleMeterRegistry()), signer,
      clock, new SaleTerms("Lab Edition Sneaker", new BigDecimal("99.00"), SALE_STOCK, HOLD_TTL, START), meters);
  /** Each test's users are unique across the shared Kafka topic. */
  private final String run = UUID.randomUUID().toString().substring(0, 8);

  @BeforeEach
  void freshSale() {
    TestRedis.flush(redis);
    sale.preloadStock();
  }

  @Test
  void fiveThousandConcurrentReservesAtOneHundredUnitsSellExactlyOneHundred() throws Exception {
    List<Callable<Boolean>> calls = new ArrayList<>();
    for (int i = 0; i < 5_000; i++) {
      String token = accessToken(user(i));
      calls.add(() -> {
        try {
          sale.reserve(token, "key");
          return true;
        } catch (SoldOutException e) {
          return false;
        }
      });
    }

    long successes;
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      successes = pool.invokeAll(calls).stream().filter(SaleServiceTest::get).count();
    }

    assertThat(successes).isEqualTo(SALE_STOCK);
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("0");
    assertThat(redis.opsForZSet().size(RedisKeys.HOLDS)).isEqualTo(SALE_STOCK);
    assertStockInvariant();
    List<SaleEvent> events = TestKafka.events(id -> id.startsWith(run), SALE_STOCK, KAFKA_WAIT, SETTLE);
    assertThat(events).hasSize(SALE_STOCK).allMatch(e -> e.type() == EventType.RESERVATION_CREATED);
  }

  @Test
  void aReservePublishesReservationCreatedForTheHold() {
    Hold hold = sale.reserve(accessToken(user(1)), "key-1");

    List<SaleEvent> events = TestKafka.events(user(1)::equals, 1, KAFKA_WAIT, Duration.ZERO);
    assertThat(events).singleElement().satisfies(event -> {
      assertThat(event.reservationId()).isEqualTo(hold.reservationId());
      assertThat(event.occurredAt()).isEqualTo(START);
      assertThat(event.payload()).isEqualTo(new EventPayload.ReservationCreated(START.plus(HOLD_TTL)));
    });
  }

  @Test
  void aRetryWithTheSameIdempotencyKeyGetsTheOriginalHoldAndPublishesNothingNew() {
    String token = accessToken(user(1));
    Hold first = sale.reserve(token, "key-1");
    clock.advance(Duration.ofSeconds(2));

    Hold retry = sale.reserve(token, "key-1");

    assertThat(retry).isEqualTo(first);
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo(Integer.toString(SALE_STOCK - 1));
    assertThat(TestKafka.events(user(1)::equals, 1, KAFKA_WAIT, SETTLE)).hasSize(1);
  }

  @Test
  void aSecondReserveWithAnotherKeyIsRefusedWithTheExistingHold() {
    String token = accessToken(user(1));
    Hold first = sale.reserve(token, "key-1");

    assertThatThrownBy(() -> sale.reserve(token, "key-2")).isInstanceOfSatisfying(AlreadyReservedException.class,
        e -> assertThat(e.hold()).contains(first));
  }

  @Test
  void aUserWhoPaidIsRefusedAsAlreadyReserved() {
    redis.opsForValue().set(RedisKeys.paid(user(1)), "1");

    assertThatThrownBy(() -> sale.reserve(accessToken(user(1)), "key-1"))
        .isInstanceOfSatisfying(AlreadyReservedException.class, e -> assertThat(e.hold()).isEmpty());
  }

  @Test
  void aRequestWithoutAValidAccessTokenNeverReachesRedis() {
    TestRedis.flush(redis); // no stock key either: any Redis write would show
    TokenSigner attacker = new TokenSigner("another-secret-0123456789abcdef-01".getBytes(StandardCharsets.UTF_8));
    List<String> invalid = List.of("", "garbage",
        attacker.sign(new Token(TokenType.ACCESS, user(1), START.plus(HOLD_TTL))),
        signer.sign(new Token(TokenType.QUEUE, user(1), START.plus(HOLD_TTL))),
        signer.sign(new Token(TokenType.ACCESS, user(1), START)));

    for (String token : invalid) {
      assertThatThrownBy(() -> sale.reserve(token, "key-1")).isInstanceOf(InvalidTokenException.class);
      assertThatThrownBy(() -> sale.reserve(token, null)).isInstanceOf(InvalidTokenException.class);
    }
    assertThat(redis.keys("*")).isEmpty();
  }

  @Test
  void aMissingOrMalformedIdempotencyKeyIsRefusedBeforeTheStockGate() {
    for (String key : new String[] {null, "", "has space", "x".repeat(65)}) {
      assertThatThrownBy(() -> sale.reserve(accessToken(user(1)), key))
          .isInstanceOf(InvalidIdempotencyKeyException.class);
    }
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo(Integer.toString(SALE_STOCK));
  }

  @Test
  void beforeTheSaleStartsAReserveIsRefused() {
    clock.advance(Duration.ofSeconds(-1));

    assertThatThrownBy(() -> sale.reserve(accessToken(user(1)), "key-1")).isInstanceOf(NotStartedException.class);
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo(Integer.toString(SALE_STOCK));
  }

  @Test
  void afterSoldOutThisInstanceAnswersLocallyForOneSecondThenAsksRedisAgain() {
    redis.opsForValue().set(RedisKeys.STOCK, "0");
    assertThatThrownBy(() -> sale.reserve(accessToken(user(1)), "k")).isInstanceOf(SoldOutException.class);
    redis.opsForValue().set(RedisKeys.STOCK, "1"); // a unit came back; the flag hides it for now

    clock.advance(Duration.ofMillis(999));
    assertThatThrownBy(() -> sale.reserve(accessToken(user(2)), "k")).isInstanceOf(SoldOutException.class);
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("1");

    clock.advance(Duration.ofMillis(1));
    assertThat(sale.reserve(accessToken(user(2)), "k").reservationId()).isNotNull();
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("0");
  }

  @Test
  void aRetryOfAWinningReserveWhileTheSoldOutFlagIsOnGetsTheOriginalHold() {
    redis.opsForValue().set(RedisKeys.STOCK, "1");
    String winner = accessToken(user(1));
    Hold won = sale.reserve(winner, "key-1");
    assertThatThrownBy(() -> sale.reserve(accessToken(user(2)), "k")).isInstanceOf(SoldOutException.class);

    clock.advance(Duration.ofMillis(500)); // the flag is on

    assertThat(sale.reserve(winner, "key-1")).isEqualTo(won);
    assertThatThrownBy(() -> sale.reserve(winner, "key-2")).isInstanceOfSatisfying(AlreadyReservedException.class,
        e -> assertThat(e.hold()).contains(won));
    assertThatThrownBy(() -> sale.reserve(accessToken(user(3)), "k")).isInstanceOf(SoldOutException.class);
    assertThat(TestKafka.events(user(1)::equals, 1, KAFKA_WAIT, SETTLE)).hasSize(1);
  }

  @Test
  void theViewShowsUpcomingThenLiveThenSoldOut() {
    clock.advance(Duration.ofSeconds(-1));
    assertThat(sale.view()).isEqualTo(
        new SaleView("Lab Edition Sneaker", new BigDecimal("99.00"), "EUR", SaleStatus.UPCOMING, SALE_STOCK));

    clock.advance(Duration.ofSeconds(1));
    assertThat(sale.view().status()).isEqualTo(SaleStatus.LIVE);

    redis.opsForValue().set(RedisKeys.STOCK, "0");
    assertThat(sale.view().status()).isEqualTo(SaleStatus.SOLD_OUT);
    assertThat(sale.view().stock()).isZero();
  }

  @Test
  void withRedisDownTheViewShowsTheLastKnownStockAndAReserveFailsClosedBothCounted() {
    try (var own = new GenericContainer<>("redis:7.4.12").withExposedPorts(6379).withStartupAttempts(3)) {
      own.start();
      var client = LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(500)).build();
      var factory = new LettuceConnectionFactory(
          new RedisStandaloneConfiguration(own.getHost(), own.getMappedPort(6379)), client);
      factory.afterPropertiesSet();
      factory.start();
      var ownRedis = new StringRedisTemplate(factory);
      var meters = new SimpleMeterRegistry();
      var ownSale = new SaleService(TestRedis.stockGate(ownRedis),
          new EventDelivery(new KafkaEventSink(kafka), new RedisRetryList(ownRedis), meters), signer, clock,
          new SaleTerms("Lab Edition Sneaker", new BigDecimal("99.00"), SALE_STOCK, HOLD_TTL, START), meters);
      ownSale.preloadStock();
      ownRedis.opsForValue().set(RedisKeys.STOCK, "42");
      assertThat(ownSale.view().stock()).isEqualTo(42);

      own.getDockerClient().pauseContainerCmd(own.getContainerId()).exec();
      try {
        assertThat(ownSale.view()).isEqualTo(new SaleView("Lab Edition Sneaker", new BigDecimal("99.00"), "EUR",
            SaleStatus.LIVE, 42));
        assertThat(meters.counter(SaleService.STALE_VIEWS).count()).isEqualTo(1);
        assertThatThrownBy(() -> ownSale.reserve(accessToken(user(1)), "k")).isInstanceOf(DataAccessException.class);
        assertThat(meters.counter(SaleService.RESERVES, "outcome", "error").count()).isEqualTo(1);
      } finally {
        own.getDockerClient().unpauseContainerCmd(own.getContainerId()).exec();
      }
      assertThat(ownRedis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("42"); // failed closed: no unit taken
    }
  }

  @Test
  void preloadingKeepsTheStockOfASaleAlreadyRunning() {
    sale.reserve(accessToken(user(1)), "key-1");

    assertThat(sale.preloadStock()).isFalse();
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo(Integer.toString(SALE_STOCK - 1));
  }

  @Test
  void everyReserveIsCountedByItsOutcomeAndTheStockIsAGauge() {
    String first = accessToken(user(0));
    sale.reserve(first, "key-1");
    sale.reserve(first, "key-1");
    assertThatThrownBy(() -> sale.reserve(first, "key-2")).isInstanceOf(AlreadyReservedException.class);
    for (int i = 1; i < SALE_STOCK; i++) {
      sale.reserve(accessToken(user(i)), "k");
    }
    assertThatThrownBy(() -> sale.reserve(accessToken(user(SALE_STOCK)), "k")).isInstanceOf(SoldOutException.class);
    assertThatThrownBy(() -> sale.reserve(accessToken(user(SALE_STOCK + 1)), "k"))
        .isInstanceOf(SoldOutException.class);
    assertThatThrownBy(() -> sale.reserve("forged", "k")).isInstanceOf(InvalidTokenException.class);
    assertThatThrownBy(() -> sale.reserve(first, "not a key")).isInstanceOf(InvalidIdempotencyKeyException.class);
    clock.advance(Duration.ofSeconds(-1)); // before the sale starts
    assertThatThrownBy(() -> sale.reserve(first, "k")).isInstanceOf(NotStartedException.class);

    assertThat(reserves("reserved")).isEqualTo(SALE_STOCK);
    assertThat(reserves("replayed")).isEqualTo(1);
    assertThat(reserves("already_reserved")).isEqualTo(1);
    assertThat(reserves("sold_out")).isEqualTo(1);
    assertThat(reserves("sold_out_local")).isEqualTo(1);
    assertThat(reserves("invalid_token")).isEqualTo(1);
    assertThat(reserves("invalid_key")).isEqualTo(1);
    assertThat(reserves("not_started")).isEqualTo(1);
    assertThat(meters.get(SaleService.STOCK).gauge().value()).isZero();
    assertStockInvariant();
  }

  private double reserves(String outcome) {
    return meters.counter(SaleService.RESERVES, "outcome", outcome).count();
  }

  /** CLAUDE.md, Invariant 1, before payment exists (M4): stock + active holds = SALE_STOCK. */
  private void assertStockInvariant() {
    long stock = Long.parseLong(redis.opsForValue().get(RedisKeys.STOCK));
    assertThat(stock + redis.opsForZSet().size(RedisKeys.HOLDS)).isEqualTo(SALE_STOCK);
  }

  private String user(int i) {
    return run + "-user-" + i;
  }

  private String accessToken(String userId) {
    return signer.sign(new Token(TokenType.ACCESS, userId, clock.instant().plus(Duration.ofMinutes(5))));
  }

  private static boolean get(Future<Boolean> future) {
    try {
      return future.get();
    } catch (InterruptedException | ExecutionException e) {
      throw new IllegalStateException(e);
    }
  }

}
