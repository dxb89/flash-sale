package lab.flashsale.orderservice.entry;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import lab.flashsale.orderservice.service.Sweeper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every second, returns expired holds to stock. Every replica runs it; the release script lets one win each hold. */
@Component
public class SweeperJob {

  /** Epoch seconds when this instance last finished a pass; stale means the job is stuck. */
  public static final String LAST_COMPLETED = "order_service.sweeper.last_completed";

  private final Sweeper sweeper;
  private final Clock clock;
  private final AtomicLong lastCompletedMs = new AtomicLong();

  public SweeperJob(Sweeper sweeper, Clock clock, MeterRegistry meters) {
    this.sweeper = sweeper;
    this.clock = clock;
    Gauge.builder(LAST_COMPLETED, lastCompletedMs, ms -> ms.get() / 1000.0).baseUnit("seconds").register(meters);
  }

  @Scheduled(fixedDelay = 1000)
  public void sweep() {
    sweeper.sweep();
    lastCompletedMs.set(clock.millis());
  }
}
