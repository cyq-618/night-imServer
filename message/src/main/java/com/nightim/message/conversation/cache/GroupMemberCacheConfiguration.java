package com.nightim.message.conversation.cache;

import com.nightim.message.conversation.mapper.MessageConversationMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
@EnableConfigurationProperties(GroupMemberCacheProperties.class)
public class GroupMemberCacheConfiguration {

  /** 装配群成员缓存。 */
  @Bean
  public GroupMemberCache groupMemberCache(
      MessageConversationMapper conversationMapper,
      StringRedisTemplate redisTemplate,
      GroupMemberCacheProperties properties) {
    return new GroupMemberCache(conversationMapper, redisTemplate, properties);
  }
}
