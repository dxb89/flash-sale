package lab.flashsale.saleapi.adapter;

import java.util.Optional;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.event.EventCodec;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.saleapi.port.RetryList;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The Redis list sale:retry: pushed on the left, popped on the right, so the oldest goes first. */
public final class RedisRetryList implements RetryList {

  private final StringRedisTemplate redis;

  public RedisRetryList(StringRedisTemplate redis) {
    this.redis = redis;
  }

  @Override
  public void push(SaleEvent event) {
    redis.opsForList().leftPush(RedisKeys.RETRY, EventCodec.encode(event));
  }

  @Override
  public Optional<SaleEvent> pop() {
    return Optional.ofNullable(redis.opsForList().rightPop(RedisKeys.RETRY)).map(EventCodec::decode);
  }
}
