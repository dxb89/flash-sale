package lab.flashsale.waitingroom.adapter;

import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.waitingroom.port.QueueStore;
import lab.flashsale.waitingroom.domain.QueueLevels;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Queue state in Redis; every write is one Lua script, so concurrent instances cannot interleave. */
public final class RedisQueueStore implements QueueStore {

  private final StringRedisTemplate redis;
  private final RedisScript<Long> join;
  private final RedisScript<Long> admit;

  /** {@code join} and {@code admit} are {@code lua/join.lua} and {@code lua/admit.lua}. */
  public RedisQueueStore(StringRedisTemplate redis, RedisScript<Long> join, RedisScript<Long> admit) {
    this.redis = redis;
    this.join = join;
    this.admit = admit;
  }

  @Override
  public long join(String userId) {
    return redis.execute(join, List.of(RedisKeys.QUEUE_SEQ, RedisKeys.QUEUE_USERS), userId);
  }

  @Override
  public OptionalLong position(String userId) {
    String position = redis.<String, String>opsForHash().get(RedisKeys.QUEUE_USERS, userId);
    return position == null ? OptionalLong.empty() : OptionalLong.of(Long.parseLong(position));
  }

  @Override
  public long admitted() {
    String cursor = redis.opsForValue().get(RedisKeys.ADMITTED);
    return cursor == null ? 0 : Long.parseLong(cursor);
  }

  @Override
  public QueueLevels levels() {
    List<String> values = redis.opsForValue().multiGet(List.of(RedisKeys.QUEUE_SEQ, RedisKeys.ADMITTED));
    return new QueueLevels(parse(values, 0), parse(values, 1));
  }

  private static long parse(List<String> values, int index) {
    String value = values == null ? null : values.get(index);
    return value == null ? 0 : Long.parseLong(value);
  }

  @Override
  public OptionalLong tryAdmitStep(Duration tick, long step) {
    long cursor = redis.execute(admit, List.of(RedisKeys.ADMIT_TICK, RedisKeys.ADMITTED, RedisKeys.QUEUE_SEQ),
        Long.toString(tick.toMillis()), Long.toString(step));
    return cursor < 0 ? OptionalLong.empty() : OptionalLong.of(cursor);
  }
}
