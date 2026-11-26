package lab.flashsale.orderservice.config;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.delivery.KafkaEventSink;
import lab.flashsale.common.delivery.RedisRetryList;
import lab.flashsale.common.redis.LuaScripts;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.orderservice.adapter.MockPaymentProvider;
import lab.flashsale.orderservice.adapter.RedisHoldStore;
import lab.flashsale.orderservice.domain.PaymentWebhook;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.service.PaymentService;
import lab.flashsale.orderservice.service.Sweeper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The composition root: the only place that picks adapters and wires services. */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(OrderProperties.class)
public class OrderConfig {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  TokenSigner tokenSigner(OrderProperties properties) {
    return new TokenSigner(properties.secret().getBytes(StandardCharsets.UTF_8));
  }

  @Bean
  WebhookSignature webhookSignature(OrderProperties properties) {
    return new WebhookSignature(properties.payment().webhookSecret().getBytes(StandardCharsets.UTF_8));
  }

  @Bean
  RedisScript<Long> releaseScript() {
    return LuaScripts.load(new ClassPathResource("lua/release.lua"), Long.class);
  }

  @Bean
  RedisScript<Long> payConfirmScript() {
    return LuaScripts.load(new ClassPathResource("lua/pay_confirm.lua"), Long.class);
  }

  @Bean
  RedisHoldStore holdStore(StringRedisTemplate redis, RedisScript<Long> releaseScript,
      RedisScript<Long> payConfirmScript) {
    return new RedisHoldStore(redis, releaseScript, payConfirmScript);
  }

  @Bean
  EventDelivery eventDelivery(KafkaTemplate<String, String> kafka, StringRedisTemplate redis, MeterRegistry meters) {
    return new EventDelivery(new KafkaEventSink(kafka), new RedisRetryList(redis), meters);
  }

  /**
   * The mock provider posts webhooks to this replica's own endpoint, on the port the server actually took. Its timer
   * is its own (not a bean, so Spring's scheduled jobs keep their own scheduler) and closes with the context.
   */
  @Bean
  MockPaymentProvider paymentProvider(StringRedisTemplate redis, OrderProperties properties,
      WebhookSignature signature, Environment environment) {
    OrderProperties.Payment payment = properties.payment();
    return new MockPaymentProvider(redis,
        new MockPaymentProvider.Behaviour(payment.delay(), payment.failureRate(), payment.pendingRate(),
            payment.webhookDelay()),
        () -> ThreadLocalRandom.current().nextDouble(), signature,
        () -> URI.create("http://localhost:" + environment.getProperty("local.server.port") + PaymentWebhook.PATH),
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
        Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("mock-payment-").factory()));
  }

  @Bean
  PaymentService paymentService(RedisHoldStore holds, MockPaymentProvider provider, EventDelivery events,
      TokenSigner signer, WebhookSignature webhookSignature, Clock clock, OrderProperties properties,
      MeterRegistry meters) {
    return new PaymentService(holds, provider, events, signer, webhookSignature, clock, properties.price(),
        properties.holdTtl(), meters);
  }

  @Bean
  Sweeper sweeper(RedisHoldStore holds, EventDelivery events, Clock clock) {
    return new Sweeper(holds, events, clock);
  }
}
