package lab.flashsale.orderservice.adapter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.orderservice.domain.Charge;
import lab.flashsale.orderservice.domain.PaymentResult;
import lab.flashsale.orderservice.domain.PaymentWebhook;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.port.PaymentProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The lab's payment provider (SPEC.md, Open decisions): behaves like a real one behind the same port. Each charge is
 * decided once per idempotency key and kept in Redis, so every order-service replica sees the same charge. A pending
 * charge settles later and the provider posts the signed result to the webhook, retrying like a real provider.
 * shortcut: settles from an in-process timer, so a pending charge whose replica dies before settling stays pending;
 * its hold then expires, and the sweeper returns the unit. A real provider settles on its own side. And it posts the
 * webhook only WEBHOOK_ATTEMPTS times: if every attempt fails and the user doesn't repeat pay before the hold
 * expires, a succeeded charge is never applied or refunded. Real providers retry for days; the M5 reconciler is to
 * refund succeeded charges that have no order.
 */
public final class MockPaymentProvider implements PaymentProvider, AutoCloseable {

  /** How a charge behaves; rates are probabilities, from 0 to 1. */
  public record Behaviour(Duration delay, double failureRate, double pendingRate, Duration webhookDelay) {}

  static final int WEBHOOK_ATTEMPTS = 3;

  private static final Logger LOG = LoggerFactory.getLogger(MockPaymentProvider.class);

  private final StringRedisTemplate redis;
  private final Behaviour behaviour;
  private final DoubleSupplier random;
  private final WebhookSignature signature;
  private final Supplier<URI> webhookUrl;
  private final HttpClient http;
  private final ScheduledExecutorService timer;

  public MockPaymentProvider(StringRedisTemplate redis, Behaviour behaviour, DoubleSupplier random,
      WebhookSignature signature, Supplier<URI> webhookUrl, HttpClient http, ScheduledExecutorService timer) {
    this.redis = redis;
    this.behaviour = behaviour;
    this.random = random;
    this.signature = signature;
    this.webhookUrl = webhookUrl;
    this.http = http;
    this.timer = timer;
  }

  @Override
  public PaymentResult charge(Charge charge) {
    sleep(behaviour.delay());
    String key = RedisKeys.mockCharge(charge.idempotencyKey());
    String decided = decide();
    if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, decided))) {
      if (decided.startsWith("pending")) {
        timer.schedule(() -> settle(charge, key, decided, 1), behaviour.webhookDelay().toMillis(),
            TimeUnit.MILLISECONDS);
      }
      return result(decided);
    }
    return result(redis.opsForValue().get(key));
  }

  /** Stops settling pending charges (the context is closing). */
  @Override
  public void close() {
    timer.shutdownNow();
  }

  @Override
  public boolean refund(String idempotencyKey) {
    return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(RedisKeys.mockRefund(idempotencyKey), "refunded"));
  }

  /** {@code status|paymentRef|eventual}: pending charges carry the result they will settle to. */
  private String decide() {
    String ref = "mock-" + UUID.randomUUID();
    double draw = random.getAsDouble();
    if (draw < behaviour.failureRate()) {
      return "failed|" + ref + "|";
    }
    if (draw < behaviour.failureRate() + behaviour.pendingRate()) {
      return "pending|" + ref + "|" + (random.getAsDouble() < behaviour.failureRate() ? "failed" : "succeeded");
    }
    return "succeeded|" + ref + "|";
  }

  private void settle(Charge charge, String key, String pending, int attempt) {
    String[] parts = pending.split("\\|", -1);
    boolean succeeded = parts[2].equals("succeeded");
    redis.opsForValue().set(key, (succeeded ? "succeeded|" : "failed|") + parts[1] + "|");
    String body = new PaymentWebhook(charge.userId(), charge.reservationId(), succeeded, parts[1]).toJson();
    try {
      HttpResponse<Void> response = http.send(HttpRequest.newBuilder(webhookUrl.get())
          .timeout(Duration.ofSeconds(5))
          .header("Content-Type", "application/json")
          .header(WebhookSignature.HEADER, signature.sign(body))
          .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.discarding());
      if (response.statusCode() / 100 == 2) {
        return;
      }
      LOG.warn("webhook for {} answered {}", charge.idempotencyKey(), response.statusCode());
    } catch (Exception e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
        return;
      }
      LOG.warn("webhook for {} failed: {}", charge.idempotencyKey(), e.toString());
    }
    if (attempt < WEBHOOK_ATTEMPTS) {
      timer.schedule(() -> settle(charge, key, pending, attempt + 1), behaviour.webhookDelay().toMillis(),
          TimeUnit.MILLISECONDS);
    }
  }

  private static PaymentResult result(String stored) {
    String[] parts = stored.split("\\|", -1);
    return switch (parts[0]) {
      case "succeeded" -> new PaymentResult.Succeeded(parts[1]);
      case "failed" -> new PaymentResult.Failed();
      case "pending" -> new PaymentResult.Pending();
      default -> throw new IllegalStateException("unknown mock charge state " + stored);
    };
  }

  private static void sleep(Duration delay) {
    try {
      Thread.sleep(delay);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
