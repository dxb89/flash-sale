package lab.flashsale.orderservice.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.delivery.KafkaEventSink;
import lab.flashsale.common.delivery.RedisRetryList;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.ReleaseReason;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.orderservice.adapter.MockPaymentProvider;
import lab.flashsale.orderservice.adapter.RedisHoldStore;
import lab.flashsale.orderservice.domain.Charge;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.domain.PaymentResult;
import lab.flashsale.orderservice.domain.SucceededCharge;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.port.PaymentProvider;
import lab.flashsale.orderservice.port.RecordStore;
import lab.flashsale.orderservice.support.MutableClock;
import lab.flashsale.orderservice.support.TestKafka;
import lab.flashsale.orderservice.support.TestPostgres;
import lab.flashsale.orderservice.support.TestRedis;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Each test sets up the Redis state that lost events leave behind, then checks one reconciler pass repairs it. */
class ReconcilerTest {

  private static final int SALE_STOCK = 100;
  private static final Duration HOLD_TTL = Duration.ofMinutes(10);

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final JdbcClient jdbc = TestPostgres.jdbc();
  private final MutableClock clock = new MutableClock(Instant.now());
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final RedisHoldStore holds = TestRedis.holdStore(redis);
  private final EventRecorder recorder = new EventRecorder(TestPostgres.recordStore(clock), meters);
  private final EventDelivery events =
      new EventDelivery(new KafkaEventSink(TestKafka.newTemplate()), new RedisRetryList(redis), meters);
  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
  private final MockPaymentProvider provider = new MockPaymentProvider(redis,
      new MockPaymentProvider.Behaviour(Duration.ZERO, 0, 0, Duration.ofHours(1)), () -> 0.5,
      new WebhookSignature("webhook-secret-0123456789abcdef-01".getBytes(StandardCharsets.UTF_8)),
      () -> URI.create("http://localhost:1"), HttpClient.newHttpClient(), timer);
  private final Refunds refunds = new Refunds(provider, events, clock, meters);
  private final Reconciler reconciler = new Reconciler(holds, TestPostgres.recordStore(clock), recorder,
      new Sweeper(holds, events, clock), provider, refunds, clock, SALE_STOCK, meters);
  private final String run = UUID.randomUUID().toString().substring(0, 8);

  @BeforeEach
  void freshSale() {
    TestRedis.flush(redis);
    redis.opsForValue().set(RedisKeys.STOCK, Integer.toString(SALE_STOCK));
    TestPostgres.reset(SALE_STOCK);
  }

  @AfterEach
  void stockInvariantHolds() {
    timer.shutdownNow();
    assertThat(TestRedis.stockPlusHoldsPlusPaid(redis)).isEqualTo(SALE_STOCK);
  }

  @Test
  void aHoldWhoseCreatedEventWasLostIsRecorded() {
    UUID id = reserve(user(1));

    assertThat(reconciler.reconcile().repaired()).isZero(); // seen once: maybe still in flight
    Reconciler.Report report = reconciler.reconcile();

    assertThat(report.repaired()).isEqualTo(1);
    assertThat(status(id)).isEqualTo("reserved");
    assertThat(reconciler.reconcile().repaired()).isZero(); // nothing left to do
  }

  @Test
  void aPaymentWhosePaidEventWasLostIsRecordedWithTheProvidersReference() {
    UUID id = reserve(user(1));
    provider.charge(new Charge(user(1), id, BigDecimal.ONE)); // succeeds
    holds.confirmPaid(user(1), id);

    reconciler.reconcile();
    reconciler.reconcile();

    assertThat(status(id)).isEqualTo("paid");
    assertThat(jdbc.sql("SELECT payment_ref FROM orders WHERE id = :id").param("id", Hold.orderIdFor(id))
        .query(String.class).single()).startsWith("mock-");
    assertThat(reconciler.reconcile().recordDrift()).isZero();
  }

  @Test
  void aReservedRowWhoseHoldEndedWithoutAnEventIsReleased() {
    UUID id = reserve(user(1));
    recorder.record(SaleEvent.of(user(1), id, clock.instant(),
        new EventPayload.ReservationCreated(clock.instant().plus(HOLD_TTL))));
    holds.release(user(1), id); // the released event was lost

    reconciler.reconcile();
    reconciler.reconcile();

    assertThat(status(id)).isEqualTo("released");
  }

  @Test
  void aSucceededChargeWithNoOrderAndNoHoldIsRefunded() {
    UUID id = reserve(user(1));
    provider.charge(new Charge(user(1), id, BigDecimal.ONE)); // succeeds, but every webhook attempt failed
    holds.release(user(1), id);                               // and the hold expired

    Reconciler.Report report = reconciler.reconcile();

    assertThat(report.refunded()).isEqualTo(1);
    assertThat(redis.hasKey(RedisKeys.mockRefund(id.toString()))).isTrue();
    assertThat(TestKafka.events(user(1)::equals, 1, Duration.ofSeconds(30), Duration.ofSeconds(1)))
        .extracting(SaleEvent::payload)
        .containsExactly(new EventPayload.ReservationReleased(ReleaseReason.REFUNDED));
    assertThat(reconciler.reconcile().refunded()).isZero();
  }

  /** A user reserves and pays while a pass is reading: their charge must not look like one with no order. */
  @Test
  void aPaymentLandingWhileThePassReadsIsNotRefunded() {
    UUID late = UUID.randomUUID();
    PaymentProvider paysDuringTheRead = new PaymentProvider() {
      @Override public PaymentResult charge(Charge charge) {
        return provider.charge(charge);
      }
      @Override public boolean refund(String idempotencyKey) {
        return provider.refund(idempotencyKey);
      }
      @Override public List<SucceededCharge> succeededCharges() {
        TestRedis.reserve(redis, user(9), late, clock.instant(), clock.instant().plus(HOLD_TTL));
        provider.charge(new Charge(user(9), late, BigDecimal.ONE));
        holds.confirmPaid(user(9), late);
        return provider.succeededCharges();
      }
    };
    var reconciler = new Reconciler(holds, TestPostgres.recordStore(clock), recorder,
        new Sweeper(holds, events, clock), paysDuringTheRead, new Refunds(paysDuringTheRead, events, clock, meters),
        clock, SALE_STOCK, meters);

    assertThat(reconciler.reconcile().refunded()).isZero();
    assertThat(redis.hasKey(RedisKeys.mockRefund(late.toString()))).isFalse();
  }

  /** A payment recorded by the consumer while the pass runs must not show up as "only in Postgres". */
  @Test
  void aPaymentRecordedWhileThePassRunsIsNoGap() {
    UUID late = UUID.randomUUID();
    RecordStore real = TestPostgres.recordStore(clock);
    RecordStore paidMeanwhile = new RecordStore() {
      @Override public <T> T inTransaction(java.util.function.Function<Transaction, T> work) {
        return real.inTransaction(work);
      }
      @Override public List<lab.flashsale.orderservice.domain.ReservationRow> reserved() {
        return real.reserved();
      }
      @Override public java.util.Map<UUID, lab.flashsale.orderservice.domain.ReservationStatus> statusesOf(
          java.util.Collection<UUID> ids) {
        return real.statusesOf(ids);
      }
      @Override public java.util.Set<UUID> paidReservationIds() {
        TestRedis.reserve(redis, user(8), late, clock.instant(), clock.instant().plus(HOLD_TTL));
        holds.confirmPaid(user(8), late);
        recorder.record(SaleEvent.of(user(8), late, clock.instant(),
            new EventPayload.OrderPaid(Hold.orderIdFor(late), "ref", clock.instant())));
        return real.paidReservationIds();
      }
      @Override public void setSaleStock(long saleStock) {
        real.setSaleStock(saleStock);
      }
      @Override public int pruneProcessedEvents(Instant before) {
        return real.pruneProcessedEvents(before);
      }
    };
    var reconciler = new Reconciler(holds, paidMeanwhile, new EventRecorder(paidMeanwhile, meters),
        new Sweeper(holds, events, clock), provider, refunds, clock, SALE_STOCK, meters);

    assertThat(reconciler.reconcile().recordDrift()).isZero();
  }

  /** A paid event the consumer applies between two passes keeps its own reference and time: nothing is guessed. */
  @Test
  void aPaidEventStillInFlightIsNotOverwrittenByARepair() {
    UUID id = reserve(user(1));
    provider.charge(new Charge(user(1), id, BigDecimal.ONE));
    holds.confirmPaid(user(1), id);
    reconciler.reconcile(); // the paid event is still in Kafka: only suspected

    Instant paidAt = clock.instant().minusSeconds(5);
    recorder.record(SaleEvent.of(user(1), id, paidAt, new EventPayload.OrderPaid(Hold.orderIdFor(id), "real-ref",
        paidAt)));
    reconciler.reconcile();

    assertThat(jdbc.sql("SELECT payment_ref FROM orders WHERE id = :id").param("id", Hold.orderIdFor(id))
        .query(String.class).single()).isEqualTo("real-ref");
  }

  @Test
  void aChargeWhoseHoldIsStillActiveOrPaidIsNotRefunded() {
    UUID active = reserve(user(1));
    provider.charge(new Charge(user(1), active, BigDecimal.ONE));
    UUID paid = reserve(user(2));
    provider.charge(new Charge(user(2), paid, BigDecimal.ONE));
    holds.confirmPaid(user(2), paid);

    assertThat(reconciler.reconcile().refunded()).isZero();
  }

  /** A repair that fails (say it loses an insert race to the consumer) must not stop the rest of the pass. */
  @Test
  void aRepairThatFailsIsSkippedAndTheRestOfThePassStillRuns() {
    UUID failing = reserve(user(1));
    UUID fine = reserve(user(2));
    RecordStore real = TestPostgres.recordStore(clock);
    RecordStore failsOnce = new RecordStore() {
      @Override public <T> T inTransaction(java.util.function.Function<Transaction, T> work) {
        return real.inTransaction(tx -> work.apply(new Transaction() {
          @Override public boolean claimEvent(UUID eventId) {
            return tx.claimEvent(eventId);
          }
          @Override public java.util.Optional<lab.flashsale.orderservice.domain.ReservationRow> lockReservation(
              UUID reservationId) {
            if (reservationId.equals(failing)) {
              throw new org.springframework.dao.ConcurrencyFailureException("lost the insert race");
            }
            return tx.lockReservation(reservationId);
          }
          @Override public void apply(lab.flashsale.orderservice.domain.RecordChange change) {
            tx.apply(change);
          }
        }));
      }
      @Override public java.util.List<lab.flashsale.orderservice.domain.ReservationRow> reserved() {
        return real.reserved();
      }
      @Override public java.util.Map<UUID, lab.flashsale.orderservice.domain.ReservationStatus> statusesOf(
          java.util.Collection<UUID> ids) {
        return real.statusesOf(ids);
      }
      @Override public java.util.Set<UUID> paidReservationIds() {
        return real.paidReservationIds();
      }
      @Override public void setSaleStock(long saleStock) {
        real.setSaleStock(saleStock);
      }
      @Override public int pruneProcessedEvents(Instant before) {
        return real.pruneProcessedEvents(before);
      }
    };
    var reconciler = new Reconciler(holds, failsOnce, new EventRecorder(failsOnce, meters),
        new Sweeper(holds, events, clock), provider, refunds, clock, SALE_STOCK, meters);

    reconciler.reconcile();
    Reconciler.Report report = reconciler.reconcile();

    assertThat(report.repaired()).isEqualTo(1);
    assertThat(status(fine)).isEqualTo("reserved");
    assertThat(meters.counter(Reconciler.REPAIR_FAILED).count()).isEqualTo(1);
  }

  @Test
  void expiredHoldsTheSweeperMissedAreReleasedButNotOnesItIsAboutToReach() {
    reserve(user(1));
    clock.advance(HOLD_TTL);
    assertThat(reconciler.reconcile().released()).isZero(); // just expired: the sweeper's

    clock.advance(Reconciler.SWEEPER_GRACE);
    assertThat(reconciler.reconcile().released()).isEqualTo(1);
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("100");
    assertThat(meters.counter(Reconciler.RELEASED).count()).isEqualTo(1);
  }

  /** F7 (end-of-M6 audit): the dedup record only needs to outlive what Kafka can still redeliver. */
  @Test
  void processedEventsOlderThanFifteenDaysArePruned() {
    UUID old = UUID.randomUUID();
    UUID recent = UUID.randomUUID();
    jdbc.sql("INSERT INTO processed_events (event_id, processed_at) VALUES (:id, :at)").param("id", old)
        .param("at", Timestamp.from(clock.instant().minus(Duration.ofDays(16)))).update();
    jdbc.sql("INSERT INTO processed_events (event_id, processed_at) VALUES (:id, :at)").param("id", recent)
        .param("at", Timestamp.from(clock.instant().minus(Duration.ofDays(14)))).update();

    reconciler.reconcile();

    assertThat(jdbc.sql("SELECT event_id FROM processed_events").query(UUID.class).list()).containsExactly(recent);
  }

  @Test
  void theInvariantDriftIsZeroWhenStockHoldsAndPaidAddUpAndShowsALostUnit() {
    reserve(user(1));
    assertThat(reconciler.reconcile().invariantDrift()).isZero();

    redis.opsForValue().decrement(RedisKeys.STOCK); // a unit vanished
    assertThat(reconciler.reconcile().invariantDrift()).isEqualTo(-1);
    assertThat(meters.get(Reconciler.INVARIANT_DRIFT).gauge().value()).isEqualTo(-1);
    redis.opsForValue().increment(RedisKeys.STOCK); // put it back for the after-test check
  }

  private UUID reserve(String userId) {
    UUID id = UUID.randomUUID();
    TestRedis.reserve(redis, userId, id, clock.instant(), clock.instant().plus(HOLD_TTL));
    return id;
  }

  private String status(UUID id) {
    return jdbc.sql("SELECT status FROM reservation WHERE id = :id").param("id", id).query(String.class).single();
  }

  private String user(int i) {
    return run + "-user-" + i;
  }
}
