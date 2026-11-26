package lab.flashsale.saleapi.adapter;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.RedisKeys.HoldMember;
import lab.flashsale.saleapi.domain.Hold;
import lab.flashsale.saleapi.port.ReserveOutcome;
import lab.flashsale.saleapi.port.StockGate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** The stock gate in Redis: every stock decision is the reserve Lua script, never Java. */
public final class RedisStockGate implements StockGate {

  private final StringRedisTemplate redis;
  // Spring names a script's result by Class, so a list result can only be the raw List; reserve() checks each element.
  @SuppressWarnings("rawtypes")
  private final RedisScript<List> reserve;

  /** {@code reserve} is {@code lua/reserve.lua}. */
  @SuppressWarnings("rawtypes")
  public RedisStockGate(StringRedisTemplate redis, RedisScript<List> reserve) {
    this.redis = redis;
    this.reserve = reserve;
  }

  @Override
  public boolean initStock(int units) {
    return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(RedisKeys.STOCK, Integer.toString(units)));
  }

  @Override
  public long stock() {
    String stock = redis.opsForValue().get(RedisKeys.STOCK);
    return stock == null ? 0 : Long.parseLong(stock);
  }

  @Override
  public Optional<ReserveOutcome> priorClaim(String userId, String idempotencyKey) {
    String prior = redis.opsForValue().get(RedisKeys.idempotency(userId, idempotencyKey));
    if (prior != null) {
      return Optional.of(new ReserveOutcome.Replayed(parseHold(prior).orElseThrow(() -> unexpected(List.of(prior)))));
    }
    if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.paid(userId)))) {
      return Optional.of(new ReserveOutcome.AlreadyPaid());
    }
    String holdId = redis.opsForValue().get(RedisKeys.hold(userId));
    if (holdId == null) {
      return Optional.empty();
    }
    Double expiresAtMs = redis.opsForZSet().score(RedisKeys.HOLDS, new HoldMember(holdId, userId).toString());
    return Optional.of(new ReserveOutcome.AlreadyHolds(Optional.ofNullable(expiresAtMs)
        .map(ms -> new Hold(UUID.fromString(holdId), Instant.ofEpochMilli(ms.longValue())))));
  }

  @Override
  public ReserveOutcome reserve(String userId, String idempotencyKey, UUID reservationId, Duration ttl, Instant now) {
    List<?> result = redis.execute(reserve,
        List.of(RedisKeys.STOCK, RedisKeys.hold(userId), RedisKeys.HOLDS, RedisKeys.paid(userId),
            RedisKeys.idempotency(userId, idempotencyKey)),
        reservationId.toString(), userId, Long.toString(ttl.toMillis()), Long.toString(now.toEpochMilli()));
    if (result == null || result.isEmpty() || !(result.get(0) instanceof Long code)) {
      throw new IllegalStateException("reserve script returned " + result);
    }
    return switch (code.intValue()) {
      case 2 -> new ReserveOutcome.Replayed(parseHold(body(result)).orElseThrow(() -> unexpected(result)));
      case 1 -> new ReserveOutcome.Reserved(parseHold(body(result)).orElseThrow(() -> unexpected(result)));
      case 0 -> new ReserveOutcome.SoldOut();
      case -1 -> new ReserveOutcome.AlreadyHolds(parseHold(body(result)));
      case -2 -> new ReserveOutcome.AlreadyPaid();
      default -> throw unexpected(result);
    };
  }

  private static String body(List<?> result) {
    if (result.size() < 2 || !(result.get(1) instanceof String body)) {
      throw unexpected(result);
    }
    return body;
  }

  private static IllegalStateException unexpected(List<?> result) {
    return new IllegalStateException("reserve script returned " + result);
  }

  /** {@code reservationId:expiresAtMs}; empty when the expiry part is missing (the hold is being removed). */
  static Optional<Hold> parseHold(String body) {
    int colon = body.indexOf(':');
    String expiresAtMs = body.substring(colon + 1);
    if (expiresAtMs.isEmpty()) {
      return Optional.empty();
    }
    // The expiry of an existing hold comes from ZSCORE, which Redis returns as a decimal string.
    long ms = (long) Double.parseDouble(expiresAtMs);
    return Optional.of(new Hold(UUID.fromString(body.substring(0, colon)), Instant.ofEpochMilli(ms)));
  }
}
