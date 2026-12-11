package com.nightim.message.read.mq;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** 已读事件进程内缓冲，按 (tenantId, senderId) 分组，组内按消息聚合读者。 只缓存消息 ID 与读者 ID；进程崩溃会丢失未 flush 的部分，客户端重试可补。 */
@Component
public class ReadReceiptBuffer {

  private final Map<String, Entry> entries = new ConcurrentHashMap<>();
  private final AtomicInteger size = new AtomicInteger();
  private final int maxEvents;

  /** 创建缓冲区。 */
  public ReadReceiptBuffer(ReadReceiptMqProperties properties) {
    this.maxEvents = properties.bufferMaxEvents();
  }

  /**
   * 添加一条已读事件。
   *
   * @return false 表示缓冲已满，调用方应丢弃并告警
   */
  public boolean add(long tenantId, long senderId, long messageId, long readerId) {
    if (size.get() >= maxEvents) {
      return false;
    }
    String key = tenantId + ":" + senderId;
    Entry entry = entries.computeIfAbsent(key, ignored -> new Entry(tenantId, senderId));
    synchronized (entry) {
      Set<Long> readers =
          entry.messages.computeIfAbsent(messageId, ignored -> new LinkedHashSet<>());
      if (readers.add(readerId)) {
        size.incrementAndGet();
      }
      return true;
    }
  }

  /** 取出创建时间早于 cutoff 的分组，并从缓冲移除。 */
  public List<Snapshot> drainExpired(long cutoffMillis) {
    List<Snapshot> result = new ArrayList<>();
    for (Map.Entry<String, Entry> item : entries.entrySet()) {
      Entry entry = item.getValue();
      if (entry.createdAt > cutoffMillis) {
        continue;
      }
      if (entries.remove(item.getKey(), entry)) {
        result.add(snapshot(entry));
      }
    }
    return result;
  }

  /** 取出全部分组，用于停机前落库。 */
  public List<Snapshot> drainAll() {
    List<Snapshot> result = new ArrayList<>();
    for (String key : new ArrayList<>(entries.keySet())) {
      Entry entry = entries.remove(key);
      if (entry != null) {
        result.add(snapshot(entry));
      }
    }
    return result;
  }

  /** flush 失败时把分组放回缓冲，等待下一轮重试。 */
  public void restore(List<Snapshot> snapshots) {
    for (Snapshot snapshot : snapshots) {
      String key = snapshot.tenantId() + ":" + snapshot.senderId();
      Entry entry =
          entries.computeIfAbsent(
              key, ignored -> new Entry(snapshot.tenantId(), snapshot.senderId()));
      synchronized (entry) {
        snapshot
            .messages()
            .forEach(
                (messageId, readers) -> {
                  Set<Long> target =
                      entry.messages.computeIfAbsent(messageId, ignored -> new LinkedHashSet<>());
                  for (Long reader : readers) {
                    if (target.add(reader)) {
                      size.incrementAndGet();
                    }
                  }
                });
      }
    }
  }

  /** 当前缓冲的已读事件数。 */
  public int size() {
    return size.get();
  }

  private Snapshot snapshot(Entry entry) {
    Map<Long, Set<Long>> messages = new LinkedHashMap<>();
    int removed;
    synchronized (entry) {
      removed = entry.messages.values().stream().mapToInt(Set::size).sum();
      entry.messages.forEach(
          (messageId, readers) -> messages.put(messageId, new LinkedHashSet<>(readers)));
    }
    size.addAndGet(-removed);
    return new Snapshot(entry.tenantId, entry.senderId, messages);
  }

  private static final class Entry {
    private final long tenantId;
    private final long senderId;
    private final long createdAt = System.currentTimeMillis();
    private final Map<Long, Set<Long>> messages = new LinkedHashMap<>();

    private Entry(long tenantId, long senderId) {
      this.tenantId = tenantId;
      this.senderId = senderId;
    }
  }

  /** 一次 flush 的分组：同一发送者的消息及其新增读者。 */
  public record Snapshot(long tenantId, long senderId, Map<Long, Set<Long>> messages) {}
}
