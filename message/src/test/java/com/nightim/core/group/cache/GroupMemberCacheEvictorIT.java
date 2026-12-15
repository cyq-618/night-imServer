package com.nightim.core.group.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.cache.GroupMemberCacheKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 真实 Redis 的缓存失效用例。默认不执行；设置 NIGHT_IM_REDIS_HOST 后手动跑： NIGHT_IM_REDIS_HOST=... .\mvnw.cmd -pl core
 * -am test "-Dtest=GroupMemberCacheEvictorIT" "-Dsurefire.failIfNoSpecifiedTests=false"
 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class GroupMemberCacheEvictorIT {

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redisTemplate;
  private GroupMemberCacheEvictor evictor;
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
    evictor = new GroupMemberCacheEvictor(redisTemplate);
    tenantId = 910_000L + (System.nanoTime() % 100_000L);
    conversationId = 810_000L + (System.nanoTime() % 100_000L);
  }

  @AfterEach
  void tearDown() {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.clearSynchronization();
    }
    if (redisTemplate != null) {
      redisTemplate.delete(GroupMemberCacheKey.of(tenantId, conversationId));
    }
    if (factory != null) {
      factory.destroy();
    }
  }

  @Test
  void deletesKeyOnlyAfterCommit() {
    String key = GroupMemberCacheKey.of(tenantId, conversationId);
    redisTemplate.opsForValue().set(key, "11,12");
    TransactionSynchronizationManager.initSynchronization();

    evictor.evictAfterCommit(tenantId, conversationId);
    assertThat(redisTemplate.hasKey(key)).isTrue();

    for (TransactionSynchronization synchronization :
        TransactionSynchronizationManager.getSynchronizations()) {
      synchronization.afterCommit();
    }
    assertThat(redisTemplate.hasKey(key)).isFalse();
  }

  @Test
  void keepsKeyOnRollback() {
    String key = GroupMemberCacheKey.of(tenantId, conversationId);
    redisTemplate.opsForValue().set(key, "11,12");
    TransactionSynchronizationManager.initSynchronization();

    evictor.evictAfterCommit(tenantId, conversationId);
    for (TransactionSynchronization synchronization :
        TransactionSynchronizationManager.getSynchronizations()) {
      synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
    }
    assertThat(redisTemplate.hasKey(key)).isTrue();
  }
}
