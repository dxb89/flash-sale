package lab.flashsale.orderservice.entry;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import lab.flashsale.orderservice.service.Reconciler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every 30 seconds (SPEC.md, Reconciler), brings Postgres in line with Redis. */
@Component
public class ReconcilerJob {

  /** Epoch seconds when this instance last finished a pass; stale means the job is stuck. */
  public static final String LAST_COMPLETED = "order_service.reconciler.last_completed";

  private final Reconciler reconciler;
  private final Clock clock;
  private final AtomicLong lastCompletedMs = new AtomicLong();

  public ReconcilerJob(Reconciler reconciler, Clock clock, MeterRegistry meters) {
    this.reconciler = reconciler;
    this.clock = clock;
    Gauge.builder(LAST_COMPLETED, lastCompletedMs, ms -> ms.get() / 1000.0).baseUnit("seconds").register(meters);
  }

  @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
  public void reconcile() {
    reconciler.reconcile();
    lastCompletedMs.set(clock.millis());
  }
}
