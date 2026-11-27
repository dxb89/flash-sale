package lab.flashsale.waitingroom.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.waitingroom.adapter.RedisQueueStore;
import lab.flashsale.waitingroom.domain.QueueLevels;
import lab.flashsale.waitingroom.support.MutableClock;
import lab.flashsale.waitingroom.support.TestRedis;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;

class QueueServiceTest {

  private static final Duration ACCESS_TTL = Duration.ofMinutes(5);

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final RedisQueueStore store = TestRedis.queueStore(redis);
  private final TokenSigner signer =
      new TokenSigner("test-secret-0123456789abcdef-0123".getBytes(StandardCharsets.UTF_8));
  private final MutableClock clock = new MutableClock(Instant.parse("2026-11-26T10:00:00Z"));
  private final QueueService queue = new QueueService(store, signer, clock, 300, ACCESS_TTL);

  @BeforeEach
  void emptyRedis() {
    TestRedis.flush(redis);
  }

  @Test
  void theLevelsShowTheLastPositionTheCursorAndHowManyWait() {
    joinAsLastOf(1_000);
    queue.admitStep();

    QueueLevels levels = queue.levels();

    assertThat(levels).isEqualTo(new QueueLevels(1_000, 300));
    assertThat(levels.waiting()).isEqualTo(700);
  }

  @Test
  void aJoinReturnsThePositionAndAQueueTokenForThatUser() {
    queue.join(new UserId("first"));
    JoinResult result = queue.join(new UserId("user-1"));

    assertThat(result.position()).isEqualTo(2);
    assertThat(signer.verify(result.token(), TokenType.QUEUE, clock.instant()))
        .hasValueSatisfying(token -> assertThat(token.subject()).isEqualTo("user-1"));
  }

  @Test
  void aWaitingUserSeesHowManyAreAheadAndWhenTheyGetIn() {
    String token = joinAsLastOf(1_000);

    assertThat(queue.status(token)).isEqualTo(new QueueStatus.Waiting(999, 4));
  }

  @Test
  void theNextUserInLineSeesNobodyAheadAndGetsInWithTheNextStep() {
    String token = joinAsLastOf(301);
    queue.admitStep();

    assertThat(queue.status(token)).isEqualTo(new QueueStatus.Waiting(0, 1));
  }

  @Test
  void anAdmittedUserGetsAnAccessTokenThatVerifies() {
    String token = joinAsLastOf(10);
    queue.admitStep();

    QueueStatus status = queue.status(token);

    assertThat(status).isInstanceOfSatisfying(QueueStatus.Admitted.class, admitted -> {
      assertThat(admitted.expiresAt()).isEqualTo(clock.instant().plus(ACCESS_TTL));
      assertThatCode(() -> queue.verifyAccess(admitted.accessToken())).doesNotThrowAnyException();
    });
  }

  @Test
  void theAdmittedCursorIsReadAtMostEvery200Milliseconds() {
    String token = joinAsLastOf(10);
    assertThat(queue.status(token)).isInstanceOf(QueueStatus.Waiting.class);
    queue.admitStep();

    clock.advance(Duration.ofMillis(199));
    assertThat(queue.status(token)).isInstanceOf(QueueStatus.Waiting.class);
    clock.advance(Duration.ofMillis(1));
    assertThat(queue.status(token)).isInstanceOf(QueueStatus.Admitted.class);
  }

  @Test
  void anExpiredQueueTokenIsRejected() {
    String token = queue.join(new UserId("user-1")).token();
    clock.advance(QueueService.QUEUE_TOKEN_TTL);

    assertThatThrownBy(() -> queue.status(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void anAccessTokenCannotPollTheQueue() {
    queue.join(new UserId("user-1"));
    String access = signer.sign(new Token(TokenType.ACCESS, "user-1", clock.instant().plus(ACCESS_TTL)));

    assertThatThrownBy(() -> queue.status(access)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void aQueueTokenIsNotAnAccessToken() {
    String queueToken = queue.join(new UserId("user-1")).token();

    assertThatThrownBy(() -> queue.verifyAccess(queueToken)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void anExpiredAccessTokenIsRejected() {
    String access = signer.sign(new Token(TokenType.ACCESS, "user-1", clock.instant().plus(ACCESS_TTL)));
    clock.advance(ACCESS_TTL);

    assertThatThrownBy(() -> queue.verifyAccess(access)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void aForgedTokenIsRejected() {
    TokenSigner attacker = new TokenSigner("attacker-secret-0123456789abcdef-01".getBytes(StandardCharsets.UTF_8));
    queue.join(new UserId("user-1"));
    Instant later = clock.instant().plus(QueueService.QUEUE_TOKEN_TTL);
    String forged = attacker.sign(new Token(TokenType.QUEUE, "user-1", later));

    assertThatThrownBy(() -> queue.status(forged)).isInstanceOf(InvalidTokenException.class);
    String forgedAccess = attacker.sign(new Token(TokenType.ACCESS, "user-1", clock.instant().plus(ACCESS_TTL)));
    assertThatThrownBy(() -> queue.verifyAccess(forgedAccess)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void aValidTokenForAUserTheQueueDoesNotKnowIsRejected() {
    String token = signer.sign(new Token(TokenType.QUEUE, "ghost", clock.instant().plus(QueueService.QUEUE_TOKEN_TTL)));

    assertThatThrownBy(() -> queue.status(token)).isInstanceOf(InvalidTokenException.class);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "has space", "a\nb", "ünïcode", "a/b",
      "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"}) // 65 characters
  void anInvalidUserIdCannotJoin(String userId) {
    assertThatThrownBy(() -> queue.join(new UserId(userId))).isInstanceOf(InvalidUserIdException.class);
    assertThat(redis.hasKey(RedisKeys.QUEUE_SEQ)).isFalse();
  }

  private String joinAsLastOf(int users) {
    for (int i = 1; i < users; i++) {
      queue.join(new UserId("user-" + i));
    }
    return queue.join(new UserId("last")).token();
  }
}
