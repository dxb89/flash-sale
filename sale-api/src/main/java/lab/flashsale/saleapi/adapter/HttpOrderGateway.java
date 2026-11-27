package lab.flashsale.saleapi.adapter;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import lab.flashsale.common.PayApi;
import lab.flashsale.saleapi.port.OrderGateway;
import lab.flashsale.saleapi.port.PayReply;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * POST {ORDER_SERVICE_URL}/internal/pay with the user's Bearer token, and the current trace as a W3C traceparent
 * header (the JDK's HttpClient is not instrumented, so the adapter writes it).
 */
public final class HttpOrderGateway implements OrderGateway {

  private static final Logger LOG = LoggerFactory.getLogger(HttpOrderGateway.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final HttpClient http;
  private final URI payUri;
  private final Duration timeout;
  private final Tracer tracer;
  private final Propagator propagator;

  public HttpOrderGateway(URI orderServiceUrl, Duration timeout, Tracer tracer, Propagator propagator) {
    this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    this.payUri = orderServiceUrl.resolve(PayApi.PATH);
    this.timeout = timeout;
    this.tracer = tracer;
    this.propagator = propagator;
  }

  @Override
  public PayReply pay(String accessToken) {
    HttpResponse<String> response;
    try {
      HttpRequest.Builder request = HttpRequest.newBuilder(payUri).timeout(timeout)
          .header("Authorization", "Bearer " + accessToken)
          .POST(HttpRequest.BodyPublishers.noBody());
      Span span = tracer.currentSpan();
      if (span != null) {
        propagator.inject(span.context(), request, HttpRequest.Builder::header);
      }
      response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    } catch (Exception e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      LOG.warn("order-service unavailable: {}", e.toString());
      return new PayReply.Unavailable();
    }
    return switch (response.statusCode()) {
      case 200 -> orderId(response.body());
      case 202 -> new PayReply.Pending();
      case 401 -> new PayReply.Unauthorized();
      case 402 -> new PayReply.Failed();
      case 410 -> new PayReply.Expired();
      default -> {
        LOG.warn("order-service answered {} to pay", response.statusCode());
        yield new PayReply.Unavailable();
      }
    };
  }

  private static PayReply orderId(String body) {
    try {
      JsonNode orderId = JSON.readTree(body).get(PayApi.ORDER_ID);
      return new PayReply.Paid(UUID.fromString(orderId.stringValue()));
    } catch (RuntimeException e) {
      LOG.warn("order-service answered 200 without an order id: {}", e.toString());
      return new PayReply.Unavailable();
    }
  }
}
