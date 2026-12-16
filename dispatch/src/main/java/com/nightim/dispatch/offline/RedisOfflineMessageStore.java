package com.nightim.dispatch.offline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.offline.OfflineMessageKey;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.offline.OfflineCopy.Result;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 离线副本的 Redis 实现：ZSET 成员是消息 JSON，score 是 seq。
 *
 * <p>追加时先按 score 覆盖同一 seq，再裁掉最旧的条目（单会话上限），最后重置 TTL； 删除按精确 seq 逐条移除，空 Key 直接删掉。单机允许多键小批写入，Cluster
 * 只用单键脚本。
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

  // Redis 单机。每批共享 ARGV，单个设备异常也返回一个位置，不影响下一台。
  private static final DefaultRedisScript<List> BATCH_APPEND =
      new DefaultRedisScript<>(
          """
          local function append(key)
            redis.call('ZREMRANGEBYSCORE', key, ARGV[1], ARGV[1])
            redis.call('ZADD', key, ARGV[1], ARGV[2])
            redis.call('ZREMRANGEBYRANK', key, 0, ARGV[3])
            redis.call('PEXPIRE', key, ARGV[4])
          end
          local result = {}
          for i, key in ipairs(KEYS) do
            local ok = pcall(append, key)
            result[i] = ok and 1 or -1
          end
          return result
          """,
          List.class);
  private final int batchSize;
  private final StringRedisTemplate redis;
  private final ObjectMapper objectMapper;
  private final DispatchProperties.Offline properties;

  /** 创建 Redis 离线消息存储。 */
  public RedisOfflineMessageStore(
      StringRedisTemplate redis, ObjectMapper objectMapper, DispatchProperties.Offline properties) {
    this(redis, objectMapper, properties, 0);
  }

  public RedisOfflineMessageStore(
      StringRedisTemplate redis,
      ObjectMapper objectMapper,
      DispatchProperties.Offline properties,
      int batchSize) {
    this.batchSize = Math.max(0, Math.min(32, batchSize));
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

  @Override
  public boolean batched() {
    return batchSize > 0;
  }

  /** 每个分片只传输一次正文（超过 32 台时分批），不同正文或租户绝不混写。 */
  @Override
  public List<Result> appendBatch(List<OfflineCopy> requests) {
    if (!batched()) return OfflineMessageStore.super.appendBatch(requests);
    List<Result> outcomes = new ArrayList<>(requests.size());
    int from = 0;
    while (from < requests.size()) {
      OfflineCopy first = requests.get(from);
      int end = from + 1;
      while (end < requests.size()
          && first.tenantId() == requests.get(end).tenantId()
          && first.message() == requests.get(end).message()) end++;
      try {
        OfflineMessage message = first.message();
        String payload = objectMapper.writeValueAsString(message);
        long conversation = parseConversationId(message.conversationId());
        String trim = Integer.toString(-(properties.maxMessagesPerConversation() + 1));
        String ttl = Long.toString(properties.ttlMs());
        for (int offset = from; offset < end; offset += batchSize) {
          List<String> keys = new ArrayList<>(Math.min(end - offset, batchSize));
          for (int i = offset; i < Math.min(end, offset + batchSize); i++) {
            OfflineCopy c = requests.get(i);
            keys.add(OfflineMessageKey.of(c.tenantId(), c.memberId(), c.deviceId(), conversation));
          }
          writeKeys(keys, Long.toString(message.seq()), payload, trim, ttl, outcomes);
        }
      } catch (JsonProcessingException | RuntimeException invalid) {
        // 未提交的副本不能记录为成功，其他正文继续处理。
        while (outcomes.size() < end) outcomes.add(Result.FAILED);
      }
      from = end;
    }
    return outcomes;
  }

  private void writeKeys(
      List<String> keys,
      String score,
      String payload,
      String trim,
      String ttl,
      List<Result> outcomes) {
    List<?> replies;
    try {
      replies = redis.execute(BATCH_APPEND, keys, score, payload, trim, ttl);
    } catch (RuntimeException ex) {
      // 回包丢失时服务端可能已执行，不自动重放，防止复活已确认删除的副本。
      replies = null;
    }
    if (replies == null || replies.size() != keys.size()) {
      outcomes.addAll(Collections.nCopies(keys.size(), Result.UNKNOWN));
      return;
    }
    for (Object reply : replies) {
      outcomes.add(
          Long.valueOf(1).equals(reply)
              ? Result.SAVED
              : Long.valueOf(-1).equals(reply) ? Result.FAILED : Result.UNKNOWN);
    }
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
