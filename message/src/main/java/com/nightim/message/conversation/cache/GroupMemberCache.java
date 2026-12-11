package com.nightim.message.conversation.cache;

import com.nightim.common.cache.GroupMemberCacheKey;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 群成员热点缓存（Cache Aside）。
 *
 * <p>缓存值包含全部成员（含发送者），发送者在展开副本时过滤；Core 在群成员变更事务提交后 删除同一个 Key。Redis 读失败、值损坏或缓存关闭时一律回源
 * MySQL，发送链路不因缓存故障中断。 TTL 只兜底失效失败与"回填覆盖删除"的竞态，不作为正常运行时的过期手段。
 */
public class GroupMemberCache {

  private static final Logger log = LoggerFactory.getLogger(GroupMemberCache.class);

  private static final long WARN_INTERVAL_MS = 30_000L;

  private final MessageConversationMapper conversationMapper;
  private final StringRedisTemplate redisTemplate;
  private final GroupMemberCacheProperties properties;
  private final AtomicLong lastWarnAt = new AtomicLong();
  private final AtomicLong suppressedWarnings = new AtomicLong();

  /** 创建群成员缓存。 */
  public GroupMemberCache(
      MessageConversationMapper conversationMapper,
      StringRedisTemplate redisTemplate,
      GroupMemberCacheProperties properties) {
    this.conversationMapper = conversationMapper;
    this.redisTemplate = redisTemplate;
    this.properties = properties;
  }

  /** 读群成员缓存，未命中或值损坏时回源 MySQL 并回填；Redis 故障直接回源不让发送链路中断。 */
  public List<Long> getMemberIds(long tenantId, long conversationId) {
    if (!properties.enabled()) {
      return selectFromDatabase(tenantId, conversationId);
    }
    String key = GroupMemberCacheKey.of(tenantId, conversationId);
    try {
      String cached = redisTemplate.opsForValue().get(key);
      if (cached != null) {
        List<Long> memberIds = decode(cached);
        if (memberIds != null) {
          return memberIds;
        }
        warnThrottled("decode", key, null);
      }
    } catch (RuntimeException e) {
      warnThrottled("read", key, e);
      return selectFromDatabase(tenantId, conversationId);
    }

    List<Long> memberIds = selectFromDatabase(tenantId, conversationId);
    if (!memberIds.isEmpty()) {
      try {
        redisTemplate
            .opsForValue()
            .set(key, encode(memberIds), Duration.ofMillis(properties.ttlMs()));
      } catch (RuntimeException e) {
        warnThrottled("write", key, e);
      }
    }
    return memberIds;
  }

  /** 从 MySQL 读取会话成员 ID。 */
  private List<Long> selectFromDatabase(long tenantId, long conversationId) {
    return conversationMapper.selectMemberIds(tenantId, conversationId);
  }

  /** 把成员 ID 列表编码为逗号分隔字符串。 */
  private static String encode(List<Long> memberIds) {
    StringBuilder value = new StringBuilder(memberIds.size() * 8);
    for (int i = 0; i < memberIds.size(); i++) {
      if (i > 0) {
        value.append(',');
      }
      value.append(memberIds.get(i));
    }
    return value.toString();
  }

  /** 返回 null 表示缓存值损坏，调用方回源并覆盖；空字符串不缓存，同样视为无效。 */
  private static List<Long> decode(String value) {
    if (value.isBlank()) {
      return null;
    }
    String[] parts = value.split(",");
    List<Long> memberIds = new ArrayList<>(parts.length);
    try {
      for (String part : parts) {
        memberIds.add(Long.parseLong(part));
      }
    } catch (NumberFormatException e) {
      return null;
    }
    return List.copyOf(memberIds);
  }

  /** Redis 故障时每 30 秒最多一条告警，避免缓存不可用期间按消息量刷日志。 */
  private void warnThrottled(String operation, String key, RuntimeException error) {
    long now = System.currentTimeMillis();
    long previous = lastWarnAt.get();
    if (now - previous >= WARN_INTERVAL_MS && lastWarnAt.compareAndSet(previous, now)) {
      long suppressed = suppressedWarnings.getAndSet(0);
      log.warn(
          "Group member cache {} failed, falling back: key={}, suppressed={}, error={}",
          operation,
          key,
          suppressed,
          error == null ? "malformed value" : error.toString());
    } else {
      suppressedWarnings.incrementAndGet();
    }
  }
}
