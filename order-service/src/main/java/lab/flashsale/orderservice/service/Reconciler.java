package lab.flashsale.orderservice.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.ReleaseReason;
import lab.flashsale.orderservice.domain.ActiveHold;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.domain.PaidReservation;
import lab.flashsale.orderservice.domain.ReconcilePlan;
import lab.flashsale.orderservice.domain.ReservationRow;
import lab.flashsale.orderservice.domain.ReservationStatus;
import lab.flashsale.orderservice.domain.StockSnapshot;
import lab.flashsale.orderservice.domain.SucceededCharge;
import lab.flashsale.orderservice.port.HoldStore;
import lab.flashsale.orderservice.port.PaymentProvider;
import lab.flashsale.orderservice.port.RecordStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Brings Postgres in line with Redis, which decided (SPEC.md, Reconciler): reads both, lets {@link ReconcilePlan}
 * decide, then repairs what lost events left out (a gap seen on two passes in a row, so an event still in flight is
 * not overwritten), refunds charges that never became an order, and measures the stock invariant and the paid gap.
 * Every replica runs it; each step is idempotent, so two at once only repeat work.
 */
public final class Reconciler {

  /** Holds expired longer ago than this are the reconciler's to release: the sweeper, every second, missed them. */
  static final Duration SWEEPER_GRACE = Duration.ofSeconds(10);
  /**
   * How long a processed event id is kept: longer than Kafka keeps an event. Its default retention is 7 days, but it
   * deletes whole segments, which roll every 7 days, so an event can stay up to 14 days; a group that lost its offsets
   * and replays from the start finds every id still here. (A replay would be harmless anyway: events apply only as
   * valid transitions on the stored row.)
   */
  static final Duration DEDUP_WINDOW = Duration.ofDays(15);
  /** How many reservation ids a drift warning names. */
  static final int NAMED = 10;

  /** Rows created or moved to match Redis (events that never arrived). */
  public static final String REPAIRED = "order_service.reconciler.repaired";
  /** Repairs that failed this pass (a race with the consumer, Postgres gone); the next pass retries them. */
  public static final String REPAIR_FAILED = "order_service.reconciler.repair_failed";
  /** Expired holds the reconciler released because the sweeper had not. */
  public static final String RELEASED = "order_service.reconciler.released";
  /** stock + active holds + paid - SALE_STOCK, from one atomic snapshot; anything but 0 breaks Invariant 1. */
  public static final String INVARIANT_DRIFT = "order_service.invariant.drift";
  /** Paid reservations only Postgres or only Redis has, after repair; events still in flight show here briefly. */
  public static final String RECORD_DRIFT = "order_service.reconciler.drift";

  private static final Logger LOG = LoggerFactory.getLogger(Reconciler.class);

  /** What one pass found and did. */
  public record Report(int released, int repaired, int refunded, long invariantDrift, long recordDrift) {}

  private final HoldStore holds;
  private final RecordStore records;
  private final EventRecorder recorder;
  private final Sweeper sweeper;
  private final PaymentProvider provider;
  private final Refunds refunds;
  private final Clock clock;
  private final long saleStock;
  private final Counter repairedCount;
  private final Counter repairFailedCount;
  private final Counter releasedCount;
  private final AtomicLong invariantDrift = new AtomicLong();
  private final AtomicLong recordDrift = new AtomicLong();
  /** The repairs the last pass planned; one is made only when two passes in a row plan it. */
  private volatile Set<ReconcilePlan.Suspect> suspected = Set.of();

  public Reconciler(HoldStore holds, RecordStore records, EventRecorder recorder, Sweeper sweeper,
      PaymentProvider provider, Refunds refunds, Clock clock, long saleStock, MeterRegistry meters) {
    this.holds = holds;
    this.records = records;
    this.recorder = recorder;
    this.sweeper = sweeper;
    this.provider = provider;
    this.refunds = refunds;
    this.clock = clock;
    this.saleStock = saleStock;
    this.repairedCount = meters.counter(REPAIRED);
    this.repairFailedCount = meters.counter(REPAIR_FAILED);
    this.releasedCount = meters.counter(RELEASED);
    meters.gauge(INVARIANT_DRIFT, invariantDrift);
    meters.gauge(RECORD_DRIFT, recordDrift);
  }

  public Report reconcile() {
    int released = sweeper.sweepExpiredBefore(clock.instant().minus(SWEEPER_GRACE));
    if (released > 0) {
      releasedCount.increment(released);
      LOG.warn("released {} expired holds the sweeper had not reached", released);
    }

    int pruned = records.pruneProcessedEvents(clock.instant().minus(DEDUP_WINDOW));
    if (pruned > 0) {
      LOG.info("forgot {} processed event ids older than {}", pruned, DEDUP_WINDOW);
    }

    // Load, in an order that keeps every race on the safe side:
    // - charges before holds and paid: a charge listed had its hold by then, so the reads after find it live, paid,
    //   or really gone; a payment landing mid-pass is never taken for money with no order;
    // - Postgres before Redis: a reserve between the reads is not mistaken for a lost hold.
    List<SucceededCharge> charges = provider.succeededCharges();
    List<ReservationRow> recordedReserved = records.reserved();
    List<ActiveHold> active = holds.activeHolds();
    List<PaidReservation> paid = holds.paidReservations().entrySet().stream()
        .map(user -> new PaidReservation(user.getKey(), user.getValue())).toList();
    Set<UUID> lookup = new HashSet<>();
    active.forEach(hold -> lookup.add(hold.reservationId()));
    paid.forEach(user -> lookup.add(user.reservationId()));
    Map<UUID, ReservationStatus> recorded = records.statusesOf(lookup);

    // Decide.
    ReconcilePlan found = ReconcilePlan.of(recordedReserved, recorded, active, paid, charges);
    ReconcilePlan plan = found.seenBefore(suspected);
    suspected = found.suspects();

    // Write.
    Instant now = clock.instant();
    Map<UUID, String> paymentRefs = new HashMap<>();
    charges.forEach(charge -> paymentRefs.put(charge.reservationId(), charge.paymentRef()));
    int repaired = 0;
    for (ActiveHold hold : plan.unrecordedHolds()) {
      repaired += repair(hold.userId(), hold.reservationId(), new EventPayload.ReservationCreated(hold.expiresAt()));
    }
    for (PaidReservation user : plan.unrecordedPayments()) {
      UUID id = user.reservationId();
      repaired += repair(user.userId(), id, new EventPayload.OrderPaid(Hold.orderIdFor(id),
          paymentRefs.getOrDefault(id, "unknown (reconciled)"), now));
    }
    for (ReservationRow row : plan.endedReserved()) {
      repaired += repair(row.userId(), row.id(), new EventPayload.ReservationReleased(ReleaseReason.EXPIRED));
    }
    int refunded = 0;
    for (SucceededCharge charge : plan.refundable()) {
      if (refunds.refund(charge.userId(), charge.reservationId(), "it succeeded but never became an order")) {
        refunded++;
      }
    }

    // Measure.
    StockSnapshot snapshot = holds.snapshot();
    long drift = snapshot.drift(saleStock);
    invariantDrift.set(drift);
    if (drift != 0) {
      LOG.error("stock invariant broken: stock {} + active holds {} + paid {} is {} off the sale stock {}",
          snapshot.stock(), snapshot.activeHolds(), snapshot.paid(), drift, saleStock);
    }
    // Postgres, then Redis again: Redis never un-pays, so a reservation paid since the first read is on both sides.
    Set<UUID> recordedPaid = records.paidReservationIds();
    Set<UUID> redisPaid = new HashSet<>(holds.paidReservations().values());
    var gap = ReconcilePlan.PaidGap.of(recordedPaid, redisPaid);
    long behind = gap.onlyInPostgres().size() + (long) gap.onlyInRedis().size();
    recordDrift.set(behind);
    if (!gap.isEmpty()) {
      LOG.warn("paid record drift: {} only in Postgres {}, {} only in Redis {}", gap.onlyInPostgres().size(),
          gap.onlyInPostgres().stream().limit(NAMED).toList(), gap.onlyInRedis().size(),
          gap.onlyInRedis().stream().limit(NAMED).toList());
    }
    return new Report(released, repaired, refunded, drift, behind);
  }

  /** One repair; a failure (a race with the consumer, a constraint, Postgres gone) is counted, and the pass goes on. */
  private int repair(String userId, UUID reservationId, EventPayload observed) {
    try {
      if (recorder.observe(userId, reservationId, observed) != EventRecorder.Outcome.APPLIED) {
        return 0;
      }
    } catch (RuntimeException e) {
      repairFailedCount.increment();
      LOG.warn("could not repair {} ({}), the next pass retries: {}", reservationId, observed.type().wireName(),
          e.toString());
      return 0;
    }
    repairedCount.increment();
    LOG.warn("repaired {}: recorded {} that no event brought", reservationId, observed.type().wireName());
    return 1;
  }
}
