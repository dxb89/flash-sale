package lab.flashsale.saleapi.support;

import java.time.Duration;
import java.util.List;
import lab.flashsale.common.redis.LuaScripts;
import lab.flashsale.saleapi.adapter.RedisStockGate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

/** One real Redis for the whole test run (the image the stack runs), started on first use. */
public final class TestRedis {

  public static final GenericContainer<?> CONTAINER =
      new GenericContainer<>("redis:7.4.12").withExposedPorts(6379).withStartupAttempts(3);

  static {
    CONTAINER.start();
  }

  private TestRedis() {}

  /** A fresh connection: each one stands in for a separate service instance. */
  public static StringRedisTemplate newTemplate() {
    var factory = new LettuceConnectionFactory(
        new RedisStandaloneConfiguration(CONTAINER.getHost(), CONTAINER.getMappedPort(6379)));
    factory.afterPropertiesSet();
    factory.start();
    return new StringRedisTemplate(factory);
  }

  /** A connection to a port where nothing listens: every command fails within a second. */
  public static StringRedisTemplate unreachableTemplate() {
    var client = LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(500)).build();
    var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", 1), client);
    factory.afterPropertiesSet();
    factory.start();
    return new StringRedisTemplate(factory);
  }

  /** A gate with the same script {@code SaleConfig} loads. */
  public static RedisStockGate stockGate(StringRedisTemplate redis) {
    return new RedisStockGate(redis, LuaScripts.load(new ClassPathResource("lua/reserve.lua"), List.class));
  }

  public static void flush(StringRedisTemplate redis) {
    redis.execute((RedisCallback<Void>) connection -> {
      connection.serverCommands().flushAll();
      return null;
    });
  }
}
