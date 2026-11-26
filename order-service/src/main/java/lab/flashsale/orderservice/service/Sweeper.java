package lab.flashsale.orderservice.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.ReleaseReason;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.orderservice.domain.ExpiredHold;
import lab.flashsale.orderservice.port.HoldStore;

/**
 * Returns expired holds to stock. Every replica sweeps; the release script's ZREM lets exactly one of them release
 * each hold, and only that one publishes reservation.released.
 */
public final class Sweeper {

  /** Holds read per batch, and the batches per pass: up to 1,000 holds a pass. */
  static final int BATCH = 100;
  static final int MAX_BATCHES = 10;

  private final HoldStore holds;
  private final EventDelivery events;
  private final Clock clock;

  public Sweeper(HoldStore holds, EventDelivery events, Clock clock) {
    this.holds = holds;
    this.events = events;
    this.clock = clock;
  }

  /** One pass over holds expired by now; returns how many holds this call released. */
  public int sweep() {
    return sweepExpiredBefore(clock.instant());
  }

  /** One pass over holds that expired before {@code cutoff}; returns how many this call released. */
  public int sweepExpiredBefore(Instant cutoff) {
    int released = 0;
    for (int batch = 0; batch < MAX_BATCHES; batch++) {
      List<ExpiredHold> expired = holds.expired(cutoff, BATCH);
      for (ExpiredHold hold : expired) {
        if (holds.release(hold.userId(), hold.reservationId())) {
          released++;
          events.publish(SaleEvent.of(hold.userId(), hold.reservationId(), clock.instant(),
              new EventPayload.ReservationReleased(ReleaseReason.EXPIRED)));
        }
      }
      if (expired.size() < BATCH) {
        break;
      }
    }
    return released;
  }
}
