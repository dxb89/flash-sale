package lab.flashsale.waitingroom.config;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lab.flashsale.common.token.TokenSigner;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Waiting-room settings, bound from the environment through application.yml. */
@ConfigurationProperties("waiting-room")
public record WaitingRoomProperties(String secret, int admitPerSec, Duration accessTtl) {

  public WaitingRoomProperties {
    if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < TokenSigner.MIN_SECRET_BYTES) {
      throw new IllegalArgumentException(
          "WR_SECRET must be set, at least " + TokenSigner.MIN_SECRET_BYTES + " bytes");
    }
    if (admitPerSec <= 0) {
      throw new IllegalArgumentException("ADMIT_PER_SEC must be positive");
    }
    if (accessTtl == null || !accessTtl.isPositive()) {
      throw new IllegalArgumentException("ACCESS_TTL_S must be positive");
    }
  }

  @Override
  public String toString() {
    return "WaitingRoomProperties[secret=***, admitPerSec=" + admitPerSec + ", accessTtl=" + accessTtl + "]";
  }
}
