package lab.flashsale.waitingroom.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.LongStream;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.waitingroom.support.TestRedis;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisQueueStoreTest {

  private static final Duration TICK = Duration.ofSeconds(10);
  private static final int INSTANCES = 8;

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final RedisQueueStore store = TestRedis.queueStore(redis);

  @BeforeEach
  void emptyRedis() {
    TestRedis.flush(redis);
  }

  @Test
  void concurrentJoinsGetUniqueConsecutivePositions() throws Exception {
    List<Long> positions = runConcurrently(2_000, i -> () -> store.join("user-" + i));

    assertThat(positions).doesNotHaveDuplicates()
        .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, 2_000).boxed().toList());
  }

  @Test
  void aRejoinKeepsItsPosition() throws Exception {
    store.join("first");
    long position = store.join("user-1");

    List<Long> rejoins = runConcurrently(200, i -> () -> store.join("user-1"));

    assertThat(rejoins).containsOnly(position);
    assertThat(store.position("user-1")).hasValue(position);
    assertThat(redis.opsForValue().get(RedisKeys.QUEUE_SEQ)).isEqualTo("2");
  }

  @Test
  void aUserWhoNeverJoinedHasNoPosition() {
    assertThat(store.position("nobody")).isEmpty();
  }

  @Test
  void instancesRacingForATickAdvanceTheCursorOnceByAtMostTheStep() throws Exception {
    joinUsers(5_000);
    List<RedisQueueStore> instances = new ArrayList<>();
    for (int i = 0; i < INSTANCES; i++) {
      instances.add(TestRedis.queueStore(TestRedis.newTemplate()));
    }

    long before = 0;
    for (int round = 0; round < 15; round++) {
      List<OptionalLong> results = runConcurrently(INSTANCES, i -> () -> instances.get(i).tryAdmitStep(TICK, 300));

      assertThat(results.stream().filter(OptionalLong::isPresent)).hasSize(1);
      long after = store.admitted();
      assertThat(after - before).isEqualTo(Math.min(300, 5_000 - before));
      before = after;
      redis.delete(RedisKeys.ADMIT_TICK); // the tick expiring, without waiting for it
    }
    assertThat(store.admitted()).isEqualTo(4_500);
  }

  @Test
  void theCursorStopsAtTheLastPositionHandedOut() {
    joinUsers(100);

    assertThat(store.tryAdmitStep(TICK, 300)).hasValue(100);
    redis.delete(RedisKeys.ADMIT_TICK);
    assertThat(store.tryAdmitStep(TICK, 300)).hasValue(100);
  }

  @Test
  void aStepWithinTheTickDoesNothing() {
    joinUsers(1_000);

    assertThat(store.tryAdmitStep(TICK, 300)).hasValue(300);
    assertThat(store.tryAdmitStep(TICK, 300)).isEmpty();
    assertThat(store.admitted()).isEqualTo(300);
  }

  @Test
  void theNextStepRunsOnceTheTickExpires() throws Exception {
    joinUsers(1_000);
    Duration shortTick = Duration.ofMillis(50);

    assertThat(store.tryAdmitStep(shortTick, 300)).hasValue(300);
    Thread.sleep(100);
    assertThat(store.tryAdmitStep(shortTick, 300)).hasValue(600);
  }

  private void joinUsers(int count) {
    for (int i = 0; i < count; i++) {
      store.join("user-" + i);
    }
  }

  private static <T> List<T> runConcurrently(int tasks, java.util.function.IntFunction<Callable<T>> task)
      throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<T>> futures = new ArrayList<>();
      for (int i = 0; i < tasks; i++) {
        Callable<T> call = task.apply(i);
        futures.add(executor.submit(() -> {
          start.await();
          return call.call();
        }));
      }
      start.countDown();
      List<T> results = new ArrayList<>();
      for (Future<T> future : futures) {
        results.add(future.get());
      }
      return results;
    }
  }
}
