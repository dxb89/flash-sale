package lab.flashsale.orderservice.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * A Redis, a Kafka and a Postgres of their own for Spring Boot tests: their contexts stay cached with the sweeper,
 * consumer and reconciler running, and those must not touch what tests driving the shared containers set up.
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

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgres() {
    return new PostgreSQLContainer("postgres:16.16").withStartupAttempts(3);
  }
}
