package lab.flashsale.orderservice.adapter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.orderservice.domain.Charge;
import lab.flashsale.orderservice.domain.PaymentResult;
import lab.flashsale.orderservice.domain.PaymentWebhook;
import lab.flashsale.orderservice.domain.SucceededCharge;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.port.PaymentProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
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
  /** How long the mock remembers a charge or a refund: far beyond a sale, so the state doesn't grow for good. */
  static final Duration KEPT = Duration.ofDays(7);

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
    MockCharge decided = decide(charge.userId());
    if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, decided.encode(), KEPT))) {
      if (decided.status().equals("pending")) {
        timer.schedule(() -> settle(charge, key, decided, 1), behaviour.webhookDelay().toMillis(),
            TimeUnit.MILLISECONDS);
      }
      return result(decided);
    }
    return result(MockCharge.parse(redis.opsForValue().get(key)));
  }

  /** Stops settling pending charges (the context is closing). */
  @Override
  public void close() {
    timer.shutdownNow();
  }

  @Override
  public List<SucceededCharge> succeededCharges() {
    String prefix = RedisKeys.mockCharge("");
    List<SucceededCharge> charges = new ArrayList<>();
    try (Cursor<String> keys = redis.scan(ScanOptions.scanOptions().match(prefix + "*").count(1_000).build())) {
      keys.forEachRemaining(key -> {
        String idempotencyKey = key.substring(prefix.length());
        String stored = redis.opsForValue().get(key);
        if (stored == null || Boolean.TRUE.equals(redis.hasKey(RedisKeys.mockRefund(idempotencyKey)))) {
          return;
        }
        MockCharge charge = MockCharge.parse(stored);
        if (!charge.status().equals("succeeded")) {
          return;
        }
        if (charge.userId().isEmpty()) {
          LOG.warn("charge {} has no user (written before M5); not listed", idempotencyKey);
          return;
        }
        charges.add(new SucceededCharge(charge.userId().get(), UUID.fromString(idempotencyKey),
            charge.paymentRef()));
      });
    }
    return charges;
  }

  @Override
  public boolean refund(String idempotencyKey) {
    return Boolean.TRUE.equals(
        redis.opsForValue().setIfAbsent(RedisKeys.mockRefund(idempotencyKey), "refunded", KEPT));
  }

  private MockCharge decide(String userId) {
    String ref = "mock-" + UUID.randomUUID();
    double draw = random.getAsDouble();
    if (draw < behaviour.failureRate()) {
      return new MockCharge("failed", ref, "", Optional.of(userId));
    }
    if (draw < behaviour.failureRate() + behaviour.pendingRate()) {
      String eventual = random.getAsDouble() < behaviour.failureRate() ? "failed" : "succeeded";
      return new MockCharge("pending", ref, eventual, Optional.of(userId));
    }
    return new MockCharge("succeeded", ref, "", Optional.of(userId));
  }

  private void settle(Charge charge, String key, MockCharge pending, int attempt) {
    MockCharge settled = pending.settled();
    redis.opsForValue().set(key, settled.encode(), KEPT);
    boolean succeeded = settled.status().equals("succeeded");
    String body = new PaymentWebhook(charge.userId(), charge.reservationId(), succeeded, settled.paymentRef())
        .toJson();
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

  private static PaymentResult result(MockCharge stored) {
    return switch (stored.status()) {
      case "succeeded" -> new PaymentResult.Succeeded(stored.paymentRef());
      case "failed" -> new PaymentResult.Failed();
      case "pending" -> new PaymentResult.Pending();
      default -> throw new IllegalStateException("unknown mock charge state " + stored.encode());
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
