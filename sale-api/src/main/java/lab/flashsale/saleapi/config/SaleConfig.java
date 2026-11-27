package lab.flashsale.saleapi.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.delivery.KafkaEventSink;
import lab.flashsale.common.delivery.RedisRetryList;
import lab.flashsale.common.redis.LuaScripts;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.saleapi.adapter.HttpOrderGateway;
import lab.flashsale.saleapi.adapter.RedisStockGate;
import lab.flashsale.saleapi.service.CheckoutService;
import lab.flashsale.saleapi.service.SaleService;
import lab.flashsale.saleapi.service.SaleTerms;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The composition root: the only place that picks adapters and wires services. */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(SaleProperties.class)
public class SaleConfig {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  TokenSigner tokenSigner(SaleProperties properties) {
    return new TokenSigner(properties.secret().getBytes(StandardCharsets.UTF_8));
  }

  @Bean
  @SuppressWarnings("rawtypes") // see RedisStockGate
  RedisScript<List> reserveScript() {
    return LuaScripts.load(new ClassPathResource("lua/reserve.lua"), List.class);
  }

  @Bean
  EventDelivery eventDelivery(KafkaTemplate<String, String> kafka, KafkaAdmin kafkaAdmin, StringRedisTemplate redis,
      MeterRegistry meters) {
    kafka.setKafkaAdmin(kafkaAdmin); // set now, so the warm-up before traffic can fetch the cluster id
    return new EventDelivery(new KafkaEventSink(kafka), new RedisRetryList(redis), meters);
  }

  /** How long a pay call waits for order-service before answering 503. */
  static final Duration ORDER_SERVICE_TIMEOUT = Duration.ofSeconds(5);

  @Bean
  CheckoutService checkoutService(TokenSigner signer, Clock clock, SaleProperties properties, MeterRegistry meters,
      Tracer tracer, Propagator propagator) {
    return new CheckoutService(
        new HttpOrderGateway(properties.orderServiceUrl(), ORDER_SERVICE_TIMEOUT, tracer, propagator), signer, clock,
        meters);
  }

  @Bean
  @SuppressWarnings("rawtypes")
  SaleService saleService(StringRedisTemplate redis, RedisScript<List> reserveScript, EventDelivery events,
      TokenSigner signer, Clock clock, SaleProperties properties, MeterRegistry meters) {
    var terms = new SaleTerms(properties.item(), properties.price(), properties.stock(), properties.holdTtl(),
        properties.startAt());
    return new SaleService(new RedisStockGate(redis, reserveScript), events, signer, clock, terms, meters);
  }
}
