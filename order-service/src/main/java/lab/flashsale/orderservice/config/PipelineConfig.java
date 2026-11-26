package lab.flashsale.orderservice.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lab.flashsale.common.Topics;
import lab.flashsale.common.event.InvalidEventException;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

/**
 * How the consumer handles a failing event (CLAUDE.md, Invariant 6 and Conventions). Transient: Postgres can't be
 * reached, so the event is retried with backoff until it can be (the consumer waits; Kafka holds the backlog).
 * Permanent: an undecodable event, or a violation of the record's rules (the backstop), goes straight to the DLQ.
 * Anything else: 3 retries, then the DLQ.
 */
@Configuration
public class PipelineConfig {

  /** Events sent to the DLQ. */
  public static final String DEAD_LETTERED = "order_service.events.dead_lettered";

  private static final Logger LOG = LoggerFactory.getLogger(PipelineConfig.class);

  @Bean
  DefaultErrorHandler orderEventErrorHandler(KafkaTemplate<String, String> kafka, MeterRegistry meters) {
    return errorHandler(new DeadLetterPublishingRecoverer(kafka,
        (record, failure) -> new TopicPartition(Topics.ORDERS_DLQ, record.partition())), meters);
  }

  /** The policy, apart from where dead letters go, so a test can drive it directly. */
  static DefaultErrorHandler errorHandler(ConsumerRecordRecoverer toDlq, MeterRegistry meters) {
    Counter deadLettered = meters.counter(DEAD_LETTERED);
    var handler = new DefaultErrorHandler((record, failure) -> {
      toDlq.accept(record, failure); // throws if the DLQ is unreachable: then the record is retried, not counted
      deadLettered.increment();
      LOG.warn("event at {}-{}@{} sent to the DLQ: {}", record.topic(), record.partition(), record.offset(),
          rootCause(failure).toString());
    }, new FixedBackOff(200, 3));
    // Permanent: retrying cannot help. An integrity violation here is the backstop or a second paid row for one user
    // (a concurrent insert of the same row surfaces as a ConcurrencyFailureException, which is transient).
    handler.addNotRetryableExceptions(InvalidEventException.class, DataIntegrityViolationException.class);
    handler.setBackOffFunction((record, failure) -> isTransient(failure) ? untilPostgresIsBack() : null);
    return handler;
  }

  /**
   * Postgres can't be reached (no connection, no transaction): retrying when it is back will succeed. A statement
   * timeout, a deadlock or a concurrent insert are not this; they get the three retries.
   */
  static boolean isTransient(Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof CannotCreateTransactionException || t instanceof DataAccessResourceFailureException) {
        return true;
      }
    }
    return false;
  }

  private static ExponentialBackOff untilPostgresIsBack() {
    var backOff = new ExponentialBackOff(500, 2);
    backOff.setMaxInterval(10_000); // and no limit on attempts or elapsed time
    return backOff;
  }

  private static Throwable rootCause(Throwable failure) {
    Throwable t = failure;
    while (t.getCause() != null) {
      t = t.getCause();
    }
    return t;
  }
}
