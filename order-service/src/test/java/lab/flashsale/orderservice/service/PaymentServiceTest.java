package lab.flashsale.orderservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.delivery.KafkaEventSink;
import lab.flashsale.common.delivery.RedisRetryList;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.ReleaseReason;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.orderservice.adapter.MockPaymentProvider;
import lab.flashsale.orderservice.domain.ActiveHold;
import lab.flashsale.orderservice.domain.ConfirmResult;
import lab.flashsale.orderservice.domain.ExpiredHold;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.domain.PayOutcome;
import lab.flashsale.orderservice.domain.StockSnapshot;
import lab.flashsale.orderservice.domain.PaymentWebhook;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.port.HoldStore;
import lab.flashsale.orderservice.support.MutableClock;
import lab.flashsale.orderservice.support.TestKafka;
import lab.flashsale.orderservice.support.TestRedis;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;

class PaymentServiceTest {

  private static final int SALE_STOCK = 100;
  private static final Duration HOLD_TTL = Duration.ofMinutes(10);
  private static final Duration KAFKA_WAIT = Duration.ofSeconds(30);
  private static final Duration SETTLE = Duration.ofSeconds(2);

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final KafkaTemplate<String, String> kafka = TestKafka.newTemplate();
  private final MutableClock clock = new MutableClock(Instant.now());
  private final TokenSigner signer =
      new TokenSigner("test-secret-0123456789abcdef-0123".getBytes(StandardCharsets.UTF_8));
  private final WebhookSignature webhookSignature =
      new WebhookSignature("webhook-secret-0123456789abcdef-01".getBytes(StandardCharsets.UTF_8));
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final EventDelivery events =
      new EventDelivery(new KafkaEventSink(kafka), new RedisRetryList(redis), meters);
  /** Settles pending mock charges an hour later: tests deliver the webhook themselves. */
  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
  private final String run = UUID.randomUUID().toString().substring(0, 8);

  @BeforeEach
  void freshSale() {
    TestRedis.flush(redis);
    redis.opsForValue().set(RedisKeys.STOCK, Integer.toString(SALE_STOCK));
  }

  @AfterEach
  void stockInvariantHolds() {
    timer.shutdownNow();
    assertThat(TestRedis.stockPlusHoldsPlusPaid(redis)).isEqualTo(SALE_STOCK);
  }

  @Test
  void aSuccessfulPaymentSellsTheUnitAndPublishesOrderPaid() {
    Hold hold = reserve(user(1));

    PayOutcome outcome = payments(0, 0).pay(accessToken(user(1)));

    assertThat(outcome).isEqualTo(new PayOutcome.Paid(hold.orderId()));
    assertThat(redis.opsForValue().get(RedisKeys.paid(user(1)))).isEqualTo(hold.reservationId().toString());
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("99");
    assertThat(redis.opsForZSet().size(RedisKeys.HOLDS)).isZero();
    assertThat(events(user(1), 1)).singleElement().satisfies(e ->
        assertThat(e.payload()).isInstanceOfSatisfying(EventPayload.OrderPaid.class,
            paid -> assertThat(paid.orderId()).isEqualTo(hold.orderId())));
  }

  @Test
  void aRetriedPayAfterSuccessReturnsTheSameOrderAndPublishesNothingNew() {
    Hold hold = reserve(user(1));
    PaymentService payments = payments(0, 0);
    payments.pay(accessToken(user(1)));

    assertThat(payments.pay(accessToken(user(1)))).isEqualTo(new PayOutcome.Paid(hold.orderId()));
    assertThat(events(user(1), 1)).hasSize(1);
  }

  @Test
  void aFailedPaymentReturnsTheUnitAndPublishesReleased() {
    reserve(user(1));

    assertThatThrownBy(() -> payments(1, 0).pay(accessToken(user(1)))).isInstanceOf(PaymentFailedException.class);

    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("100");
    assertThat(redis.hasKey(RedisKeys.hold(user(1)))).isFalse();
    assertThat(events(user(1), 1)).singleElement().extracting(SaleEvent::payload)
        .isEqualTo(new EventPayload.ReservationReleased(ReleaseReason.PAYMENT_FAILED));
  }

  @Test
  void payingWithoutAnActiveHoldIsExpiredAndChargesNothing() {
    Hold hold = reserve(user(1));
    clock.advance(HOLD_TTL); // past the expiry the sweeper goes by

    assertThatThrownBy(() -> payments(0, 0).pay(accessToken(user(1)))).isInstanceOf(HoldExpiredException.class);
    assertThatThrownBy(() -> payments(0, 0).pay(accessToken(user(2)))).isInstanceOf(HoldExpiredException.class);
    assertThat(redis.hasKey(RedisKeys.mockCharge(hold.reservationId().toString()))).isFalse();
  }

  @Test
  void aPendingPaymentKeepsTheHoldUntilTheWebhookSettlesIt() {
    Hold hold = reserve(user(1));
    PaymentService payments = payments(0, 1);

    assertThat(payments.pay(accessToken(user(1)))).isEqualTo(new PayOutcome.Pending());
    assertThat(payments.pay(accessToken(user(1)))).isEqualTo(new PayOutcome.Pending()); // one charge, still pending
    assertThat(redis.hasKey(RedisKeys.hold(user(1)))).isTrue();

    deliver(payments, new PaymentWebhook(user(1), hold.reservationId(), true, "mock-ref"));

    assertThat(payments.pay(accessToken(user(1)))).isEqualTo(new PayOutcome.Paid(hold.orderId()));
    assertThat(events(user(1), 1)).hasSize(1);
  }

  /** A retry of a pending pay races the webhook: the webhook's confirm lands between the retry's reads. */
  @Test
  void aRetryRacingTheWebhookThatPaidItGetsTheOrderNotExpired() {
    Hold hold = reserve(user(1));
    var real = TestRedis.holdStore(redis);
    HoldStore webhookLandsMidRead = new HoldStore() {
      @Override public Optional<UUID> paidReservation(String userId) {
        return real.paidReservation(userId);
      }
      @Override public Optional<Hold> hold(String userId) {
        real.confirmPaid(userId, hold.reservationId()); // the webhook pays the hold right now
        return real.hold(userId);
      }
      @Override public ConfirmResult confirmPaid(String userId, UUID reservationId) {
        return real.confirmPaid(userId, reservationId);
      }
      @Override public void recordFailure(String userId, UUID reservationId, Duration ttl) {
        real.recordFailure(userId, reservationId, ttl);
      }
      @Override public boolean paymentFailed(String userId) {
        return real.paymentFailed(userId);
      }
      @Override public boolean release(String userId, UUID reservationId) {
        return real.release(userId, reservationId);
      }
      @Override public List<ExpiredHold> expired(Instant now, int limit) {
        return real.expired(now, limit);
      }
      @Override public List<ActiveHold> activeHolds() {
        return real.activeHolds();
      }
      @Override public Map<String, UUID> paidReservations() {
        return real.paidReservations();
      }
      @Override public StockSnapshot snapshot() {
        return real.snapshot();
      }
    };

    assertThat(payments(webhookLandsMidRead, 0, 1).pay(accessToken(user(1))))
        .isEqualTo(new PayOutcome.Paid(hold.orderId()));
  }

  @Test
  void aSecondDeliveryOfTheSameWebhookChangesNothing() {
    Hold hold = reserve(user(1));
    PaymentService payments = payments(0, 1);
    payments.pay(accessToken(user(1)));
    var webhook = new PaymentWebhook(user(1), hold.reservationId(), true, "mock-ref");

    deliver(payments, webhook);
    deliver(payments, webhook);

    assertThat(redis.hasKey(RedisKeys.mockRefund(hold.reservationId().toString()))).isFalse();
    assertThat(events(user(1), 1)).hasSize(1);
  }

  @Test
  void aFailedWebhookReturnsTheUnit() {
    Hold hold = reserve(user(1));
    PaymentService payments = payments(0, 1);
    payments.pay(accessToken(user(1)));

    deliver(payments, new PaymentWebhook(user(1), hold.reservationId(), false, "mock-ref"));

    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("100");
    assertThatThrownBy(() -> payments.pay(accessToken(user(1)))).isInstanceOf(PaymentFailedException.class);
  }

  @Test
  void aDeclinedWebhookDeliveredTwiceReleasesOnceAndCountsTheRepeatAsStale() {
    Hold hold = reserve(user(1));
    PaymentService payments = payments(0, 1);
    payments.pay(accessToken(user(1)));
    var declined = new PaymentWebhook(user(1), hold.reservationId(), false, "mock-ref");

    deliver(payments, declined);
    deliver(payments, declined);

    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("100");
    assertThat(meters.counter(PaymentService.STALE).count()).isEqualTo(1);
    assertThat(events(user(1), 1)).hasSize(1);
  }

  /** A late decline for a hold that already ended must not mark the user's later, newer hold as declined. */
  @Test
  void aLateDeclineForAnEndedHoldIsNotRememberedAsTheUsersDecline() {
    Hold old = reserve(user(1));
    PaymentService payments = payments(0, 1);
    payments.pay(accessToken(user(1)));
    clock.advance(HOLD_TTL);
    new Sweeper(TestRedis.holdStore(redis), events, clock).sweep();
    reserve(user(1)); // the user holds a newer unit now

    deliver(payments, new PaymentWebhook(user(1), old.reservationId(), false, "mock-ref"));

    assertThat(redis.hasKey(RedisKeys.paymentFailed(user(1)))).isFalse();
    assertThat(meters.counter(PaymentService.STALE).count()).isEqualTo(1);
  }

  @Test
  void aRepeatPayAfterADeclinedPaymentLearnsItFailed() {
    reserve(user(1));
    PaymentService payments = payments(1, 0);
    assertThatThrownBy(() -> payments.pay(accessToken(user(1)))).isInstanceOf(PaymentFailedException.class);

    assertThatThrownBy(() -> payments.pay(accessToken(user(1)))).isInstanceOf(PaymentFailedException.class);
    assertThat(redis.getExpire(RedisKeys.paymentFailed(user(1)))).isBetween(590L, 600L);
  }

  @Test
  void onceTheDeclineIsForgottenARepeatPayIsExpired() throws Exception {
    reserve(user(1));
    PaymentService payments = payments(TestRedis.holdStore(redis), 1, 0, Duration.ofSeconds(1));
    assertThatThrownBy(() -> payments.pay(accessToken(user(1)))).isInstanceOf(PaymentFailedException.class);

    Thread.sleep(1_200); // the marker's real Redis TTL

    assertThatThrownBy(() -> payments.pay(accessToken(user(1)))).isInstanceOf(HoldExpiredException.class);
  }

  @Test
  void aLatePaymentOnAnExpiredHoldIsRefundedAndGivesNoUnit() {
    Hold hold = reserve(user(1));
    PaymentService payments = payments(0, 1);
    payments.pay(accessToken(user(1)));
    clock.advance(HOLD_TTL);
    assertThat(new Sweeper(TestRedis.holdStore(redis), events, clock).sweep()).isEqualTo(1);

    deliver(payments, new PaymentWebhook(user(1), hold.reservationId(), true, "mock-ref"));

    assertThat(redis.hasKey(RedisKeys.mockRefund(hold.reservationId().toString()))).isTrue();
    assertThat(redis.hasKey(RedisKeys.paid(user(1)))).isFalse();
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("100");
    assertThat(meters.counter(Refunds.REFUNDED).count()).isEqualTo(1);
    assertThat(events(user(1), 2)).extracting(SaleEvent::payload).containsExactly(
        new EventPayload.ReservationReleased(ReleaseReason.EXPIRED),
        new EventPayload.ReservationReleased(ReleaseReason.REFUNDED));
  }

  @Test
  void aWebhookWithABadSignatureIsRejectedAndChangesNothing() {
    Hold hold = reserve(user(1));
    PaymentService payments = payments(0, 1);
    payments.pay(accessToken(user(1)));
    String body = new PaymentWebhook(user(1), hold.reservationId(), true, "mock-ref").toJson();
    var attacker = new WebhookSignature("attacker-secret-0123456789abcdef-0".getBytes(StandardCharsets.UTF_8));

    for (String signature : new String[] {null, "", "zz", attacker.sign(body)}) {
      assertThatThrownBy(() -> payments.applyWebhook(body, signature)).isInstanceOf(InvalidWebhookException.class);
    }
    assertThatThrownBy(() -> payments.applyWebhook("{}", webhookSignature.sign("{}")))
        .isInstanceOf(InvalidWebhookException.class);
    assertThat(redis.hasKey(RedisKeys.paid(user(1)))).isFalse();
    assertThat(redis.hasKey(RedisKeys.hold(user(1)))).isTrue();
  }

  @Test
  void aRequestWithoutAValidAccessTokenChargesNothing() {
    Hold hold = reserve(user(1));
    String queueToken = signer.sign(new Token(TokenType.QUEUE, user(1), clock.instant().plusSeconds(60)));

    for (String token : new String[] {"", "garbage", queueToken}) {
      assertThatThrownBy(() -> payments(0, 0).pay(token)).isInstanceOf(InvalidTokenException.class);
    }
    assertThat(redis.hasKey(RedisKeys.mockCharge(hold.reservationId().toString()))).isFalse();
  }

  /** 20 rounds of 50 expired holds, each round swept by two sweepers at once. */
  @Test
  void expiredHoldsReturnTheirUnitsExactlyOnceWhileTwoSweepersRace() throws Exception {
    List<Sweeper> sweepers = List.of(new Sweeper(TestRedis.holdStore(TestRedis.newTemplate()), events, clock),
        new Sweeper(TestRedis.holdStore(TestRedis.newTemplate()), events, clock));
    for (int round = 0; round < 20; round++) {
      for (int i = 0; i < 50; i++) {
        reserve(user(round * 50 + i));
      }
      clock.advance(HOLD_TTL);
      List<Callable<Integer>> race = new ArrayList<>();
      sweepers.forEach(sweeper -> race.add(sweeper::sweep));

      int released = 0;
      try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
        for (var future : pool.invokeAll(race)) {
          released += future.get();
        }
      }

      assertThat(released).as("round %d", round).isEqualTo(50);
      assertThat(redis.opsForValue().get(RedisKeys.STOCK)).as("round %d", round).isEqualTo("100");
      assertThat(TestRedis.stockPlusHoldsPlusPaid(redis)).isEqualTo(SALE_STOCK);
    }
    assertThat(TestKafka.events(id -> id.startsWith(run), 1_000, KAFKA_WAIT, SETTLE)).hasSize(1_000)
        .allMatch(e -> e.payload().equals(new EventPayload.ReservationReleased(ReleaseReason.EXPIRED)));
  }

  private PaymentService payments(double failureRate, double pendingRate) {
    return payments(TestRedis.holdStore(redis), failureRate, pendingRate);
  }

  private PaymentService payments(HoldStore holds, double failureRate, double pendingRate) {
    return payments(holds, failureRate, pendingRate, HOLD_TTL);
  }

  private PaymentService payments(HoldStore holds, double failureRate, double pendingRate, Duration declineMemory) {
    var provider = new MockPaymentProvider(redis,
        new MockPaymentProvider.Behaviour(Duration.ZERO, failureRate, pendingRate, Duration.ofHours(1)),
        () -> 0.5, webhookSignature, () -> URI.create("http://localhost:1/webhooks/payment"),
        HttpClient.newHttpClient(), timer);
    return new PaymentService(holds, provider, new Refunds(provider, events, clock, meters), events, signer,
        webhookSignature, clock,
        new BigDecimal("99.00"), declineMemory, meters);
  }

  /** What the provider's webhook would post, signed with the shared secret. */
  private void deliver(PaymentService payments, PaymentWebhook webhook) {
    String body = webhook.toJson();
    payments.applyWebhook(body, webhookSignature.sign(body));
  }

  private Hold reserve(String userId) {
    UUID id = UUID.randomUUID();
    Instant expiresAt = clock.instant().plus(HOLD_TTL);
    TestRedis.reserve(redis, userId, id, clock.instant(), expiresAt);
    return new Hold(id, Instant.ofEpochMilli(expiresAt.toEpochMilli()));
  }

  private List<SaleEvent> events(String userId, int expected) {
    return TestKafka.events(userId::equals, expected, KAFKA_WAIT, SETTLE);
  }

  private String user(int i) {
    return run + "-user-" + i;
  }

  private String accessToken(String userId) {
    return signer.sign(new Token(TokenType.ACCESS, userId, clock.instant().plus(Duration.ofMinutes(5))));
  }
}
