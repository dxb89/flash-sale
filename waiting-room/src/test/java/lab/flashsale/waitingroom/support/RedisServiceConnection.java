package lab.flashsale.waitingroom.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;

/**
 * A Redis of its own for Spring Boot tests: their contexts stay cached with the admitter job running, and it must
 * not take the tick from tests that drive {@link TestRedis} directly.
 */
@TestConfiguration(proxyBeanMethods = false)
public class RedisServiceConnection {

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redis() {
    return new GenericContainer<>("redis:7.4.12").withExposedPorts(6379).withStartupAttempts(3);
  }
}
