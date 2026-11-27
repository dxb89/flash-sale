package lab.flashsale.orderservice.config;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.delivery.KafkaEventSink;
import lab.flashsale.common.delivery.RedisRetryList;
import lab.flashsale.common.redis.LuaScripts;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.orderservice.adapter.JdbcRecordStore;
import lab.flashsale.orderservice.adapter.MockPaymentProvider;
import lab.flashsale.orderservice.adapter.RedisHoldStore;
import lab.flashsale.orderservice.domain.PaymentWebhook;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.service.EventRecorder;
import lab.flashsale.orderservice.service.PaymentService;
import lab.flashsale.orderservice.service.Reconciler;
import lab.flashsale.orderservice.service.Refunds;
import lab.flashsale.orderservice.service.Sweeper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
  @SuppressWarnings("rawtypes") // CLAUDE.md, Rulings: a script returning a list
  RedisScript<List> snapshotScript() {
    return LuaScripts.load(new ClassPathResource("lua/snapshot.lua"), List.class);
  }

  @Bean
  @SuppressWarnings("rawtypes")
  RedisHoldStore holdStore(StringRedisTemplate redis, RedisScript<Long> releaseScript,
      RedisScript<Long> payConfirmScript, RedisScript<List> snapshotScript) {
    return new RedisHoldStore(redis, releaseScript, payConfirmScript, snapshotScript);
  }

  @Bean
  EventDelivery eventDelivery(KafkaTemplate<String, String> kafka, KafkaAdmin kafkaAdmin, StringRedisTemplate redis,
      MeterRegistry meters) {
    kafka.setKafkaAdmin(kafkaAdmin); // set now, so the warm-up before traffic can fetch the cluster id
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
  PaymentService paymentService(RedisHoldStore holds, MockPaymentProvider provider, Refunds refunds,
      EventDelivery events, TokenSigner signer, WebhookSignature webhookSignature, Clock clock,
      OrderProperties properties, MeterRegistry meters) {
    return new PaymentService(holds, provider, refunds, events, signer, webhookSignature, clock, properties.price(),
        properties.holdTtl(), meters);
  }

  @Bean
  Sweeper sweeper(RedisHoldStore holds, EventDelivery events, Clock clock) {
    return new Sweeper(holds, events, clock);
  }

  @Bean
  JdbcRecordStore recordStore(JdbcClient jdbc, PlatformTransactionManager transactions, Clock clock) {
    return new JdbcRecordStore(jdbc, new TransactionTemplate(transactions), clock);
  }

  @Bean
  EventRecorder eventRecorder(JdbcRecordStore records, MeterRegistry meters) {
    return new EventRecorder(records, meters);
  }

  @Bean
  Refunds refunds(MockPaymentProvider provider, EventDelivery events, Clock clock, MeterRegistry meters) {
    return new Refunds(provider, events, clock, meters);
  }

  @Bean
  Reconciler reconciler(RedisHoldStore holds, JdbcRecordStore records, EventRecorder recorder, Sweeper sweeper,
      MockPaymentProvider provider, Refunds refunds, Clock clock, OrderProperties properties, MeterRegistry meters) {
    return new Reconciler(holds, records, recorder, sweeper, provider, refunds, clock, properties.saleStock(),
        meters);
  }
}
