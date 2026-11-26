package lab.flashsale.waitingroom.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class WaitingRoomPropertiesTest {

  private static final String SECRET_32 = "0123456789abcdef0123456789abcdef";

  private static WaitingRoomProperties with(String secret, int admitPerSec) {
    return new WaitingRoomProperties(secret, admitPerSec, Duration.ofMinutes(5));
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void refusesANonPositiveAccessTokenLifetime(long seconds) {
    assertThatThrownBy(() -> new WaitingRoomProperties(SECRET_32, 300, Duration.ofSeconds(seconds)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ACCESS_TTL_S");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"0123456789abcdef0123456789abcde"}) // 31 bytes
  void refusesToStartWithAMissingOrShortSecret(String secret) {
    assertThatThrownBy(() -> with(secret, 300))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("WR_SECRET");
  }

  @Test
  void acceptsA32ByteSecret() {
    assertThat(with(SECRET_32, 300).admitPerSec()).isEqualTo(300);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void refusesANonPositiveAdmitRate(int admitPerSec) {
    assertThatThrownBy(() -> with(SECRET_32, admitPerSec))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ADMIT_PER_SEC");
  }

  @Test
  void toStringHidesTheSecret() {
    assertThat(with(SECRET_32, 300).toString()).doesNotContain(SECRET_32).contains("secret=***");
  }
}
