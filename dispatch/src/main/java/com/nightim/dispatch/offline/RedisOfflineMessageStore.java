package com.nightim.dispatch.offline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.offline.OfflineMessageKey;
import com.nightim.dispatch.config.DispatchProperties;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 离线副本的 Redis 实现：ZSET 成员是消息 JSON，score 是 seq。
 *
 * <p>追加时先按 score 覆盖同一 seq，再裁掉最旧的条目（单会话上限），最后重置 TTL； 删除按精确 seq 逐条移除，空 Key 直接删掉。脚本只操作单个 Key， 满足 Redis
 * Cluster 的 slot 约束，也能避免并发写与裁剪之间产生瞬态缺口。
 */
public class RedisOfflineMessageStore implements OfflineMessageStore {

  private static final DefaultRedisScript<Long> APPEND =
      script(
          """
            redis.call('ZREMRANGEBYSCORE', KEYS[1], ARGV[1], ARGV[1])
            redis.call('ZADD', KEYS[1], ARGV[1], ARGV[2])
            redis.call('ZREMRANGEBYRANK', KEYS[1], 0, ARGV[3])
            redis.call('PEXPIRE', KEYS[1], ARGV[4])
            return 1
            """);

  private static final DefaultRedisScript<Long> DELETE =
      script(
          """
            local removed = 0
            for i = 1, #ARGV do
                removed = removed + redis.call('ZREMRANGEBYSCORE', KEYS[1], ARGV[i], ARGV[i])
            end
            if redis.call('ZCARD', KEYS[1]) == 0 then
                redis.call('DEL', KEYS[1])
            end
            return removed
            """);

  private final StringRedisTemplate redis;
  private final ObjectMapper objectMapper;
  private final DispatchProperties.Offline properties;

  /** 创建 Redis 离线消息存储。 */
  public RedisOfflineMessageStore(
      StringRedisTemplate redis, ObjectMapper objectMapper, DispatchProperties.Offline properties) {
    this.redis = redis;
    this.objectMapper = objectMapper;
    this.properties = properties;
  }

  /** 序列化后写 ZSET：同一 seq 覆盖、按上限裁剪最旧条目，最后重置 TTL。 */
  @Override
  public void append(long tenantId, long memberId, String deviceId, OfflineMessage message) {
    String payload;
    try {
      payload = objectMapper.writeValueAsString(message);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot serialize offline message", e);
    }
    String keepFromRankStart = Integer.toString(-(properties.maxMessagesPerConversation() + 1));
    redis.execute(
        APPEND,
        List.of(
            OfflineMessageKey.of(
                tenantId, memberId, deviceId, parseConversationId(message.conversationId()))),
        Long.toString(message.seq()),
        payload,
        keepFromRankStart,
        Long.toString(properties.ttlMs()));
  }

  /** 按精确 seq 删除离线副本，删空后一并删 Key，返回实际删除条数。 */
  @Override
  public long delete(
      long tenantId, long memberId, String deviceId, long conversationId, List<Long> seqs) {
    if (seqs.isEmpty()) {
      return 0L;
    }
    Object[] args = seqs.stream().map(String::valueOf).toArray();
    Long removed =
        redis.execute(
            DELETE,
            List.of(OfflineMessageKey.of(tenantId, memberId, deviceId, conversationId)),
            args);
    return removed == null ? 0L : removed;
  }

  /** conversationId 非数字时抛异常，避免写入错误的 Key。 */
  private static long parseConversationId(String conversationId) {
    try {
      return Long.parseLong(conversationId);
    } catch (NumberFormatException e) {
      throw new IllegalStateException(
          "Offline message has non-numeric conversationId: " + conversationId, e);
    }
  }

  /** 编译返回 Long 的 Redis 脚本。 */
  private static DefaultRedisScript<Long> script(String source) {
    DefaultRedisScript<Long> script = new DefaultRedisScript<>();
    script.setScriptText(source);
    script.setResultType(Long.class);
    return script;
  }
}
