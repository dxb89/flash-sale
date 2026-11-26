package lab.flashsale.saleapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.saleapi.support.StackContainers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {"sale.secret=test-secret-0123456789abcdef-0123", "sale.stock=7"})
@Import(StackContainers.class)
class HealthEndpointTest {

  @LocalServerPort int port;
  @Autowired StringRedisTemplate redis;

  @Test
  void startupLoadsTheSaleStock() {
    assertThat(redis.opsForValue().get(RedisKeys.STOCK)).isEqualTo("7");
  }

  @Test
  void healthReportsUp() throws Exception {
    HttpResponse<String> response = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).build(),
        HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
  }
}
