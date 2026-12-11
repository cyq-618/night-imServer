package com.nightim.core.group.cache;

import com.nightim.common.cache.GroupMemberCacheKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 群成员变更后的缓存失效。 必须在数据库事务提交后删除 Key：事务内不清缓存，回滚时缓存仍然有效； 删除失败只告警，Message 侧 TTL（默认 60 秒）会兜底。 */
@Component
public class GroupMemberCacheEvictor {

  private static final Logger log = LoggerFactory.getLogger(GroupMemberCacheEvictor.class);

  private final StringRedisTemplate redisTemplate;

  /** 创建群成员缓存失效器。 */
  public GroupMemberCacheEvictor(StringRedisTemplate redisTemplate) {
    this.redisTemplate = redisTemplate;
  }

  /** 登记事务提交后再删群成员缓存；无事务时立即删除，避免回滚误清。 */
  public void evictAfterCommit(long tenantId, long conversationId) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            /** 事务提交后删除缓存。 */
            @Override
            public void afterCommit() {
              evict(tenantId, conversationId);
            }
          });
      return;
    }
    evict(tenantId, conversationId);
  }

  /** 删除指定会话的群成员缓存；失败只告警，由 Message 侧 TTL 兜底。 */
  private void evict(long tenantId, long conversationId) {
    String key = GroupMemberCacheKey.of(tenantId, conversationId);
    try {
      redisTemplate.delete(key);
    } catch (RuntimeException e) {
      log.warn("Group member cache eviction failed: key={}, error={}", key, e.toString());
    }
  }
}
