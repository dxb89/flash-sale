package lab.flashsale.common.token;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs and verifies tokens: {@code body.mac}, both base64url without padding, the MAC an HMAC-SHA256 of the encoded
 * body. The body is {@code typ \n sub \n exp} (exp in epoch seconds): three fields need no JSON parser, and a subject
 * can never contain a newline. Thread-safe.
 */
public final class TokenSigner {

  private static final String ALGORITHM = "HmacSHA256";
  /** Shortest secret accepted: an HMAC-SHA256 key should be at least as long as its output. */
  public static final int MIN_SECRET_BYTES = 32;
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

  private final SecretKeySpec key;

  public TokenSigner(byte[] secret) {
    if (secret.length < MIN_SECRET_BYTES) {
      throw new IllegalArgumentException("token secret must be at least " + MIN_SECRET_BYTES + " bytes");
    }
    this.key = new SecretKeySpec(secret.clone(), ALGORITHM);
  }

  public String sign(Token token) {
    String subject = token.subject();
    if (subject.isEmpty() || subject.indexOf('\n') >= 0) {
      throw new IllegalArgumentException("token subject must be non-empty and single-line");
    }
    String body = token.type().wireName() + "\n" + subject + "\n" + token.expiresAt().getEpochSecond();
    String encodedBody = ENCODER.encodeToString(body.getBytes(StandardCharsets.UTF_8));
    return encodedBody + "." + ENCODER.encodeToString(mac(encodedBody));
  }

  /**
   * The token's claims if {@code raw} is well-formed, carries a valid MAC, is of the expected type and is unexpired at
   * {@code now}; otherwise empty, without saying which check failed.
   */
  public Optional<Token> verify(String raw, TokenType expected, Instant now) {
    if (raw == null) {
      return Optional.empty();
    }
    int dot = raw.indexOf('.');
    if (dot <= 0 || dot != raw.lastIndexOf('.')) {
      return Optional.empty();
    }
    String encodedBody = raw.substring(0, dot);
    try {
      byte[] givenMac = DECODER.decode(raw.substring(dot + 1));
      if (!MessageDigest.isEqual(givenMac, mac(encodedBody))) {
        return Optional.empty();
      }
      return parseBody(new String(DECODER.decode(encodedBody), StandardCharsets.UTF_8))
          .filter(token -> token.type() == expected && now.isBefore(token.expiresAt()));
    } catch (IllegalArgumentException malformed) {
      return Optional.empty();
    }
  }

  private static Optional<Token> parseBody(String body) {
    String[] fields = body.split("\n", -1);
    if (fields.length != 3 || fields[1].isEmpty()) {
      return Optional.empty();
    }
    Instant expiresAt = Instant.ofEpochSecond(Long.parseLong(fields[2]));
    return TokenType.fromWireName(fields[0]).map(type -> new Token(type, fields[1], expiresAt));
  }

  private byte[] mac(String encodedBody) {
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(key);
      return mac.doFinal(encodedBody.getBytes(StandardCharsets.US_ASCII));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HmacSHA256 unavailable", e);
    }
  }
}
