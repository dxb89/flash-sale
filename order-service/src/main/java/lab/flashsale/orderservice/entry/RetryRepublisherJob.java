package lab.flashsale.orderservice.entry;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import lab.flashsale.common.delivery.EventDelivery;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every second, republishes events waiting in sale:retry. Every instance runs it; RPOP hands each event to one. */
@Component
public class RetryRepublisherJob {

  /** Epoch seconds when this instance last finished a pass; stale means the job is stuck. */
  public static final String LAST_COMPLETED = "order_service.retry_republisher.last_completed";
  /** Events sent per pass at most, so one pass stays short. */
  static final int BATCH = 100;

  private final EventDelivery events;
  private final Clock clock;
  private final AtomicLong lastCompletedMs = new AtomicLong();

  public RetryRepublisherJob(EventDelivery events, Clock clock, MeterRegistry meters) {
    this.events = events;
    this.clock = clock;
    Gauge.builder(LAST_COMPLETED, lastCompletedMs, ms -> ms.get() / 1000.0).baseUnit("seconds").register(meters);
  }

  @Scheduled(fixedDelay = 1000)
  public void republish() {
    events.republishPending(BATCH);
    lastCompletedMs.set(clock.millis());
  }
}
