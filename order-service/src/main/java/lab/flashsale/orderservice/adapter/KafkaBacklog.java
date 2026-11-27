package lab.flashsale.orderservice.adapter;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How many events a consumer group has yet to commit on a topic, from the broker: each partition's newest offset less
 * the group's committed one (its earliest offset where the group never committed). Unlike the consumer's own lag
 * metric, it keeps counting while the consumer is stuck retrying one event, as it is with Postgres down.
 */
public final class KafkaBacklog implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(KafkaBacklog.class);

  private final AdminClient admin;
  private final String group;
  private final String topic;
  private final Duration timeout;

  public KafkaBacklog(AdminClient admin, String group, String topic, Duration timeout) {
    this.admin = admin;
    this.group = group;
    this.topic = topic;
    this.timeout = timeout;
  }

  /** The events not yet committed by the group, summed over the topic's partitions. */
  public long events() throws InterruptedException, ExecutionException, TimeoutException {
    Set<TopicPartition> partitions = admin.describeTopics(List.of(topic)).allTopicNames()
        .get(timeout.toMillis(), TimeUnit.MILLISECONDS).get(topic).partitions().stream()
        .map(p -> new TopicPartition(topic, p.partition())).collect(Collectors.toSet());
    Map<TopicPartition, OffsetAndMetadata> committed = admin.listConsumerGroupOffsets(group)
        .partitionsToOffsetAndMetadata().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    return backlog(partitions, committed, offsets(partitions, OffsetSpec.latest()),
        offsets(partitions, OffsetSpec.earliest()));
  }

  /**
   * Each partition's newest offset less where the group would read next: its committed offset, or the earliest one
   * where it never committed (it starts from the beginning, auto-offset-reset earliest).
   */
  static long backlog(Set<TopicPartition> partitions, Map<TopicPartition, OffsetAndMetadata> committed,
      Map<TopicPartition, Long> latest, Map<TopicPartition, Long> earliest) {
    long backlog = 0;
    for (TopicPartition partition : partitions) {
      OffsetAndMetadata done = committed.get(partition);
      backlog += latest.get(partition) - (done == null ? earliest.get(partition) : done.offset());
    }
    return backlog;
  }

  /** {@link #events()} for a gauge: NaN when the broker can't say, never a number that looks like no backlog. */
  public double eventsOrNaN() {
    try {
      return events();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Double.NaN;
    } catch (ExecutionException | TimeoutException | RuntimeException e) {
      LOG.warn("consumer backlog unavailable for the metrics: {}", e.toString());
      return Double.NaN;
    }
  }

  private Map<TopicPartition, Long> offsets(Set<TopicPartition> partitions, OffsetSpec spec)
      throws InterruptedException, ExecutionException, TimeoutException {
    Map<TopicPartition, ListOffsetsResultInfo> result = admin.listOffsets(
        partitions.stream().collect(Collectors.toMap(Function.identity(), p -> spec)))
        .all().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    return result.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().offset()));
  }

  @Override
  public void close() {
    admin.close(timeout);
  }
}
