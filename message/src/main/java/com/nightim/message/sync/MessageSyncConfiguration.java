package com.nightim.message.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.sync.offline.OfflineMessageReader;
import com.nightim.message.sync.offline.RedisOfflineMessageReader;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
@EnableConfigurationProperties(MessageSyncProperties.class)
public class MessageSyncConfiguration {

  /** 装配离线消息读取器。 */
  @Bean
  public OfflineMessageReader offlineMessageReader(
      StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
    return new RedisOfflineMessageReader(redisTemplate, objectMapper);
  }
}
