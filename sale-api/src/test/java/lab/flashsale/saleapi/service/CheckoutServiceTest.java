package lab.flashsale.saleapi.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.saleapi.adapter.HttpOrderGateway;
import lab.flashsale.saleapi.support.OrderServiceStub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CheckoutServiceTest {

  private final OrderServiceStub orderService = new OrderServiceStub();
  private final TokenSigner signer =
      new TokenSigner("test-secret-0123456789abcdef-0123".getBytes(StandardCharsets.UTF_8));
  private final Clock clock = Clock.systemUTC();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final CheckoutService checkout =
      new CheckoutService(new HttpOrderGateway(orderService.url(), Duration.ofMillis(500),
          Tracer.NOOP, Propagator.NOOP), signer, clock, meters);

  @AfterEach
  void stop() {
    orderService.close();
  }

  @Test
  void aRequestWithoutAValidAccessTokenNeverReachesOrderService() {
    String queueToken = signer.sign(new Token(TokenType.QUEUE, "user-1", Instant.now().plusSeconds(60)));

    for (String token : new String[] {"", "garbage", queueToken}) {
      assertThatThrownBy(() -> checkout.pay(token)).isInstanceOf(InvalidTokenException.class);
    }
    assertThat(orderService.calls()).isZero();
  }

  @Test
  void eachAnswerBecomesTheSalesResult() {
    String token = signer.sign(new Token(TokenType.ACCESS, "user-1", Instant.now().plusSeconds(60)));
    UUID orderId = UUID.randomUUID();

    orderService.answer(200, "{\"orderId\":\"" + orderId + "\"}");
    assertThat(checkout.pay(token)).isEqualTo(new PayResult.Paid(orderId));
    orderService.answer(202, "{\"status\":\"pending\"}");
    assertThat(checkout.pay(token)).isEqualTo(new PayResult.Pending());
    orderService.answer(410, "{}");
    assertThatThrownBy(() -> checkout.pay(token)).isInstanceOf(HoldExpiredException.class);
    orderService.answer(402, "{}");
    assertThatThrownBy(() -> checkout.pay(token)).isInstanceOf(PaymentFailedException.class);
    orderService.answer(503, "{}");
    assertThatThrownBy(() -> checkout.pay(token)).isInstanceOf(PaymentUnavailableException.class);
    assertThat(meters.counter(CheckoutService.UNAVAILABLE).count()).isEqualTo(1);
    orderService.answer(401, "{}");
    assertThatThrownBy(() -> checkout.pay(token)).isInstanceOf(InvalidTokenException.class);
  }
}
