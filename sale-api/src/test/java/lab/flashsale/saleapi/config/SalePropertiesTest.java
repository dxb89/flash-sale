package lab.flashsale.saleapi.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class SalePropertiesTest {

  private static final String SECRET_32 = "0123456789abcdef0123456789abcdef";
  private static final Duration TTL = Duration.ofMinutes(10);
  private static final Instant START = Instant.EPOCH;
  private static final BigDecimal PRICE = new BigDecimal("99.00");

  static Stream<Arguments> invalid() {
    return Stream.of(
        Arguments.of("WR_SECRET", (Runnable) () -> new SaleProperties(null, 100, TTL, START, "item", PRICE)),
        Arguments.of("WR_SECRET", (Runnable) () -> new SaleProperties("x".repeat(31), 100, TTL, START, "item", PRICE)),
        Arguments.of("SALE_STOCK", (Runnable) () -> new SaleProperties(SECRET_32, 0, TTL, START, "item", PRICE)),
        Arguments.of("HOLD_TTL_S",
            (Runnable) () -> new SaleProperties(SECRET_32, 100, Duration.ZERO, START, "item", PRICE)),
        Arguments.of("SALE_START_AT", (Runnable) () -> new SaleProperties(SECRET_32, 100, TTL, null, "item", PRICE)),
        Arguments.of("SALE_ITEM", (Runnable) () -> new SaleProperties(SECRET_32, 100, TTL, START, " ", PRICE)),
        Arguments.of("SALE_PRICE",
            (Runnable) () -> new SaleProperties(SECRET_32, 100, TTL, START, "item", new BigDecimal("-1"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalid")
  void refusesToStartWithAnInvalidSetting(String setting, Runnable build) {
    assertThatThrownBy(build::run).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(setting);
  }

  @Test
  void acceptsValidSettingsAndHidesTheSecret() {
    var properties = new SaleProperties(SECRET_32, 100, TTL, START, "item", PRICE);

    assertThat(properties.toString()).doesNotContain(SECRET_32).contains("secret=***");
  }
}
