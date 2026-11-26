package lab.flashsale.orderservice.port;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import lab.flashsale.orderservice.domain.RecordChange;
import lab.flashsale.orderservice.domain.ReservationRow;
import lab.flashsale.orderservice.domain.ReservationStatus;

/** The durable record in Postgres. */
public interface RecordStore {

  /** Runs {@code work} in one transaction: all of its writes commit together, or none do. */
  <T> T inTransaction(Function<Transaction, T> work);

  /** Reservations still recorded as reserved: the reconciler checks each against Redis. */
  List<ReservationRow> reserved();

  /** The recorded status of each of these reservations that Postgres has a row for, in one query. */
  Map<UUID, ReservationStatus> statusesOf(Collection<UUID> reservationIds);

  /** The reservations recorded as paid. */
  Set<UUID> paidReservationIds();

  /** Forgets processed event ids recorded before {@code before}; returns how many. */
  int pruneProcessedEvents(Instant before);

  /** Sets the limit the paid-orders backstop enforces. */
  void setSaleStock(long saleStock);

  /** The writes of one transaction. */
  interface Transaction {

    /** Records the event as processed; false when it already was (a redelivery). */
    boolean claimEvent(UUID eventId);

    /** The reservation's row, locked until the transaction ends. */
    Optional<ReservationRow> lockReservation(UUID reservationId);

    void apply(RecordChange change);
  }
}
