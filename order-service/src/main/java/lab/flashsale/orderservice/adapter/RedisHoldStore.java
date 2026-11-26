package lab.flashsale.orderservice.adapter;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.RedisKeys.HoldMember;
import lab.flashsale.orderservice.domain.ConfirmResult;
import lab.flashsale.orderservice.domain.ExpiredHold;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.port.HoldStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Holds and payments in Redis; stock changes only inside the release script. */
public final class RedisHoldStore implements HoldStore {

  private final StringRedisTemplate redis;
  private final RedisScript<Long> release;
  private final RedisScript<Long> payConfirm;

  /** {@code release} and {@code payConfirm} are {@code lua/release.lua} and {@code lua/pay_confirm.lua}. */
  public RedisHoldStore(StringRedisTemplate redis, RedisScript<Long> release, RedisScript<Long> payConfirm) {
    this.redis = redis;
    this.release = release;
    this.payConfirm = payConfirm;
  }

  @Override
  public Optional<UUID> paidOrder(String userId) {
    return Optional.ofNullable(redis.opsForValue().get(RedisKeys.paid(userId))).map(UUID::fromString);
  }

  @Override
  public Optional<Hold> hold(String userId) {
    String reservationId = redis.opsForValue().get(RedisKeys.hold(userId));
    if (reservationId == null) {
      return Optional.empty();
    }
    Double expiresAtMs = redis.opsForZSet().score(RedisKeys.HOLDS, new HoldMember(reservationId, userId).toString());
    return Optional.ofNullable(expiresAtMs)
        .map(ms -> new Hold(UUID.fromString(reservationId), Instant.ofEpochMilli(ms.longValue())));
  }

  @Override
  public ConfirmResult confirmPaid(String userId, UUID reservationId, UUID orderId) {
    Long result = redis.execute(payConfirm,
        List.of(RedisKeys.hold(userId), RedisKeys.HOLDS, RedisKeys.paid(userId)),
        reservationId.toString(), userId, orderId.toString());
    return switch (result == null ? -1 : result.intValue()) {
      case 2 -> ConfirmResult.ALREADY_PAID;
      case 1 -> ConfirmResult.PAID;
      case 0 -> ConfirmResult.HOLD_GONE;
      default -> throw new IllegalStateException("pay-confirm script returned " + result);
    };
  }

  @Override
  public void recordFailure(String userId, UUID reservationId, Duration ttl) {
    redis.opsForValue().set(RedisKeys.paymentFailed(userId), reservationId.toString(), ttl);
  }

  @Override
  public boolean paymentFailed(String userId) {
    return Boolean.TRUE.equals(redis.hasKey(RedisKeys.paymentFailed(userId)));
  }

  @Override
  public boolean release(String userId, UUID reservationId) {
    Long result = redis.execute(release, List.of(RedisKeys.STOCK, RedisKeys.hold(userId), RedisKeys.HOLDS),
        reservationId.toString(), userId);
    return result != null && result == 1;
  }

  @Override
  public List<ExpiredHold> expired(Instant now, int limit) {
    Set<String> members = redis.opsForZSet().rangeByScore(RedisKeys.HOLDS, Double.NEGATIVE_INFINITY,
        now.toEpochMilli(), 0, limit);
    List<ExpiredHold> expired = new ArrayList<>();
    if (members != null) {
      for (String member : members) {
        HoldMember hold = HoldMember.parse(member);
        expired.add(new ExpiredHold(hold.userId(), UUID.fromString(hold.reservationId())));
      }
    }
    return expired;
  }
}
