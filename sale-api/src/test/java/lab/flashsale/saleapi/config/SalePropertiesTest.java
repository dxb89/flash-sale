package lab.flashsale.saleapi.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.URI;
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
  private static final URI URL = URI.create("http://order-service:8083");

  static Stream<Arguments> invalid() {
    return Stream.of(
        invalid("WR_SECRET", () -> new SaleProperties(null, 100, TTL, START, "item", PRICE, URL)),
        invalid("WR_SECRET", () -> new SaleProperties("x".repeat(31), 100, TTL, START, "item", PRICE, URL)),
        invalid("SALE_STOCK", () -> new SaleProperties(SECRET_32, 0, TTL, START, "item", PRICE, URL)),
        invalid("HOLD_TTL_S", () -> new SaleProperties(SECRET_32, 100, Duration.ZERO, START, "item", PRICE, URL)),
        invalid("SALE_START_AT", () -> new SaleProperties(SECRET_32, 100, TTL, null, "item", PRICE, URL)),
        invalid("SALE_ITEM", () -> new SaleProperties(SECRET_32, 100, TTL, START, " ", PRICE, URL)),
        invalid("SALE_PRICE",
            () -> new SaleProperties(SECRET_32, 100, TTL, START, "item", new BigDecimal("-1"), URL)),
        invalid("ORDER_SERVICE_URL",
            () -> new SaleProperties(SECRET_32, 100, TTL, START, "item", PRICE, URI.create("relative"))));
  }

  private static Arguments invalid(String setting, Runnable build) {
    return Arguments.of(setting, build);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalid")
  void refusesToStartWithAnInvalidSetting(String setting, Runnable build) {
    assertThatThrownBy(build::run).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(setting);
  }

  @Test
  void acceptsValidSettingsAndHidesTheSecret() {
    var properties = new SaleProperties(SECRET_32, 100, TTL, START, "item", PRICE, URL);

    assertThat(properties.toString()).doesNotContain(SECRET_32).contains("secret=***");
  }
}
