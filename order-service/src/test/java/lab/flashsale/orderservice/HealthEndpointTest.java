package lab.flashsale.orderservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import lab.flashsale.orderservice.entry.PaymentHttpTest;
import lab.flashsale.orderservice.support.StackContainers;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Exactly {@code PaymentHttpTest}'s settings, so the two share one cached context and its containers: every extra
 * context keeps three more containers running, and rootless Docker starts failing to map their ports.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
    "order.secret=" + PaymentHttpTest.SECRET,
    "order.payment.webhook-secret=webhook-secret-0123456789abcdef-01",
    "order.payment.delay=0ms", "order.payment.failure-rate=0", "order.payment.pending-rate=1",
    "order.payment.webhook-delay=200ms"})
@Import(StackContainers.class)
class HealthEndpointTest {

  @LocalServerPort int port;

  @Test
  void healthReportsUp() throws Exception {
    HttpResponse<String> response = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).build(),
        HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
  }
}
