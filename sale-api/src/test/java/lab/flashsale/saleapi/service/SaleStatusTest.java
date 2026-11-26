package lab.flashsale.saleapi.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SaleStatusTest {

  private static final Instant START = Instant.parse("2026-11-26T10:00:00Z");

  @ParameterizedTest(name = "{0} s from the start, stock {1} -> {2}")
  @CsvSource({
      "-1, 100, UPCOMING",
      "-1, 0,   UPCOMING", // before the start, even with no stock
      "0,  100, LIVE",
      "0,  1,   LIVE",
      "0,  0,   SOLD_OUT",
      "5,  -1,  SOLD_OUT"})
  void theStatusFollowsTheStartTimeThenTheStock(long secondsFromStart, long stock, SaleStatus expected) {
    assertThat(SaleStatus.of(START.plusSeconds(secondsFromStart), START, stock)).isEqualTo(expected);
  }
}
