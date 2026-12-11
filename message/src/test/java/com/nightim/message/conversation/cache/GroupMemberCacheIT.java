package com.nightim.message.conversation.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.cache.GroupMemberCacheKey;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 真实 Redis 的群成员缓存用例。默认不执行；设置 NIGHT_IM_REDIS_HOST 后手动跑： NIGHT_IM_REDIS_HOST=... .\mvnw.cmd -pl
 * message -am test "-Dtest=GroupMemberCacheIT" "-Dsurefire.failIfNoSpecifiedTests=false"
 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class GroupMemberCacheIT {

  private static final long TTL_MS = 5_000;

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redisTemplate;
  private MessageConversationMapper conversationMapper;
  private GroupMemberCache cache;
  private long tenantId;
  private long conversationId;

  @BeforeEach
  void setUp() {
    RedisStandaloneConfiguration configuration =
        new RedisStandaloneConfiguration(
            System.getenv("NIGHT_IM_REDIS_HOST"),
            Integer.parseInt(System.getenv().getOrDefault("NIGHT_IM_REDIS_PORT", "6379")));
    String password = System.getenv("NIGHT_IM_REDIS_PASSWORD");
    if (password != null && !password.isBlank()) {
      configuration.setPassword(RedisPassword.of(password));
    }
    factory = new LettuceConnectionFactory(configuration);
    factory.afterPropertiesSet();
    redisTemplate = new StringRedisTemplate(factory);
    redisTemplate.afterPropertiesSet();
    conversationMapper = mock(MessageConversationMapper.class);
    cache =
        new GroupMemberCache(
            conversationMapper, redisTemplate, new GroupMemberCacheProperties(true, TTL_MS));
    tenantId = 900_000L + (System.nanoTime() % 100_000L);
    conversationId = 800_000L + (System.nanoTime() % 100_000L);
  }

  @AfterEach
  void tearDown() {
    if (redisTemplate != null) {
      redisTemplate.delete(GroupMemberCacheKey.of(tenantId, conversationId));
    }
    if (factory != null) {
      factory.destroy();
    }
  }

  @Test
  void secondReadHitsCacheAndInvalidationForcesRebuild() {
    when(conversationMapper.selectMemberIds(tenantId, conversationId))
        .thenReturn(List.of(11L, 12L), List.of(11L, 12L, 13L));

    assertThat(cache.getMemberIds(tenantId, conversationId)).containsExactly(11L, 12L);
    assertThat(cache.getMemberIds(tenantId, conversationId)).containsExactly(11L, 12L);
    verify(conversationMapper, times(1)).selectMemberIds(tenantId, conversationId);

    Long ttl =
        redisTemplate.getExpire(
            GroupMemberCacheKey.of(tenantId, conversationId), TimeUnit.MILLISECONDS);
    assertThat(ttl).isNotNull().isPositive().isLessThanOrEqualTo(TTL_MS);

    // 模拟 Core 在成员变更事务提交后删除 Key。
    redisTemplate.delete(GroupMemberCacheKey.of(tenantId, conversationId));

    assertThat(cache.getMemberIds(tenantId, conversationId)).containsExactly(11L, 12L, 13L);
    verify(conversationMapper, times(2)).selectMemberIds(tenantId, conversationId);
  }

  @Test
  void doesNotCacheEmptyMemberList() {
    when(conversationMapper.selectMemberIds(tenantId, conversationId)).thenReturn(List.of());

    assertThat(cache.getMemberIds(tenantId, conversationId)).isEmpty();
    assertThat(redisTemplate.hasKey(GroupMemberCacheKey.of(tenantId, conversationId))).isFalse();
  }
}
