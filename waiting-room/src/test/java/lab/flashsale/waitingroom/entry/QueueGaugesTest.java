package lab.flashsale.waitingroom.entry;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.OptionalLong;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.waitingroom.port.QueueStore;
import lab.flashsale.waitingroom.domain.QueueLevels;
import lab.flashsale.waitingroom.service.QueueService;
import org.junit.jupiter.api.Test;

class QueueGaugesTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  @Test
  void theGaugesReportWaitingUsersAndTheCursor() {
    new QueueGauges(service(new Levels(new QueueLevels(1_000, 300))), meters);

    assertThat(meters.get(QueueGauges.WAITING).gauge().value()).isEqualTo(700);
    assertThat(meters.get(QueueGauges.ADMITTED).gauge().value()).isEqualTo(300);
  }

  @Test
  void withRedisDownTheGaugesReadNotANumberRatherThanAStaleValue() {
    new QueueGauges(service(new Levels(null)), meters);

    assertThat(meters.get(QueueGauges.WAITING).gauge().value()).isNaN();
  }

  private static QueueService service(QueueStore store) {
    TokenSigner signer = new TokenSigner("test-secret-0123456789abcdef-0123".getBytes(StandardCharsets.UTF_8));
    return new QueueService(store, signer, Clock.systemUTC(), 300, Duration.ofMinutes(5));
  }

  /** A store that only answers levels: the given ones, or fails as Redis down does. */
  private record Levels(QueueLevels levels) implements QueueStore {
    @Override public QueueLevels levels() {
      if (levels == null) {
        throw new IllegalStateException("Redis unreachable");
      }
      return levels;
    }
    @Override public long join(String userId) {
      throw new UnsupportedOperationException();
    }
    @Override public OptionalLong position(String userId) {
      throw new UnsupportedOperationException();
    }
    @Override public long admitted() {
      throw new UnsupportedOperationException();
    }
    @Override public OptionalLong tryAdmitStep(Duration tick, long step) {
      throw new UnsupportedOperationException();
    }
  }
}
