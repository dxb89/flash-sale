package lab.flashsale.orderservice.adapter;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.RedisKeys.HoldMember;
import lab.flashsale.orderservice.domain.ActiveHold;
import lab.flashsale.orderservice.domain.ConfirmResult;
import lab.flashsale.orderservice.domain.ExpiredHold;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.domain.StockSnapshot;
import lab.flashsale.orderservice.port.HoldStore;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;

/** Holds and payments in Redis; stock changes only inside the release script. */
public final class RedisHoldStore implements HoldStore {

  private final StringRedisTemplate redis;
  private final RedisScript<Long> release;
  private final RedisScript<Long> payConfirm;
  @SuppressWarnings("rawtypes") // CLAUDE.md, Rulings: a script returning a list
  private final RedisScript<List> snapshot;

  /** The scripts are {@code lua/release.lua}, {@code lua/pay_confirm.lua} and {@code lua/snapshot.lua}. */
  @SuppressWarnings("rawtypes")
  public RedisHoldStore(StringRedisTemplate redis, RedisScript<Long> release, RedisScript<Long> payConfirm,
      RedisScript<List> snapshot) {
    this.redis = redis;
    this.release = release;
    this.payConfirm = payConfirm;
    this.snapshot = snapshot;
  }

  @Override
  public Optional<UUID> paidReservation(String userId) {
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
  public ConfirmResult confirmPaid(String userId, UUID reservationId) {
    Long result = redis.execute(payConfirm,
        List.of(RedisKeys.hold(userId), RedisKeys.HOLDS, RedisKeys.paid(userId), RedisKeys.PAID_COUNT),
        reservationId.toString(), userId);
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
  public List<ActiveHold> activeHolds() {
    Set<ZSetOperations.TypedTuple<String>> members = redis.opsForZSet().rangeWithScores(RedisKeys.HOLDS, 0, -1);
    List<ActiveHold> holds = new ArrayList<>();
    if (members != null) {
      for (ZSetOperations.TypedTuple<String> member : members) {
        HoldMember hold = HoldMember.parse(member.getValue());
        holds.add(new ActiveHold(hold.userId(), UUID.fromString(hold.reservationId()),
            Instant.ofEpochMilli(member.getScore().longValue())));
      }
    }
    return holds;
  }

  @Override
  public Map<String, UUID> paidReservations() {
    Map<String, UUID> paid = new HashMap<>();
    String prefix = RedisKeys.paid("");
    try (Cursor<String> keys = redis.scan(ScanOptions.scanOptions().match(prefix + "*").count(1_000).build())) {
      keys.forEachRemaining(key -> {
        String reservationId = redis.opsForValue().get(key);
        if (reservationId != null) {
          paid.put(key.substring(prefix.length()), UUID.fromString(reservationId));
        }
      });
    }
    return paid;
  }

  @Override
  public StockSnapshot snapshot() {
    List<?> values = redis.execute(snapshot, List.of(RedisKeys.STOCK, RedisKeys.HOLDS, RedisKeys.PAID_COUNT));
    if (values == null || values.size() != 3 || !(values.get(0) instanceof Long stock)
        || !(values.get(1) instanceof Long holds) || !(values.get(2) instanceof Long paid)) {
      throw new IllegalStateException("snapshot script returned " + values);
    }
    return new StockSnapshot(stock, holds, paid);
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
