package lab.flashsale.waitingroom.entry;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.function.ToLongFunction;
import lab.flashsale.waitingroom.domain.QueueLevels;
import lab.flashsale.waitingroom.service.QueueService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The queue as metrics, read from Redis at each scrape: every instance reports the same shared values, so dashboards
 * take the max. With Redis down a gauge reads NaN (and the read failure is logged), not a stale number.
 */
@Component
public class QueueGauges {

  /** Users who joined and are not admitted yet. */
  public static final String WAITING = "waiting_room.queue.waiting";
  /** The admitted cursor; its rate is the admission rate. */
  public static final String ADMITTED = "waiting_room.queue.admitted";

  private static final Logger LOG = LoggerFactory.getLogger(QueueGauges.class);

  public QueueGauges(QueueService queue, MeterRegistry meters) {
    Gauge.builder(WAITING, queue, q -> read(q, QueueLevels::waiting)).register(meters);
    Gauge.builder(ADMITTED, queue, q -> read(q, QueueLevels::admitted)).register(meters);
  }

  static double read(QueueService queue, ToLongFunction<QueueLevels> value) {
    try {
      return value.applyAsLong(queue.levels());
    } catch (RuntimeException e) {
      LOG.warn("queue levels unavailable for the metrics: {}", e.toString());
      return Double.NaN;
    }
  }
}
