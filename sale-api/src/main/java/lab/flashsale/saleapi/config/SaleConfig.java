package lab.flashsale.saleapi.config;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import lab.flashsale.common.redis.LuaScripts;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.saleapi.adapter.KafkaEventSink;
import lab.flashsale.saleapi.adapter.RedisRetryList;
import lab.flashsale.saleapi.adapter.RedisStockGate;
import lab.flashsale.saleapi.service.EventDelivery;
import lab.flashsale.saleapi.service.SaleService;
import lab.flashsale.saleapi.service.SaleTerms;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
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
  EventDelivery eventDelivery(KafkaTemplate<String, String> kafka, StringRedisTemplate redis, MeterRegistry meters) {
    return new EventDelivery(new KafkaEventSink(kafka), new RedisRetryList(redis), meters);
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
