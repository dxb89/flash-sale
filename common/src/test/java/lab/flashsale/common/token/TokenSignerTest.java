package lab.flashsale.common.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TokenSignerTest {

  private static final byte[] SECRET = "test-secret-0123456789abcdef-0123".getBytes(StandardCharsets.UTF_8);
  private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
  private static final Instant LATER = NOW.plusSeconds(300);

  private final TokenSigner signer = new TokenSigner(SECRET);

  @Test
  void aSignedTokenVerifiesToItsClaims() {
    Token token = new Token(TokenType.ACCESS, "user-1", LATER);

    assertThat(signer.verify(signer.sign(token), TokenType.ACCESS, NOW)).contains(token);
  }

  @Test
  void anExpiredTokenIsRejected() {
    String raw = signer.sign(new Token(TokenType.ACCESS, "user-1", NOW));

    assertThat(signer.verify(raw, TokenType.ACCESS, NOW)).isEmpty();
  }

  @Test
  void aQueueTokenIsNotAnAccessToken() {
    String raw = signer.sign(new Token(TokenType.QUEUE, "user-1", LATER));

    assertThat(signer.verify(raw, TokenType.ACCESS, NOW)).isEmpty();
  }

  @Test
  void aTokenSignedWithAnotherSecretIsRejected() {
    TokenSigner other = new TokenSigner("another-secret-0123456789abcdef-01".getBytes(StandardCharsets.UTF_8));
    String raw = other.sign(new Token(TokenType.ACCESS, "user-1", LATER));

    assertThat(signer.verify(raw, TokenType.ACCESS, NOW)).isEmpty();
  }

  @Test
  void aBodyChangedAfterSigningIsRejected() {
    String raw = signer.sign(new Token(TokenType.ACCESS, "user-1", LATER));
    String forgedBody = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(("access\nuser-2\n" + LATER.getEpochSecond()).getBytes(StandardCharsets.UTF_8));

    assertThat(signer.verify(forgedBody + raw.substring(raw.indexOf('.')), TokenType.ACCESS, NOW)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".", "abc", "abc.", ".abc", "a.b.c", "!!!.???", "YWNjZXNz.bm90LWEtbWFj"})
  void aMalformedTokenIsRejected(String raw) {
    assertThat(signer.verify(raw, TokenType.ACCESS, NOW)).isEmpty();
  }

  @Test
  void aNullTokenIsRejected() {
    assertThat(signer.verify(null, TokenType.ACCESS, NOW)).isEmpty();
  }

  @Test
  void aShortSecretIsRefused() {
    assertThatThrownBy(() -> new TokenSigner(new byte[31])).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aSubjectWithANewlineIsRefused() {
    assertThatThrownBy(() -> signer.sign(new Token(TokenType.ACCESS, "a\nb", LATER)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
