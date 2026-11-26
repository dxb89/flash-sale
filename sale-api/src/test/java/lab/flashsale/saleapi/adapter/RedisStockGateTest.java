package lab.flashsale.saleapi.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.saleapi.domain.Hold;
import lab.flashsale.saleapi.port.ReserveOutcome;
import lab.flashsale.saleapi.support.TestRedis;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisStockGateTest {

  private static final Duration TTL = Duration.ofMinutes(10);
  private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final RedisStockGate gate = TestRedis.stockGate(redis);

  @BeforeEach
  void cleanRedis() {
    TestRedis.flush(redis);
  }

  @Test
  void aReserveTakesOneUnitAndRecordsTheHold() {
    gate.initStock(5);
    UUID id = UUID.randomUUID();

    ReserveOutcome outcome = gate.reserve("user-1", "key-1", id, TTL, NOW);

    Hold hold = new Hold(id, NOW.plus(TTL));
    assertThat(outcome).isEqualTo(new ReserveOutcome.Reserved(hold));
    assertThat(gate.stock()).isEqualTo(4);
    assertThat(redis.opsForValue().get(RedisKeys.hold("user-1"))).isEqualTo(id.toString());
    assertThat(redis.getExpire(RedisKeys.hold("user-1"))).isBetween(590L, 600L);
    assertThat(redis.opsForZSet().score(RedisKeys.HOLDS, id + ":user-1")).isEqualTo(NOW.plus(TTL).toEpochMilli());
    assertThat(redis.getExpire(RedisKeys.idempotency("user-1", "key-1"))).isBetween(590L, 600L);
  }

  @Test
  void aRetryWithTheSameKeyReplaysTheOriginalHoldAndTakesNothing() {
    gate.initStock(5);
    UUID id = UUID.randomUUID();
    gate.reserve("user-1", "key-1", id, TTL, NOW);

    ReserveOutcome retry = gate.reserve("user-1", "key-1", UUID.randomUUID(), TTL, NOW.plusSeconds(3));

    assertThat(retry).isEqualTo(new ReserveOutcome.Replayed(new Hold(id, NOW.plus(TTL))));
    assertThat(gate.stock()).isEqualTo(4);
  }

  @Test
  void priorClaimAnswersAsTheScriptWouldWithoutTouchingStock() {
    gate.initStock(5);
    UUID id = UUID.randomUUID();
    Hold hold = new Hold(id, NOW.plus(TTL));
    gate.reserve("user-1", "key-1", id, TTL, NOW);
    redis.opsForValue().set(RedisKeys.paid("user-3"), "1");

    assertThat(gate.priorClaim("user-1", "key-1")).contains(new ReserveOutcome.Replayed(hold));
    assertThat(gate.priorClaim("user-1", "key-2")).contains(new ReserveOutcome.AlreadyHolds(Optional.of(hold)));
    assertThat(gate.priorClaim("user-3", "key-1")).contains(new ReserveOutcome.AlreadyPaid());
    assertThat(gate.priorClaim("user-2", "key-1")).isEmpty();
    assertThat(gate.stock()).isEqualTo(4);

    redis.opsForZSet().remove(RedisKeys.HOLDS, id + ":user-1"); // payment or release has taken the member
    assertThat(gate.priorClaim("user-1", "key-2")).contains(new ReserveOutcome.AlreadyHolds(Optional.empty()));
  }

  @Test
  void aSecondReserveWithAnotherKeyReturnsTheExistingHold() {
    gate.initStock(5);
    UUID id = UUID.randomUUID();
    gate.reserve("user-1", "key-1", id, TTL, NOW);

    ReserveOutcome second = gate.reserve("user-1", "key-2", UUID.randomUUID(), TTL, NOW);

    assertThat(second).isEqualTo(new ReserveOutcome.AlreadyHolds(Optional.of(new Hold(id, NOW.plus(TTL)))));
    assertThat(gate.stock()).isEqualTo(4);
  }

  @Test
  void aHoldBeingRemovedIsReportedWithoutItsExpiry() {
    gate.initStock(5);
    UUID id = UUID.randomUUID();
    gate.reserve("user-1", "key-1", id, TTL, NOW);
    redis.opsForZSet().remove(RedisKeys.HOLDS, id + ":user-1"); // payment or release has taken the member

    assertThat(gate.reserve("user-1", "key-2", UUID.randomUUID(), TTL, NOW))
        .isEqualTo(new ReserveOutcome.AlreadyHolds(Optional.empty()));
  }

  @Test
  void aUserWhoPaidCannotReserveAgain() {
    gate.initStock(5);
    redis.opsForValue().set(RedisKeys.paid("user-1"), "1");

    assertThat(gate.reserve("user-1", "key-1", UUID.randomUUID(), TTL, NOW))
        .isEqualTo(new ReserveOutcome.AlreadyPaid());
    assertThat(gate.stock()).isEqualTo(5);
  }

  @Test
  void withNoStockLeftAReserveIsSoldOutAndStockStaysAtZero() {
    gate.initStock(1);
    gate.reserve("user-1", "key-1", UUID.randomUUID(), TTL, NOW);

    assertThat(gate.reserve("user-2", "key-1", UUID.randomUUID(), TTL, NOW))
        .isEqualTo(new ReserveOutcome.SoldOut());
    assertThat(gate.stock()).isZero();
  }

  @Test
  void initStockSetsTheStockOnlyIfNoSaleSetItAlready() {
    assertThat(gate.initStock(100)).isTrue();
    gate.reserve("user-1", "key-1", UUID.randomUUID(), TTL, NOW);

    assertThat(gate.initStock(100)).isFalse();
    assertThat(gate.stock()).isEqualTo(99);
  }
}
