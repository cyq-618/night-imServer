package com.nightim.message.read.mq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.read.mapper.ImMessageReadReceiptMapper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 已读攒批落库：按消息加行锁，把缓冲区的新读者合并进 read_members JSON。 一个事务内完成；重复读者由集合去重，不会重复写入。 */
@Service
public class ReadReceiptFlushService {

  private final ImMessageReadReceiptMapper receiptMapper;
  private final ObjectMapper objectMapper;

  /** 创建已读攒批落库服务。 */
  public ReadReceiptFlushService(
      ImMessageReadReceiptMapper receiptMapper, ObjectMapper objectMapper) {
    this.receiptMapper = receiptMapper;
    this.objectMapper = objectMapper;
  }

  /** 落库一批已读分组；失败抛出异常，由调用方把快照放回缓冲重试。 */
  @Transactional
  public void flush(List<ReadReceiptBuffer.Snapshot> snapshots) {
    for (ReadReceiptBuffer.Snapshot snapshot : snapshots) {
      for (var item : snapshot.messages().entrySet()) {
        merge(snapshot.tenantId(), item.getKey(), item.getValue());
      }
    }
  }

  /** 合并单条消息的新读者；没有新增时不写库。 */
  private void merge(long tenantId, long messageId, Set<Long> readers) {
    if (readers.isEmpty()) {
      return;
    }
    receiptMapper.insertIgnoreEmpty(tenantId, messageId);
    String json = receiptMapper.selectReadMembersForUpdate(tenantId, messageId);
    Set<String> merged = parse(json);
    boolean changed = false;
    for (Long reader : readers) {
      changed |= merged.add(String.valueOf(reader));
    }
    if (!changed) {
      return;
    }
    try {
      receiptMapper.updateReadMembers(tenantId, messageId, objectMapper.writeValueAsString(merged));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("serialize read_members failed", e);
    }
  }

  /** 解析已有 read_members，保持首次写入顺序。 */
  private Set<String> parse(String json) {
    if (json == null || json.isBlank()) {
      return new LinkedHashSet<>();
    }
    try {
      return new LinkedHashSet<>(
          objectMapper.readValue(json, new TypeReference<List<String>>() {}));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("parse read_members failed", e);
    }
  }
}
