package lab.flashsale.orderservice.support;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.redis.LuaScripts;
import lab.flashsale.orderservice.adapter.RedisHoldStore;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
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

  /** A store with the same scripts {@code OrderConfig} loads. */
  public static RedisHoldStore holdStore(StringRedisTemplate redis) {
    return new RedisHoldStore(redis, LuaScripts.load(new ClassPathResource("lua/release.lua"), Long.class),
        LuaScripts.load(new ClassPathResource("lua/pay_confirm.lua"), Long.class),
        LuaScripts.load(new ClassPathResource("lua/snapshot.lua"), List.class));
  }

  /**
   * What sale-api's reserve script leaves behind for a new hold: one unit out of stock, the hold key with its TTL,
   * and the sale:holds member. Tests here start from it; the reserve script itself is sale-api's to test.
   */
  public static void reserve(StringRedisTemplate redis, String userId, UUID reservationId, Instant now,
      Instant expiresAt) {
    redis.opsForValue().decrement(RedisKeys.STOCK);
    long ttlMs = expiresAt.toEpochMilli() - now.toEpochMilli();
    if (ttlMs > 0) {
      redis.opsForValue().set(RedisKeys.hold(userId), reservationId.toString(), Duration.ofMillis(ttlMs));
    }
    redis.opsForZSet().add(RedisKeys.HOLDS, reservationId + ":" + userId, expiresAt.toEpochMilli());
  }

  /** CLAUDE.md, Invariant 1: stock + active holds + paid = the sale stock. */
  public static long stockPlusHoldsPlusPaid(StringRedisTemplate redis) {
    long stock = Long.parseLong(redis.opsForValue().get(RedisKeys.STOCK));
    long holds = redis.opsForZSet().size(RedisKeys.HOLDS);
    long paid = redis.keys(RedisKeys.paid("") + "*").size(); // the per-user keys, independent of the paid counter
    return stock + holds + paid;
  }

  public static void flush(StringRedisTemplate redis) {
    redis.execute((RedisCallback<Void>) connection -> {
      connection.serverCommands().flushAll();
      return null;
    });
  }
}
