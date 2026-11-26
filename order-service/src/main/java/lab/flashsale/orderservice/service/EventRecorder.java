package lab.flashsale.orderservice.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.orderservice.domain.Decision;
import lab.flashsale.orderservice.domain.ReservationRow;
import lab.flashsale.orderservice.domain.Transitions;
import lab.flashsale.orderservice.port.RecordStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes what Redis decided into Postgres (CLAUDE.md, Invariant 6): one transaction per event, which first claims the
 * event id (a redelivery claims nothing and is skipped), then applies only valid transitions.
 */
public final class EventRecorder {

  /** What an event did to the record. */
  public enum Outcome { APPLIED, STALE, DUPLICATE }

  /** Events skipped because their id was already processed (a redelivery). */
  public static final String DUPLICATES = "order_service.events.duplicate";
  /** Events, or reconciler observations, ignored because the record had moved past them. */
  public static final String STALE = "order_service.events.stale";

  private static final Logger LOG = LoggerFactory.getLogger(EventRecorder.class);

  private final RecordStore store;
  private final Counter duplicates;
  private final Counter stale;

  public EventRecorder(RecordStore store, MeterRegistry meters) {
    this.store = store;
    this.duplicates = meters.counter(DUPLICATES);
    this.stale = meters.counter(STALE);
  }

  /** Startup: gives the paid-orders backstop in Postgres its limit. */
  public void prepare(long saleStock) {
    store.setSaleStock(saleStock);
  }

  /** Records one consumed event, at most once per event id. */
  public Outcome record(SaleEvent event) {
    Outcome outcome = store.inTransaction(tx -> tx.claimEvent(event.eventId())
        ? apply(tx, event.userId(), event.reservationId(), event.payload())
        : Outcome.DUPLICATE);
    if (outcome == Outcome.DUPLICATE) {
      duplicates.increment();
      LOG.warn("skipped {} {}: already processed", event.type().wireName(), event.eventId());
    }
    return outcome;
  }

  /** Records what the reconciler saw in Redis, through the same transitions; there is no event id to claim. */
  public Outcome observe(String userId, UUID reservationId, EventPayload observed) {
    return store.inTransaction(tx -> apply(tx, userId, reservationId, observed));
  }

  private Outcome apply(RecordStore.Transaction tx, String userId, UUID reservationId, EventPayload payload) {
    Optional<ReservationRow> current = tx.lockReservation(reservationId);
    Decision decision = Transitions.decide(current, userId, reservationId, payload);
    decision.changes().forEach(tx::apply);
    if (decision.stale().isPresent()) {
      stale.increment();
      LOG.warn("ignored {} for {}: {}", payload.type().wireName(), reservationId, decision.stale().get());
      return Outcome.STALE;
    }
    return Outcome.APPLIED;
  }
}
