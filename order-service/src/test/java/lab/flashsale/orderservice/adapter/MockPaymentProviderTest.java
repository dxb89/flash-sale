package lab.flashsale.orderservice.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleSupplier;
import lab.flashsale.common.RedisKeys;
import lab.flashsale.orderservice.domain.Charge;
import lab.flashsale.orderservice.domain.PaymentResult;
import lab.flashsale.orderservice.domain.PaymentWebhook;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.support.TestRedis;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class MockPaymentProviderTest {

  private final StringRedisTemplate redis = TestRedis.newTemplate();
  private final WebhookSignature signature =
      new WebhookSignature("webhook-secret-0123456789abcdef-01".getBytes(StandardCharsets.UTF_8));
  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
  private final Charge charge = new Charge("user-1", UUID.randomUUID(), new BigDecimal("99.00"));
  private HttpServer webhooks;
  private final BlockingQueue<String[]> received = new ArrayBlockingQueue<>(10);

  @BeforeEach
  void start() throws Exception {
    TestRedis.flush(redis);
    webhooks = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    webhooks.createContext("/webhooks/payment", exchange -> {
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      received.add(new String[] {body, exchange.getRequestHeaders().getFirst(WebhookSignature.HEADER)});
      exchange.sendResponseHeaders(204, -1);
      exchange.close();
    });
    webhooks.start();
  }

  @AfterEach
  void stop() {
    webhooks.stop(0);
    timer.shutdownNow();
  }

  @Test
  void aRetriedChargeOnAnotherReplicaGetsTheFirstChargesResult() {
    var first = provider(0.0, 0.0, () -> 0.9);  // would succeed
    var second = provider(1.0, 0.0, () -> 0.1); // would fail, but the key was charged already

    PaymentResult result = first.charge(charge);

    assertThat(result).isInstanceOf(PaymentResult.Succeeded.class);
    assertThat(second.charge(charge)).isEqualTo(result);
  }

  @Test
  void succeededChargesListsOnlyChargesThatSucceededAndWereNotRefunded() {
    var succeeds = provider(0.0, 0.0, () -> 0.9);
    var fails = provider(1.0, 0.0, () -> 0.1);
    Charge refunded = new Charge("user-2", UUID.randomUUID(), BigDecimal.ONE);
    Charge declined = new Charge("user-3", UUID.randomUUID(), BigDecimal.ONE);
    succeeds.charge(charge);
    succeeds.charge(refunded);
    succeeds.refund(refunded.idempotencyKey());
    fails.charge(declined);

    assertThat(succeeds.succeededCharges()).singleElement().satisfies(listed -> {
      assertThat(listed.reservationId()).isEqualTo(charge.reservationId());
      assertThat(listed.userId()).isEqualTo("user-1");
      assertThat(listed.paymentRef()).startsWith("mock-");
    });
  }

  /** F7 (end-of-M6 audit): the mock's state expires instead of growing for good. */
  @Test
  void chargesAndRefundsExpireAfterSevenDays() {
    var provider = provider(0.0, 0.0, () -> 0.9);
    provider.charge(charge);
    provider.refund(charge.idempotencyKey());

    long week = Duration.ofDays(7).toSeconds();
    assertThat(redis.getExpire(RedisKeys.mockCharge(charge.idempotencyKey()))).isBetween(week - 10, week);
    assertThat(redis.getExpire(RedisKeys.mockRefund(charge.idempotencyKey()))).isBetween(week - 10, week);
  }

  @Test
  void aRefundHappensOncePerKey() {
    var provider = provider(0.0, 0.0, () -> 0.9);
    provider.charge(charge);

    assertThat(provider.refund(charge.idempotencyKey())).isTrue();
    assertThat(provider.refund(charge.idempotencyKey())).isFalse();
  }

  @Test
  void aPendingChargeSettlesAndPostsASignedWebhook() throws Exception {
    var provider = provider(0.0, 1.0, () -> 0.5);

    assertThat(provider.charge(charge)).isEqualTo(new PaymentResult.Pending());
    String[] webhook = received.poll(5, TimeUnit.SECONDS);

    assertThat(webhook).isNotNull();
    assertThat(signature.verify(webhook[0], webhook[1])).isTrue();
    assertThat(PaymentWebhook.parse(webhook[0])).hasValueSatisfying(w -> {
      assertThat(w.reservationId()).isEqualTo(charge.reservationId());
      assertThat(w.succeeded()).isTrue();
    });
    assertThat(provider.charge(charge)).isInstanceOf(PaymentResult.Succeeded.class);
  }

  private MockPaymentProvider provider(double failureRate, double pendingRate,
      DoubleSupplier random) {
    return new MockPaymentProvider(redis,
        new MockPaymentProvider.Behaviour(Duration.ZERO, failureRate, pendingRate, Duration.ofMillis(100)),
        random, signature,
        () -> URI.create("http://localhost:" + webhooks.getAddress().getPort() + "/webhooks/payment"),
        HttpClient.newHttpClient(), timer);
  }
}
