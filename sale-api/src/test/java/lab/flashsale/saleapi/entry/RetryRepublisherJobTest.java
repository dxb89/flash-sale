package lab.flashsale.saleapi.entry;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import lab.flashsale.saleapi.adapter.KafkaEventSink;
import lab.flashsale.saleapi.adapter.RedisRetryList;
import lab.flashsale.saleapi.service.EventDelivery;
import lab.flashsale.saleapi.support.MutableClock;
import lab.flashsale.saleapi.support.TestKafka;
import lab.flashsale.saleapi.support.TestRedis;
import org.junit.jupiter.api.Test;

class RetryRepublisherJobTest {

  @Test
  void eachPassExportsWhenItLastCompleted() {
    var clock = new MutableClock(Instant.parse("2026-11-26T10:00:00.500Z"));
    var meters = new SimpleMeterRegistry();
    var redis = TestRedis.newTemplate();
    var events = new EventDelivery(new KafkaEventSink(TestKafka.newTemplate()), new RedisRetryList(redis), meters);
    var job = new RetryRepublisherJob(events, clock, meters);

    job.republish();

    assertThat(meters.get(RetryRepublisherJob.LAST_COMPLETED).gauge().value())
        .isEqualTo(clock.instant().toEpochMilli() / 1000.0);
  }
}
