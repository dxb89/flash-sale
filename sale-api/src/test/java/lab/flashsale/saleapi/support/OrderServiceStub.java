package lab.flashsale.saleapi.support;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Stands in for order-service's /internal/pay (another deployable, so sale-api tests answer for it): replies with
 * the status and body a test sets, optionally after a delay, and counts the calls and keeps the last Authorization
 * and traceparent headers.
 */
public final class OrderServiceStub implements AutoCloseable {

  private final HttpServer server;
  private final AtomicInteger calls = new AtomicInteger();
  private final AtomicReference<String> lastAuthorization = new AtomicReference<>();
  private final AtomicReference<String> lastTraceparent = new AtomicReference<>();
  private volatile int status = 200;
  private volatile String body = "{}";
  private volatile Duration delay = Duration.ZERO;

  public OrderServiceStub() {
    try {
      server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext("/internal/pay", exchange -> {
      calls.incrementAndGet();
      lastAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
      lastTraceparent.set(exchange.getRequestHeaders().getFirst("traceparent"));
      try {
        Thread.sleep(delay);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
    server.start();
  }

  public void answer(int status, String body) {
    this.status = status;
    this.body = body;
  }

  public void delay(Duration delay) {
    this.delay = delay;
  }

  public URI url() {
    return URI.create("http://localhost:" + server.getAddress().getPort());
  }

  public int calls() {
    return calls.get();
  }

  public String lastAuthorization() {
    return lastAuthorization.get();
  }

  public String lastTraceparent() {
    return lastTraceparent.get();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
