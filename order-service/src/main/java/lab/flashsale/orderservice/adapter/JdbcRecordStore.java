package lab.flashsale.orderservice.adapter;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import lab.flashsale.orderservice.domain.RecordChange;
import lab.flashsale.orderservice.domain.ReservationRow;
import lab.flashsale.orderservice.domain.ReservationStatus;
import lab.flashsale.orderservice.port.RecordStore;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** The record in Postgres. Every statement is static SQL with bound parameters (docs/SECURITY.md, class 4). */
public final class JdbcRecordStore implements RecordStore {

  private static final RowMapper<ReservationRow> RESERVATION = (rs, n) -> new ReservationRow(
      rs.getObject("id", UUID.class), rs.getString("user_id"), ReservationStatus.fromColumn(rs.getString("status")),
      Optional.ofNullable(rs.getTimestamp("expires_at")).map(Timestamp::toInstant), rs.getInt("version"));

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;

  public JdbcRecordStore(JdbcClient jdbc, TransactionTemplate transactions, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.clock = clock;
  }

  @Override
  public <T> T inTransaction(Function<Transaction, T> work) {
    return transactions.execute(status -> work.apply(new JdbcTransaction()));
  }

  @Override
  public List<ReservationRow> reserved() {
    return jdbc.sql("SELECT id, user_id, status, expires_at, version FROM reservation WHERE status = 'reserved'")
        .query(RESERVATION).list();
  }

  @Override
  public Map<UUID, ReservationStatus> statusesOf(Collection<UUID> reservationIds) {
    Map<UUID, ReservationStatus> statuses = new HashMap<>();
    if (reservationIds.isEmpty()) {
      return statuses;
    }
    jdbc.sql("SELECT id, status FROM reservation WHERE id = ANY(:ids)")
        .param("ids", reservationIds.toArray(UUID[]::new))
        .query((rs, n) -> statuses.put(rs.getObject("id", UUID.class),
            ReservationStatus.fromColumn(rs.getString("status")))).list();
    return statuses;
  }

  @Override
  public Set<UUID> paidReservationIds() {
    return new HashSet<>(jdbc.sql("SELECT id FROM reservation WHERE status = 'paid'").query(UUID.class).list());
  }

  @Override
  public int pruneProcessedEvents(Instant before) {
    return jdbc.sql("DELETE FROM processed_events WHERE processed_at < :before")
        .param("before", Timestamp.from(before)).update();
  }

  @Override
  public void setSaleStock(long saleStock) {
    jdbc.sql("""
        INSERT INTO sale_settings (name, value) VALUES ('sale_stock', :value)
        ON CONFLICT (name) DO UPDATE SET value = EXCLUDED.value""").param("value", saleStock).update();
  }

  private final class JdbcTransaction implements Transaction {

    @Override
    public boolean claimEvent(UUID eventId) {
      return jdbc.sql("""
          INSERT INTO processed_events (event_id, processed_at) VALUES (:id, :at)
          ON CONFLICT (event_id) DO NOTHING""")
          .param("id", eventId).param("at", Timestamp.from(clock.instant())).update() == 1;
    }

    @Override
    public Optional<ReservationRow> lockReservation(UUID reservationId) {
      return jdbc.sql("SELECT id, user_id, status, expires_at, version FROM reservation WHERE id = :id FOR UPDATE")
          .param("id", reservationId).query(RESERVATION).optional();
    }

    @Override
    public void apply(RecordChange change) {
      switch (change) {
        case RecordChange.InsertReservation insert -> {
          int inserted = jdbc.sql("""
              INSERT INTO reservation (id, user_id, status, expires_at, version)
              VALUES (:id, :user, :status, :expires, 0)
              ON CONFLICT (id) DO NOTHING""")
              .param("id", insert.id()).param("user", insert.userId()).param("status", insert.status().column())
              .param("expires", insert.expiresAt().map(Timestamp::from).orElse(null)).update();
          if (inserted == 0) {
            // Another writer (the reconciler, a redelivery) inserted it after our lock found nothing: decide again.
            throw new ConcurrencyFailureException("reservation " + insert.id() + " was inserted concurrently");
          }
        }
        case RecordChange.UpdateStatus update -> {
          int updated = jdbc.sql("""
              UPDATE reservation SET status = :status, version = version + 1 WHERE id = :id AND version = :version""")
              .param("status", update.status().column()).param("id", update.id())
              .param("version", update.version()).update();
          if (updated != 1) {
            throw new IllegalStateException("reservation " + update.id() + " changed under its lock");
          }
        }
        case RecordChange.FillExpiry fill -> jdbc.sql("""
            UPDATE reservation SET expires_at = :expires WHERE id = :id AND expires_at IS NULL""")
            .param("expires", Timestamp.from(fill.expiresAt())).param("id", fill.id()).update();
        case RecordChange.InsertOrder order -> jdbc.sql("""
            INSERT INTO orders (id, reservation_id, status, payment_ref, paid_at)
            VALUES (:id, :reservation, 'paid', :ref, :paidAt)
            ON CONFLICT (reservation_id) DO NOTHING""")
            .param("id", order.orderId()).param("reservation", order.reservationId())
            .param("ref", order.paymentRef()).param("paidAt", Timestamp.from(order.paidAt())).update();
      }
    }
  }
}
