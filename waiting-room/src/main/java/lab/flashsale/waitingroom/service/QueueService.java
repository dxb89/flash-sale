package lab.flashsale.waitingroom.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.waitingroom.domain.QueueLevels;
import lab.flashsale.waitingroom.port.QueueStore;

/** The waiting room: hands out queue positions, admits users in position order, and issues their tokens. */
public final class QueueService {

  /** Each instance caches the admitted cursor this long, so polling doesn't read Redis on every request. */
  static final Duration CURSOR_CACHE = Duration.ofMillis(200);
  /** How often each instance tries an admission step (the admitter's schedule). */
  public static final long ADMIT_ATTEMPT_MS = 250;
  /** One admission step per tick across all instances. With attempts every ADMIT_ATTEMPT_MS, a step runs at most
   * ADMIT_ATTEMPT_MS after the tick lapses: about once a second. Change the two together. */
  static final Duration ADMIT_TICK = Duration.ofMillis(900);

  /** Outlives the longest wait: 10M users at 300 admitted/s is about 9.3 h. A rejoin issues a fresh token. */
  static final Duration QUEUE_TOKEN_TTL = Duration.ofHours(24);

  private final QueueStore store;
  private final TokenSigner signer;
  private final Clock clock;
  private final int admitPerSec;
  private final Duration accessTtl;

  private volatile CachedCursor cursor = new CachedCursor(0, Instant.MIN);

  public QueueService(QueueStore store, TokenSigner signer, Clock clock, int admitPerSec, Duration accessTtl) {
    this.store = store;
    this.signer = signer;
    this.clock = clock;
    this.admitPerSec = admitPerSec;
    this.accessTtl = accessTtl;
  }

  public JoinResult join(UserId userId) {
    long position = store.join(userId.value());
    String token = signer.sign(new Token(TokenType.QUEUE, userId.value(), clock.instant().plus(QUEUE_TOKEN_TTL)));
    return new JoinResult(token, position);
  }

  public QueueStatus status(String queueToken) {
    Instant now = clock.instant();
    Token token = signer.verify(queueToken, TokenType.QUEUE, now).orElseThrow(InvalidTokenException::new);
    long position = store.position(token.subject()).orElseThrow(InvalidTokenException::new);
    long admitted = admittedCursor(now);
    if (position <= admitted) {
      Instant expiresAt = now.plus(accessTtl);
      return new QueueStatus.Admitted(signer.sign(new Token(TokenType.ACCESS, token.subject(), expiresAt)), expiresAt);
    }
    return QueueStatus.Waiting.of(position, admitted, admitPerSec);
  }

  /** Passes for a valid access token; throws {@link InvalidTokenException} otherwise. */
  public void verifyAccess(String accessToken) {
    signer.verify(accessToken, TokenType.ACCESS, clock.instant()).orElseThrow(InvalidTokenException::new);
  }

  /** How many are waiting and how far admission has got, for the metrics. */
  public QueueLevels levels() {
    return store.levels();
  }

  /** One admission step, if no other instance ran one this tick. */
  public void admitStep() {
    store.tryAdmitStep(ADMIT_TICK, admitPerSec);
  }

  private long admittedCursor(Instant now) {
    CachedCursor cached = cursor;
    if (now.isBefore(cached.fetchedAt().plus(CURSOR_CACHE))) {
      return cached.value();
    }
    long fresh = store.admitted();
    cursor = new CachedCursor(fresh, now);
    return fresh;
  }

  private record CachedCursor(long value, Instant fetchedAt) {}
}
