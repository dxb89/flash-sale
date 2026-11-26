package lab.flashsale.waitingroom.support;

import lab.flashsale.common.redis.LuaScripts;
import lab.flashsale.waitingroom.adapter.RedisQueueStore;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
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

  /** A store with the same scripts {@code WaitingRoomConfig} loads. */
  public static RedisQueueStore queueStore(StringRedisTemplate redis) {
    return new RedisQueueStore(redis,
        LuaScripts.load(new ClassPathResource("lua/join.lua"), Long.class),
        LuaScripts.load(new ClassPathResource("lua/admit.lua"), Long.class));
  }

  public static void flush(StringRedisTemplate redis) {
    redis.execute((org.springframework.data.redis.core.RedisCallback<Void>) connection -> {
      connection.serverCommands().flushAll();
      return null;
    });
  }
}
