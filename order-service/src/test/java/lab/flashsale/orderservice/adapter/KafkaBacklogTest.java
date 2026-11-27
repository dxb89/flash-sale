package lab.flashsale.orderservice.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lab.flashsale.orderservice.support.TestKafka;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

class KafkaBacklogTest {

  private final String topic = "backlog-" + UUID.randomUUID();
  private final String group = "group-" + UUID.randomUUID();
  private final AdminClient admin = AdminClient.create(
      Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, TestKafka.CONTAINER.getBootstrapServers()));
  private final KafkaBacklog backlog = new KafkaBacklog(admin, group, topic, Duration.ofSeconds(5));

  @AfterEach
  void close() {
    backlog.close();
  }

  @Test
  void theBacklogIsWhatTheGroupHasNotCommittedAcrossPartitions() throws Exception {
    admin.createTopics(List.of(new NewTopic(topic, 2, (short) 1))).all().get();
    KafkaTemplate<String, String> kafka = TestKafka.newTemplate();
    for (int i = 0; i < 5; i++) {
      kafka.send(topic, 0, "k", "v" + i).get();
    }
    for (int i = 0; i < 3; i++) {
      kafka.send(topic, 1, "k", "v" + i).get();
    }

    assertThat(backlog.events()).isEqualTo(8); // the group never committed: everything from the start waits

    commit(new TopicPartition(topic, 0), 4);
    assertThat(backlog.events()).isEqualTo(4); // 1 left on partition 0, 3 on partition 1

    commit(new TopicPartition(topic, 1), 3);
    commit(new TopicPartition(topic, 0), 5);
    assertThat(backlog.events()).isZero();
  }

  @Test
  void aPartitionTheGroupNeverCommittedCountsFromItsEarliestOffsetNotFromZero() {
    TopicPartition kept = new TopicPartition(topic, 0);
    TopicPartition trimmed = new TopicPartition(topic, 1); // retention deleted its first 40 events

    long backlog = KafkaBacklog.backlog(Set.of(kept, trimmed), Map.of(kept, new OffsetAndMetadata(7)),
        Map.of(kept, 10L, trimmed, 50L), Map.of(kept, 0L, trimmed, 40L));

    assertThat(backlog).isEqualTo(3 + 10);
  }

  @Test
  void anUnreachableBrokerReadsNotANumberRatherThanZero() {
    AdminClient unreachable = AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:1",
        AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 1000, AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 500));
    try (var down = new KafkaBacklog(unreachable, group, topic, Duration.ofMillis(500))) {
      assertThat(down.eventsOrNaN()).isNaN();
    }
  }

  private void commit(TopicPartition partition, long offset) {
    try (var consumer = new KafkaConsumer<String, String>(Map.of(
        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, TestKafka.CONTAINER.getBootstrapServers(),
        ConsumerConfig.GROUP_ID_CONFIG, group,
        ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
        ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
      consumer.commitSync(Map.of(partition, new OffsetAndMetadata(offset)));
    }
  }
}
