package lab.flashsale.orderservice.entry;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.orderservice.support.StackContainers;
import lab.flashsale.orderservice.support.TestRedis;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Every charge goes pending here, so the real webhook path runs: provider timer, signed POST, endpoint, service. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
    "order.secret=" + PaymentHttpTest.SECRET,
    "order.payment.webhook-secret=webhook-secret-0123456789abcdef-01",
    "order.payment.delay=0ms", "order.payment.failure-rate=0", "order.payment.pending-rate=1",
    "order.payment.webhook-delay=200ms"})
@Import(StackContainers.class)
public class PaymentHttpTest {

  public static final String SECRET = "test-secret-0123456789abcdef-0123";

  private final HttpClient http = HttpClient.newHttpClient();
  private final TokenSigner signer = new TokenSigner(SECRET.getBytes(StandardCharsets.UTF_8));

  @LocalServerPort int port;
  @Autowired StringRedisTemplate redis;

  @BeforeEach
  void freshSale() {
    redis.delete(redis.keys("sale:*"));
    redis.delete(redis.keys("mockpay:*"));
    redis.opsForValue().set(RedisKeys.STOCK, "10");
  }

  @AfterEach
  void stockInvariantHolds() {
    assertThat(TestRedis.stockPlusHoldsPlusPaid(redis)).isEqualTo(10);
  }

  @Test
  void aPendingPaymentIsSettledByTheProvidersWebhookAndTheRetryGetsTheOrder() throws Exception {
    Instant now = Instant.now();
    TestRedis.reserve(redis, "alice", UUID.randomUUID(), now, now.plus(Duration.ofMinutes(10)));

    HttpResponse<String> first = pay(accessToken("alice"));
    assertThat(first.statusCode()).isEqualTo(202);
    assertThat(first.body()).isEqualTo("{\"status\":\"pending\"}");

    HttpResponse<String> settled = first;
    for (int i = 0; i < 50 && settled.statusCode() == 202; i++) {
      Thread.sleep(100);
      settled = pay(accessToken("alice"));
    }
    assertThat(settled.statusCode()).isEqualTo(200);
    assertThat(settled.body()).startsWith("{\"orderId\":\"");
  }

  @Test
  void payRefusesAMissingTokenAndAnswers410WithoutAHold() throws Exception {
    assertThat(pay(null).statusCode()).isEqualTo(401);
    HttpResponse<String> noHold = pay(accessToken("bob"));
    assertThat(noHold.statusCode()).isEqualTo(410);
    assertThat(noHold.body()).isEqualTo("{\"error\":\"expired\"}");
  }

  @Test
  void anUnsignedWebhookIsRefused() throws Exception {
    HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri("/webhooks/payment"))
        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
        HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.body()).isEqualTo("{\"error\":\"invalid_webhook\"}");
  }

  private HttpResponse<String> pay(String token) throws Exception {
    var request = HttpRequest.newBuilder(uri("/internal/pay")).POST(HttpRequest.BodyPublishers.noBody());
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private URI uri(String path) {
    return URI.create("http://localhost:" + port + path);
  }

  private String accessToken(String userId) {
    return signer.sign(new Token(TokenType.ACCESS, userId, Instant.now().plus(Duration.ofMinutes(5))));
  }
}
