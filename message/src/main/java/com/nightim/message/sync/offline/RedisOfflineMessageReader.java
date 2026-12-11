package com.nightim.message.sync.offline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.offline.OfflineMessageKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 读取 Dispatch 写入的离线 ZSET。缓存缺失、被裁剪、Redis 故障或条目损坏都只返回已有内容， 不抛给调用方：离线缓存是可丢快速路径，权威补齐始终走 MySQL。 */
public class RedisOfflineMessageReader implements OfflineMessageReader {

  private static final Logger log = LoggerFactory.getLogger(RedisOfflineMessageReader.class);

  private static final long WARN_INTERVAL_MS = 30_000L;

  private final StringRedisTemplate redisTemplate;
  private final ObjectMapper objectMapper;
  private final AtomicLong lastWarnAt = new AtomicLong();
  private final AtomicLong suppressedWarnings = new AtomicLong();

  /** 创建 Redis 离线副本读取器。 */
  public RedisOfflineMessageReader(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
    this.redisTemplate = redisTemplate;
    this.objectMapper = objectMapper;
  }

  /** 从离线 ZSET 读取指定 seq 之后的副本；Redis 故障或条目损坏只返回已有内容，不抛给调用方。 */
  @Override
  public List<OfflineMessage> read(
      long tenantId,
      long memberId,
      String deviceId,
      long conversationId,
      long afterSeq,
      int limit) {
    Set<String> payloads;
    try {
      payloads =
          redisTemplate
              .opsForZSet()
              .rangeByScore(
                  OfflineMessageKey.of(tenantId, memberId, deviceId, conversationId),
                  (double) afterSeq + 1,
                  Double.POSITIVE_INFINITY,
                  0,
                  limit);
    } catch (RuntimeException e) {
      warnThrottled("read", tenantId, conversationId, e);
      return List.of();
    }
    if (payloads == null || payloads.isEmpty()) {
      return List.of();
    }
    List<OfflineMessage> messages = new ArrayList<>(payloads.size());
    for (String payload : payloads) {
      try {
        messages.add(objectMapper.readValue(payload, OfflineMessage.class));
      } catch (JsonProcessingException e) {
        // 不打印正文，只保留可定位的键与异常类型。
        warnThrottled("decode", tenantId, conversationId, e);
      }
    }
    return messages;
  }

  /** Redis 故障或脏数据按 30 秒窗口限流告警，避免重连风暴把日志打满。 */
  private void warnThrottled(
      String operation, long tenantId, long conversationId, Exception error) {
    long now = System.currentTimeMillis();
    long previous = lastWarnAt.get();
    if (now - previous >= WARN_INTERVAL_MS && lastWarnAt.compareAndSet(previous, now)) {
      long suppressed = suppressedWarnings.getAndSet(0);
      log.warn(
          "Offline message cache {} skipped: tenantId={}, conversationId={}, suppressed={}, error={}",
          operation,
          tenantId,
          conversationId,
          suppressed,
          error.toString());
    } else {
      suppressedWarnings.incrementAndGet();
    }
  }
}
