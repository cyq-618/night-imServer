package com.nightim.dispatch.push;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RocketMQ 至少一次投递的进程内去重。按副本 ID 保留最近处理过的有限集合， 只防 Broker 重投导致同一进程重复推送；进程重启后的重复由客户端按 conversation +
 * seq 去重。 不引入 Redis 幂等状态机：实时推送允许丢失，由后续设备同步补齐。
 */
final class CopyDeduplicator {

  private final Map<String, Boolean> seen;

  /** 创建指定容量的去重集合。 */
  CopyDeduplicator(int capacity) {
    this.seen =
        new LinkedHashMap<>(1024, 0.75f, true) {
          /** 超过容量时移除最旧条目。 */
          @Override
          protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > capacity;
          }
        };
  }

  /** 首次出现的 copyId 返回 true 并记录；空值直接放行，重复返回 false。 */
  synchronized boolean markIfNew(String copyId) {
    if (copyId == null || copyId.isBlank()) {
      return true;
    }
    return seen.put(copyId, Boolean.TRUE) == null;
  }
}
