package lab.flashsale.orderservice.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class OrderPropertiesTest {

  private static final String SECRET = "0123456789abcdef0123456789abcdef";
  private static final String WEBHOOK = "fedcba9876543210fedcba9876543210";
  private static final Duration DELAY = Duration.ofMillis(200);
  private static final Duration WEBHOOK_DELAY = Duration.ofSeconds(1);
  private static final Duration TTL = Duration.ofMinutes(10);

  static Stream<Arguments> invalid() {
    return Stream.of(
        Arguments.of("WR_SECRET",
            (Runnable) () -> new OrderProperties("short", BigDecimal.ONE, 100, TTL, payment())),
        Arguments.of("SALE_PRICE",
            (Runnable) () -> new OrderProperties(SECRET, new BigDecimal("-1"), 100, TTL, payment())),
        Arguments.of("SALE_STOCK",
            (Runnable) () -> new OrderProperties(SECRET, BigDecimal.ONE, 0, TTL, payment())),
        Arguments.of("HOLD_TTL_S",
            (Runnable) () -> new OrderProperties(SECRET, BigDecimal.ONE, 100, Duration.ZERO, payment())),
        Arguments.of("PAYMENT_DELAY_MS",
            (Runnable) () -> new OrderProperties.Payment(Duration.ofMillis(-1), 0, 0, WEBHOOK_DELAY, WEBHOOK)),
        Arguments.of("PAYMENT_FAILURE_RATE",
            (Runnable) () -> new OrderProperties.Payment(DELAY, 1.5, 0, WEBHOOK_DELAY, WEBHOOK)),
        Arguments.of("PAYMENT_PENDING_RATE",
            (Runnable) () -> new OrderProperties.Payment(DELAY, 0.6, 0.6, WEBHOOK_DELAY, WEBHOOK)),
        Arguments.of("PAYMENT_WEBHOOK_DELAY_MS",
            (Runnable) () -> new OrderProperties.Payment(DELAY, 0, 0, Duration.ZERO, WEBHOOK)),
        Arguments.of("PAYMENT_WEBHOOK_SECRET",
            (Runnable) () -> new OrderProperties.Payment(DELAY, 0, 0, WEBHOOK_DELAY, "short")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalid")
  void refusesToStartWithAnInvalidSetting(String setting, Runnable build) {
    assertThatThrownBy(build::run).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(setting);
  }

  @Test
  void acceptsValidSettingsAndHidesBothSecrets() {
    var properties = new OrderProperties(SECRET, BigDecimal.ONE, 100, TTL, payment());

    assertThat(properties.toString()).doesNotContain(SECRET).doesNotContain(WEBHOOK).contains("secret=***",
        "webhookSecret=***");
  }

  private static OrderProperties.Payment payment() {
    return new OrderProperties.Payment(DELAY, 0.05, 0.05, WEBHOOK_DELAY, WEBHOOK);
  }
}
