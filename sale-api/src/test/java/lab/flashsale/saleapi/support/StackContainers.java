package lab.flashsale.saleapi.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

/**
 * A Redis and a Kafka of their own for Spring Boot tests: their contexts stay cached with the retry job running, and
 * it must not pop events from tests that drive {@link TestRedis} directly.
 */
@TestConfiguration(proxyBeanMethods = false)
public class StackContainers {

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redis() {
    return new GenericContainer<>("redis:7.4.12").withExposedPorts(6379).withStartupAttempts(3);
  }

  @Bean
  @ServiceConnection
  KafkaContainer kafka() {
    return new KafkaContainer("apache/kafka:3.9.2").withStartupAttempts(3);
  }
}
