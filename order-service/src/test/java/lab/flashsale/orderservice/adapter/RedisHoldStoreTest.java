package lab.flashsale.orderservice.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.orderservice.domain.ConfirmResult;
import lab.flashsale.orderservice.domain.ExpiredHold;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.domain.StockSnapshot;
import lab.flashsale.orderservice.support.TestRedis;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisHoldStoreTest {

  private static final int SALE_STOCK = 10;
  private static final Instant NOW = Instant.now();
  private static final Instant EXPIRES = NOW.plus(Duration.ofMinutes(10));

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final RedisHoldStore store = TestRedis.holdStore(redis);
  private final UUID id = UUID.randomUUID();
  private final Hold hold = new Hold(id, EXPIRES);

  @BeforeEach
  void freshSale() {
    TestRedis.flush(redis);
    redis.opsForValue().set(RedisKeys.STOCK, Integer.toString(SALE_STOCK));
  }

  @AfterEach
  void stockInvariantHolds() {
    assertThat(TestRedis.stockPlusHoldsPlusPaid(redis)).isEqualTo(SALE_STOCK);
  }

  @Test
  void theUsersHoldIsReadWithItsExpiry() {
    TestRedis.reserve(redis, "user-1", id, NOW, EXPIRES);

    assertThat(store.hold("user-1")).contains(new Hold(id, Instant.ofEpochMilli(EXPIRES.toEpochMilli())));
    assertThat(store.hold("user-2")).isEmpty();
  }

  @Test
  void aReleaseReturnsTheUnitExactlyOnce() {
    TestRedis.reserve(redis, "user-1", id, NOW, EXPIRES);

    assertThat(store.release("user-1", id)).isTrue();
    assertThat(store.release("user-1", id)).isFalse();

    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("10");
    assertThat(redis.hasKey(RedisKeys.hold("user-1"))).isFalse();
  }

  @Test
  void aHoldWhoseKeyAlreadyExpiredIsStillReleasedOnce() {
    TestRedis.reserve(redis, "user-1", id, NOW, EXPIRES);
    redis.delete(RedisKeys.hold("user-1")); // the key's TTL ran out before the sweeper came

    assertThat(store.release("user-1", id)).isTrue();
    assertThat(store.release("user-1", id)).isFalse();
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("10");
  }

  /**
   * The hold key expired by TTL, and the user reserved again before the sweeper released the old member. Releasing
   * the old hold must return its unit and leave the new hold alone.
   */
  @Test
  void releasingAnOldHoldReturnsItsUnitWhenTheUserAlreadyHoldsANewOne() {
    TestRedis.reserve(redis, "user-1", id, NOW, EXPIRES);
    redis.delete(RedisKeys.hold("user-1"));
    UUID newer = UUID.randomUUID();
    TestRedis.reserve(redis, "user-1", newer, NOW, EXPIRES);

    assertThat(store.release("user-1", id)).isTrue();

    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("9");
    assertThat(redis.opsForValue().get(RedisKeys.hold("user-1"))).isEqualTo(newer.toString());
  }

  @Test
  void payingMarksTheHoldPaidOnceWithoutTouchingStock() {
    TestRedis.reserve(redis, "user-1", id, NOW, EXPIRES);

    assertThat(store.confirmPaid("user-1", id)).isEqualTo(ConfirmResult.PAID);
    assertThat(store.confirmPaid("user-1", id)).isEqualTo(ConfirmResult.ALREADY_PAID);

    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("9");
    assertThat(store.paidReservation("user-1")).contains(id);
    assertThat(store.hold("user-1")).isEmpty();
    assertThat(redis.opsForZSet().size(RedisKeys.HOLDS)).isZero();
  }

  @Test
  void aPaymentIsCountedOnceAndTheSnapshotReadsStockHoldsAndPaidTogether() {
    TestRedis.reserve(redis, "user-1", id, NOW, EXPIRES);
    TestRedis.reserve(redis, "user-2", UUID.randomUUID(), NOW, EXPIRES);

    store.confirmPaid("user-1", id);
    store.confirmPaid("user-1", id); // a repeat counts nothing

    assertThat(redis.opsForValue().get(RedisKeys.PAID_COUNT)).isEqualTo("1");
    assertThat(store.snapshot()).isEqualTo(new StockSnapshot(8, 1, 1));
  }

  @Test
  void aReleaseAfterPaymentChangesNothing() {
    TestRedis.reserve(redis, "user-1", id, NOW, EXPIRES);
    store.confirmPaid("user-1", id);

    assertThat(store.release("user-1", id)).isFalse();
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("9");
  }

  @Test
  void aPaymentAfterReleaseFindsTheHoldGone() {
    TestRedis.reserve(redis, "user-1", id, NOW, EXPIRES);
    store.release("user-1", id);

    assertThat(store.confirmPaid("user-1", id)).isEqualTo(ConfirmResult.HOLD_GONE);
    assertThat(store.paidReservation("user-1")).isEmpty();
  }

  @Test
  void expiredListsOnlyHoldsPastTheirExpiryOldestFirst() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    TestRedis.reserve(redis, "user-1", first, NOW.minusSeconds(20), NOW.minusSeconds(10));
    TestRedis.reserve(redis, "user-2", second, NOW.minusSeconds(20), NOW.minusSeconds(5));
    TestRedis.reserve(redis, "user-3", id, NOW, EXPIRES);

    assertThat(store.expired(NOW, 10))
        .containsExactly(new ExpiredHold("user-1", first), new ExpiredHold("user-2", second));
    assertThat(store.expired(NOW, 1)).containsExactly(new ExpiredHold("user-1", first));
  }
}
