package lab.flashsale.waitingroom.entry;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.waitingroom.service.QueueService;
import lab.flashsale.waitingroom.service.UserId;
import lab.flashsale.waitingroom.support.MutableClock;
import lab.flashsale.waitingroom.support.TestRedis;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class AdmitterJobTest {

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final MutableClock clock = new MutableClock(Instant.parse("2026-11-26T10:00:00Z"));
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final QueueService queue = new QueueService(TestRedis.queueStore(redis),
      new TokenSigner("test-secret-0123456789abcdef-0123".getBytes(StandardCharsets.UTF_8)), clock, 300,
      Duration.ofMinutes(5));
  private final AdmitterJob job = new AdmitterJob(queue, clock, meters);

  @BeforeEach
  void cleanRedis() {
    TestRedis.flush(redis);
  }

  @Test
  void eachAttemptExportsWhenItLastCompleted() {
    queue.join(new UserId("user-1"));
    job.admit();
    assertThat(lastCompleted()).isEqualTo(clock.instant().toEpochMilli() / 1000.0);
    assertThat(redis.opsForValue().get(RedisKeys.ADMITTED)).isEqualTo("1");

    clock.advance(Duration.ofMillis(250));
    job.admit(); // loses: the tick is still held, but the attempt completed
    assertThat(lastCompleted()).isEqualTo(clock.instant().toEpochMilli() / 1000.0);
  }

  private double lastCompleted() {
    return meters.get(AdmitterJob.LAST_COMPLETED).gauge().value();
  }
}
