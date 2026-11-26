package lab.flashsale.waitingroom.config;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import lab.flashsale.common.redis.LuaScripts;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.waitingroom.adapter.RedisQueueStore;
import lab.flashsale.waitingroom.service.QueueService;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The composition root: the only place that picks adapters and wires services. */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(WaitingRoomProperties.class)
public class WaitingRoomConfig {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  TokenSigner tokenSigner(WaitingRoomProperties properties) {
    return new TokenSigner(properties.secret().getBytes(StandardCharsets.UTF_8));
  }

  @Bean
  RedisScript<Long> joinScript() {
    return LuaScripts.load(new ClassPathResource("lua/join.lua"), Long.class);
  }

  @Bean
  RedisScript<Long> admitScript() {
    return LuaScripts.load(new ClassPathResource("lua/admit.lua"), Long.class);
  }

  @Bean
  QueueService queueService(StringRedisTemplate redis, RedisScript<Long> joinScript, RedisScript<Long> admitScript,
      TokenSigner signer, Clock clock, WaitingRoomProperties p) {
    var store = new RedisQueueStore(redis, joinScript, admitScript);
    return new QueueService(store, signer, clock, p.admitPerSec(), p.accessTtl());
  }
}
