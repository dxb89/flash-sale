package lab.flashsale.saleapi.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import lab.flashsale.common.event.InvalidEventException;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.saleapi.port.EventSink;
import lab.flashsale.saleapi.port.RetryList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Publishes events right after the Redis call (CLAUDE.md, Rulings: no outbox). A failed publish goes to sale:retry and
 * is republished later; an event lost between the two (a crash) is repaired by the reconciler.
 */
public final class EventDelivery {

  /** Events that went to sale:retry because their publish failed or was not confirmed in time. */
  public static final String RETRIED = "sale_api.events.retried";
  /** Undecodable entries dropped from sale:retry. */
  public static final String DROPPED = "sale_api.events.dropped";
  /** Startups whose Kafka producer warm-up failed (Kafka down): the first sends pay for it instead. */
  public static final String WARMUP_FAILED = "sale_api.events.warmup_failed";
  /** Events lost: their publish failed and sale:retry was unavailable too. */
  public static final String LOST = "sale_api.events.lost";
  /**
   * How long a reserve waits for the broker's ack (a few ms when healthy). An event not confirmed by then also goes to
   * sale:retry; if the original send still arrives, consumers drop the second copy by its eventId. Inside N5's 300 ms.
   */
  static final Duration PUBLISH_WAIT = Duration.ofMillis(100);
  /** How long a republish waits for the broker before the event goes back to sale:retry. */
  static final Duration REPUBLISH_TIMEOUT = Duration.ofSeconds(5);

  private static final Logger LOG = LoggerFactory.getLogger(EventDelivery.class);

  private final EventSink sink;
  private final RetryList retry;
  private final Counter retried;
  private final Counter dropped;
  private final Counter lost;
  private final Counter warmUpFailed;

  public EventDelivery(EventSink sink, RetryList retry, MeterRegistry meters) {
    this.sink = sink;
    this.retry = retry;
    this.retried = meters.counter(RETRIED);
    this.dropped = meters.counter(DROPPED);
    this.lost = meters.counter(LOST);
    this.warmUpFailed = meters.counter(WARMUP_FAILED);
  }

  /** Prepares the sink before traffic, so the first sends of a sale are acked within PUBLISH_WAIT. */
  public void warmUp() {
    try {
      sink.warmUp();
    } catch (RuntimeException e) {
      warmUpFailed.increment();
      LOG.warn("Kafka producer warm-up failed, the first sends pay for it: {}", e.toString());
    }
  }

  /** Sends and waits up to PUBLISH_WAIT for the ack; an event not confirmed by then is in sale:retry on return. */
  public void publish(SaleEvent event) {
    try {
      sink.send(event).get(PUBLISH_WAIT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (Exception e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      toRetry(event, e);
    }
  }

  /** Sends up to {@code max} waiting events, oldest first; stops at the first failure. Returns how many were sent. */
  public int republishPending(int max) {
    int sent = 0;
    while (sent < max) {
      Optional<SaleEvent> next;
      try {
        next = retry.pop();
      } catch (InvalidEventException e) {
        dropped.increment();
        LOG.warn("dropped an undecodable entry from sale:retry: {}", e.getMessage());
        continue;
      }
      if (next.isEmpty()) {
        break;
      }
      SaleEvent event = next.get();
      // shortcut: an instance that crashes here loses the event it popped. LMOVE to a per-instance processing list
      // would keep it; until then the reconciler (M5) recreates the record.
      try {
        sink.send(event).get(REPUBLISH_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        sent++;
      } catch (Exception e) {
        if (e instanceof InterruptedException) {
          Thread.currentThread().interrupt();
        }
        toRetry(event, e);
        break;
      }
    }
    return sent;
  }

  private void toRetry(SaleEvent event, Throwable failure) {
    retried.increment();
    LOG.warn("publish of {} {} failed, pushed to sale:retry: {}", event.type().wireName(), event.eventId(),
        failure.toString());
    try {
      retry.push(event);
    } catch (RuntimeException e) {
      // shortcut: with Kafka and Redis both down the event is lost here; the reconciler (M5) recreates the record.
      lost.increment();
      LOG.error("event {} lost: sale:retry unavailable too", event.eventId(), e);
    }
  }
}
