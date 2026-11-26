package lab.flashsale.orderservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.ReleaseReason;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.support.TestPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

class EventRecorderTest {

  private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final EventRecorder recorder = new EventRecorder(TestPostgres.recordStore(Clock.systemUTC()), meters);
  private final JdbcClient jdbc = TestPostgres.jdbc();
  private final UUID id = UUID.randomUUID();

  @BeforeEach
  void emptyRecord() {
    TestPostgres.reset(100);
  }

  @Test
  void aDuplicateEventIsAppliedOnce() {
    SaleEvent created = event(new EventPayload.ReservationCreated(NOW.plusSeconds(600)));

    assertThat(recorder.record(created)).isEqualTo(EventRecorder.Outcome.APPLIED);
    assertThat(recorder.record(created)).isEqualTo(EventRecorder.Outcome.DUPLICATE);

    assertThat(count("SELECT count(*) FROM reservation")).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM processed_events")).isEqualTo(1);
    assertThat(meters.counter(EventRecorder.DUPLICATES).count()).isEqualTo(1);
  }

  @Test
  void aReserveThenPayIsRecordedAsAPaidReservationWithItsOrder() {
    recorder.record(event(new EventPayload.ReservationCreated(NOW.plusSeconds(600))));
    recorder.record(event(paid()));

    assertThat(status()).isEqualTo("paid");
    assertThat(jdbc.sql("SELECT id FROM orders WHERE reservation_id = :id").param("id", id).query(UUID.class)
        .single()).isEqualTo(Hold.orderIdFor(id));
  }

  @Test
  void anOutOfOrderEventIsIgnored() {
    recorder.record(event(new EventPayload.ReservationCreated(NOW.plusSeconds(600))));
    recorder.record(event(paid()));

    assertThat(recorder.record(event(new EventPayload.ReservationReleased(ReleaseReason.EXPIRED))))
        .isEqualTo(EventRecorder.Outcome.STALE);

    assertThat(status()).isEqualTo("paid");
    assertThat(meters.counter(EventRecorder.STALE).count()).isEqualTo(1);
  }

  @Test
  void aPaidEventBeforeItsCreatedStillRecordsThePaymentAndTheLateCreatedAddsTheExpiry() {
    recorder.record(event(paid()));
    recorder.record(event(new EventPayload.ReservationCreated(NOW.plusSeconds(600))));

    assertThat(status()).isEqualTo("paid");
    assertThat(jdbc.sql("SELECT expires_at FROM reservation WHERE id = :id").param("id", id)
        .query(java.sql.Timestamp.class).single().toInstant()).isEqualTo(NOW.plusSeconds(600));
    assertThat(count("SELECT count(*) FROM orders")).isEqualTo(1);
  }

  @Test
  void theBackstopRejectsAPaidOrderPastTheSaleStockEvenUnderConcurrentInserts() throws Exception {
    TestPostgres.reset(5);
    List<Callable<Boolean>> payments = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      UUID reservation = UUID.randomUUID();
      String user = "user-" + i;
      payments.add(() -> {
        try {
          recorder.record(SaleEvent.of(user, reservation, NOW,
              new EventPayload.OrderPaid(Hold.orderIdFor(reservation), "ref", NOW)));
          return true;
        } catch (DataAccessException backstop) {
          return false;
        }
      });
    }

    long recorded;
    try (var pool = Executors.newFixedThreadPool(10)) {
      recorded = pool.invokeAll(payments).stream().filter(f -> {
        try {
          return f.get();
        } catch (Exception e) {
          throw new IllegalStateException(e);
        }
      }).count();
    }

    assertThat(recorded).isEqualTo(5);
    assertThat(count("SELECT count(*) FROM orders")).isEqualTo(5);
    assertThat(count("SELECT count(*) FROM reservation")).isEqualTo(5); // the rejected ones rolled back whole
  }

  @Test
  void aUserCanHoldAgainAfterARelease() {
    UUID second = UUID.randomUUID();
    recorder.record(event(new EventPayload.ReservationCreated(NOW.plusSeconds(600))));
    recorder.record(event(new EventPayload.ReservationReleased(ReleaseReason.EXPIRED)));

    recorder.record(SaleEvent.of("user-1", second, NOW, new EventPayload.ReservationCreated(NOW.plusSeconds(900))));

    assertThat(count("SELECT count(*) FROM reservation WHERE user_id = 'user-1'")).isEqualTo(2);
  }

  @Test
  void aUserCannotBeRecordedAsPayingTwice() {
    recorder.record(event(paid()));
    UUID second = UUID.randomUUID();

    assertThatThrownBy(() -> recorder.record(SaleEvent.of("user-1", second, NOW,
        new EventPayload.OrderPaid(Hold.orderIdFor(second), "ref", NOW)))).isInstanceOf(DataAccessException.class);
  }

  private EventPayload paid() {
    return new EventPayload.OrderPaid(Hold.orderIdFor(id), "mock-ref", NOW.plusSeconds(30));
  }

  private SaleEvent event(EventPayload payload) {
    return SaleEvent.of("user-1", id, NOW, payload);
  }

  private String status() {
    return jdbc.sql("SELECT status FROM reservation WHERE id = :id").param("id", id).query(String.class).single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }
}
