package com.nightim.message.search.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.search.config.MessageSearchProperties;
import com.nightim.message.search.dto.BulkIndexResult;
import com.nightim.message.search.dto.MessageReindexResult;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.dto.MessageSearchPage;
import com.nightim.message.search.dto.MessageSearchQuery;
import com.nightim.message.search.dto.MessageSearchRequest;
import com.nightim.message.search.store.MessageSearchStore;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/** 搜索编排：先把当前成员可搜索的会话范围收敛到 MySQL 的活跃成员关系， 再交给 ES 做关键词与组合过滤，避免把会话列表作为客户端参数直接透传。 */
@Service
public class MessageSearchService {

  private static final int MAX_KEYWORD_LENGTH = 200;
  private static final int MAX_REINDEX_BATCH = 500;

  private final MessageSearchStore store;
  private final MessageSearchIndexService indexService;
  private final MessageConversationMapper conversationMapper;
  private final ImMessageMapper messageMapper;
  private final MessageSearchProperties properties;
  private final ObjectMapper objectMapper;

  /** 创建搜索编排服务。 */
  public MessageSearchService(
      MessageSearchStore store,
      MessageSearchIndexService indexService,
      MessageConversationMapper conversationMapper,
      ImMessageMapper messageMapper,
      MessageSearchProperties properties,
      ObjectMapper objectMapper) {
    this.store = store;
    this.indexService = indexService;
    this.conversationMapper = conversationMapper;
    this.messageMapper = messageMapper;
    this.properties = properties;
    this.objectMapper = objectMapper;
  }

  /** 搜索入口：校验并规范化条件，把会话范围收敛到成员活跃会话后交给 ES。 */
  public MessageSearchPage search(long tenantId, long actorMemberId, MessageSearchRequest request) {
    if (tenantId <= 0 || actorMemberId <= 0 || request == null) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    String keyword = keyword(request.keyword());
    MessageType msgType = messageType(request.msgType());
    Long senderMemberId = positive(request.senderMemberId());
    Long startTime = epoch(request.startTime());
    Long endTime = epoch(request.endTime());
    if (startTime != null && endTime != null && startTime > endTime) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    if (keyword == null
        && senderMemberId == null
        && msgType == null
        && request.hasAttachment() == null
        && startTime == null
        && endTime == null) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    int limit = pageSize(request.limit());
    List<Object> searchAfter = cursor(request.cursor());

    List<Long> conversationIds = conversationIds(tenantId, actorMemberId, request.conversationId());
    if (conversationIds.isEmpty()) {
      return new MessageSearchPage(List.of(), null);
    }
    if (!store.available()) {
      throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "搜索服务不可用", null);
    }
    MessageSearchQuery query =
        new MessageSearchQuery(
            tenantId,
            conversationIds,
            keyword,
            senderMemberId,
            msgType == null ? null : msgType.name(),
            request.hasAttachment(),
            startTime,
            endTime,
            limit,
            searchAfter);
    return store.search(query);
  }

  /** 历史重建以会话为单位、按 seq 分批。调用方拿 hasMore 循环， 不能并发跳过 scannedThroughSeq，否则边界后的消息会漏索引。 */
  public MessageReindexResult reindex(
      long tenantId, long conversationId, Long afterSeq, Integer limit) {
    if (tenantId <= 0 || conversationId <= 0) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    long cursor = afterSeq == null ? 0L : afterSeq;
    if (cursor < 0) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    int batchSize = limit == null ? properties.reindexBatchSize() : limit;
    if (batchSize <= 0 || batchSize > MAX_REINDEX_BATCH) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    ConversationRow conversation = conversationMapper.selectActiveById(tenantId, conversationId);
    if (conversation == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }
    if (!store.available()) {
      throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "搜索服务不可用", null);
    }

    List<ImMessage> rows =
        messageMapper.selectAfterSeq(tenantId, conversationId, cursor, batchSize + 1);
    boolean hasMore = rows.size() > batchSize;
    List<ImMessage> page = hasMore ? rows.subList(0, batchSize) : rows;
    if (page.isEmpty()) {
      return new MessageReindexResult(0, 0, cursor, false);
    }
    List<MessageSearchDocument> documents =
        page.stream()
            .map(message -> indexService.document(message, conversation.getConversationType()))
            .toList();
    BulkIndexResult result = store.bulkIndex(documents);
    // 有失败时停在本批起点，调用方用原 afterSeq 重试，避免跳过未索引的消息。
    long lastSeq = page.get(page.size() - 1).getSeq();
    long scannedThroughSeq = result.failedCount() == 0 ? lastSeq : cursor;
    boolean more = hasMore || result.failedCount() > 0;
    return new MessageReindexResult(
        result.indexedCount(), result.failedCount(), scannedThroughSeq, more);
  }

  /** 未指定会话时收敛到成员全部活跃会话；指定时校验会话存在且请求者为成员。 */
  private List<Long> conversationIds(long tenantId, long actorMemberId, Long conversationId) {
    if (conversationId == null) {
      return conversationMapper.selectActiveConversationIds(tenantId, actorMemberId);
    }
    if (conversationId <= 0) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    ConversationRow conversation = conversationMapper.selectActiveById(tenantId, conversationId);
    if (conversation == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }
    if (conversationMapper.countMember(tenantId, conversationId, actorMemberId) == 0) {
      throw new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER);
    }
    return List.of(conversationId);
  }

  /** 解析分页大小，越界抛 40001。 */
  private int pageSize(Integer limit) {
    int size = limit == null ? properties.defaultPageSize() : limit;
    if (size <= 0 || size > properties.maxPageSize()) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return size;
  }

  /** 规范化关键词，空串归一为 null，超长抛 40001。 */
  private static String keyword(String value) {
    if (value == null) {
      return null;
    }
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    if (trimmed.length() > MAX_KEYWORD_LENGTH) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return trimmed;
  }

  /** 解析消息类型，非法值抛 40001。 */
  private static MessageType messageType(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return MessageType.valueOf(value.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
  }

  /** 校验正整数，非正抛 40001。 */
  private static Long positive(Long value) {
    if (value == null) {
      return null;
    }
    if (value <= 0) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return value;
  }

  /** 校验非负时间戳，负数抛 40001。 */
  private static Long epoch(Long value) {
    if (value == null) {
      return null;
    }
    if (value < 0) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return value;
  }

  /** 解码 Base64 游标，必须是三元数组，否则按非法参数拒绝。 */
  private List<Object> cursor(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      byte[] decoded = Base64.getUrlDecoder().decode(value);
      JsonNode node = objectMapper.readTree(decoded);
      if (!node.isArray() || node.size() != 3) {
        throw new IllegalArgumentException("invalid cursor");
      }
      return objectMapper.convertValue(node, new TypeReference<>() {});
    } catch (Exception e) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
  }
}
