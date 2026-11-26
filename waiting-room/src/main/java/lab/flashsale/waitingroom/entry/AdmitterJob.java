package lab.flashsale.waitingroom.entry;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import lab.flashsale.waitingroom.service.QueueService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every instance tries an admission step every ADMIT_ATTEMPT_MS; the Redis tick lets one of them win about once a
 * second. */
@Component
public class AdmitterJob {

  /** Epoch seconds when this instance last finished an attempt, won or not; stale means the job is stuck. */
  public static final String LAST_COMPLETED = "waiting_room.admitter.last_completed";

  private final QueueService queue;
  private final Clock clock;
  private final AtomicLong lastCompletedMs = new AtomicLong();

  public AdmitterJob(QueueService queue, Clock clock, MeterRegistry meters) {
    this.queue = queue;
    this.clock = clock;
    Gauge.builder(LAST_COMPLETED, lastCompletedMs, ms -> ms.get() / 1000.0).baseUnit("seconds").register(meters);
  }

  @Scheduled(fixedDelay = QueueService.ADMIT_ATTEMPT_MS)
  public void admit() {
    queue.admitStep();
    lastCompletedMs.set(clock.millis());
  }
}
