package lab.flashsale.orderservice.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import lab.flashsale.common.event.InvalidEventException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.transaction.CannotCreateTransactionException;

/** The consumer's error policy, attempt by attempt: handleOne answers true once the record went to the DLQ. */
class PipelineErrorHandlerTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final List<Throwable> deadLettered = new ArrayList<>();
  private final DefaultErrorHandler handler =
      PipelineConfig.errorHandler((record, failure) -> deadLettered.add(failure), meters);
  private final MessageListenerContainer container = mock(MessageListenerContainer.class);

  @Test
  void anUndecodableEventOrAnIntegrityViolationGoesStraightToTheDlq() {
    assertThat(attempt(new InvalidEventException("not JSON"), "a")).isTrue();
    assertThat(attempt(new DataIntegrityViolationException("orders backstop"), "b")).isTrue();
    assertThat(meters.counter(PipelineConfig.DEAD_LETTERED).count()).isEqualTo(2);
  }

  @Test
  void anyOtherFailureGetsThreeRetriesThenTheDlq() {
    for (int retry = 0; retry < 3; retry++) {
      assertThat(attempt(new QueryTimeoutException("statement timeout"), "c")).as("attempt %d", retry).isFalse();
    }
    assertThat(attempt(new QueryTimeoutException("statement timeout"), "c")).isTrue();
  }

  @Test
  void postgresUnreachableIsRetriedWithoutLimit() {
    for (int attempt = 0; attempt < 20; attempt++) {
      assertThat(attempt(new CannotGetJdbcConnectionException("down"), "d")).isFalse();
      assertThat(attempt(new CannotCreateTransactionException("down"), "e")).isFalse();
    }
    assertThat(deadLettered).isEmpty();
  }

  private boolean attempt(RuntimeException failure, String key) {
    var record = new ConsumerRecord<>("flash-sale.orders", 0, key.hashCode() & 0xff, key, "v");
    return handler.handleOne(failure, record, null, container);
  }
}
