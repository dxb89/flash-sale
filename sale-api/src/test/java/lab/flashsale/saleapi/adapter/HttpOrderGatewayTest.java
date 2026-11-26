package lab.flashsale.saleapi.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import lab.flashsale.saleapi.port.PayReply;
import lab.flashsale.saleapi.support.OrderServiceStub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HttpOrderGatewayTest {

  private final OrderServiceStub orderService = new OrderServiceStub();
  private final HttpOrderGateway gateway = new HttpOrderGateway(orderService.url(), Duration.ofMillis(500));

  @AfterEach
  void stop() {
    orderService.close();
  }

  @Test
  void aPaidAnswerCarriesTheOrderIdAndTheTokenIsForwarded() {
    UUID orderId = UUID.randomUUID();
    orderService.answer(200, "{\"orderId\":\"" + orderId + "\"}");

    assertThat(gateway.pay("the-token")).isEqualTo(new PayReply.Paid(orderId));
    assertThat(orderService.lastAuthorization()).isEqualTo("Bearer the-token");
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({"202, Pending", "401, Unauthorized", "402, Failed", "410, Expired", "500, Unavailable",
      "404, Unavailable"})
  void eachStatusMapsToItsReply(int status, String reply) {
    orderService.answer(status, "{}");

    assertThat(gateway.pay("t").getClass().getSimpleName()).isEqualTo(reply);
  }

  @Test
  void a200WithoutAnOrderIdIsUnavailable() {
    orderService.answer(200, "{\"status\":\"odd\"}");

    assertThat(gateway.pay("t")).isEqualTo(new PayReply.Unavailable());
  }

  @Test
  void aSlowOrderServiceIsUnavailableAfterTheTimeout() {
    orderService.delay(Duration.ofSeconds(2));

    long start = System.nanoTime();
    assertThat(gateway.pay("t")).isEqualTo(new PayReply.Unavailable());
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
  }

  @Test
  void anUnreachableOrderServiceIsUnavailable() {
    var unreachable = new HttpOrderGateway(URI.create("http://localhost:1"), Duration.ofMillis(500));

    assertThat(unreachable.pay("t")).isEqualTo(new PayReply.Unavailable());
  }
}
