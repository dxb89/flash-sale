package lab.flashsale.saleapi.entry;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.saleapi.support.StackContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {"sale.secret=" + SaleHttpTest.SECRET, "sale.order-service-url=http://localhost:1"})
@Import(StackContainers.class)
class SaleHttpTest {

  static final String SECRET = "test-secret-0123456789abcdef-0123";

  private final HttpClient http = HttpClient.newHttpClient();
  private final TokenSigner signer = new TokenSigner(SECRET.getBytes(StandardCharsets.UTF_8));

  @LocalServerPort int port;
  @Autowired StringRedisTemplate redis;

  @BeforeEach
  void freshStock() {
    redis.delete(redis.keys("sale:*"));
    redis.opsForValue().set(RedisKeys.STOCK, "10");
  }

  @Test
  void theSaleViewIsPublicAndCacheableForOneSecond() throws Exception {
    HttpResponse<String> response = send("GET", "/sale", null, null, null);

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Cache-Control")).contains("max-age=1, public");
    assertThat(response.body()).contains("\"item\":\"Lab Edition Sneaker\"", "\"price\":\"99.00\"",
        "\"currency\":\"EUR\"", "\"status\":\"live\"", "\"stock\":");
  }

  @Test
  void aReserveTakesTheUserFromTheTokenNotFromAHeader() throws Exception {
    HttpResponse<String> response = send("POST", "/sale/reserve", accessToken("alice"), "key-1", "mallory");

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(response.body()).contains("\"reservationId\":\"", "\"expiresAt\":\"");
    assertThat(redis.hasKey(RedisKeys.hold("alice"))).isTrue();
    assertThat(redis.hasKey(RedisKeys.hold("mallory"))).isFalse();
  }

  @Test
  void aRetryWithTheSameKeyGets201WithTheSameBody() throws Exception {
    String token = accessToken("bob");
    HttpResponse<String> first = send("POST", "/sale/reserve", token, "key-1", null);
    HttpResponse<String> retry = send("POST", "/sale/reserve", token, "key-1", null);
    HttpResponse<String> other = send("POST", "/sale/reserve", token, "key-2", null);

    assertThat(retry.statusCode()).isEqualTo(201);
    assertThat(retry.body()).isEqualTo(first.body());
    assertThat(other.statusCode()).isEqualTo(409);
    assertThat(other.body()).startsWith("{\"error\":\"already_reserved\",")
        .contains(first.body().substring(1, first.body().length() - 1));
  }

  @Test
  void reserveRefusesAMissingTokenThenAMissingKey() throws Exception {
    assertThat(send("POST", "/sale/reserve", null, null, null))
        .satisfies(r -> assertThat(r.statusCode()).isEqualTo(401))
        .satisfies(r -> assertThat(r.body()).isEqualTo("{\"error\":\"invalid_token\"}"));
    assertThat(send("POST", "/sale/reserve", accessToken("carol"), null, null))
        .satisfies(r -> assertThat(r.statusCode()).isEqualTo(400))
        .satisfies(r -> assertThat(r.body()).isEqualTo("{\"error\":\"invalid_idempotency_key\"}"));
  }

  @Test
  void payRefusesAMissingTokenAndAnswers503WhenOrderServiceIsDown() throws Exception {
    HttpResponse<String> noToken = send("POST", "/sale/pay", null, null, null);
    HttpResponse<String> down = send("POST", "/sale/pay", accessToken("erin"), null, null);

    assertThat(noToken.statusCode()).isEqualTo(401);
    assertThat(down.statusCode()).isEqualTo(503);
    assertThat(down.body()).isEqualTo("{\"error\":\"payment_unavailable\"}");
  }

  @Test
  @DirtiesContext // leaves this instance's sold-out flag set for a second
  void whenStockRunsOutReserveAnswers409SoldOut() throws Exception {
    redis.opsForValue().set(RedisKeys.STOCK, "0");

    HttpResponse<String> response = send("POST", "/sale/reserve", accessToken("dave"), "key-1", null);

    assertThat(response.statusCode()).isEqualTo(409);
    assertThat(response.body()).isEqualTo("{\"error\":\"sold_out\"}");
  }

  private String accessToken(String userId) {
    return signer.sign(new Token(TokenType.ACCESS, userId, Instant.now().plus(Duration.ofMinutes(5))));
  }

  private HttpResponse<String> send(String method, String path, String token, String idempotencyKey,
      String userIdHeader) throws Exception {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
        .method(method, HttpRequest.BodyPublishers.noBody());
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    if (idempotencyKey != null) {
      request.header("Idempotency-Key", idempotencyKey);
    }
    if (userIdHeader != null) {
      request.header("X-User-Id", userIdHeader);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
