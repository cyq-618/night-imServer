package com.nightim.message.read.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.read.dto.ReadReceiptItem;
import com.nightim.message.read.dto.ReadReceiptReportResult;
import com.nightim.message.read.dto.ReadReceiptView;
import com.nightim.message.read.mapper.ImMessageReadReceiptMapper;
import com.nightim.message.read.mapper.ReadReceiptFact;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 成员级已读回执。
 *
 * <p>每条消息一行，read_members JSON 数组保存已读成员 ID；重复上报不产生重复元素。 不保留逐用户 read_at；已读属于成员维度，不按设备区分。 客户端接收
 * ACK、推送写入、离线保存都不等于已读。
 */
@Service
public class ReadReceiptService {

  private static final int MAX_ITEMS = 200;

  private final ImMessageMapper messageMapper;
  private final MessageConversationMapper conversationMapper;
  private final ImMessageReadReceiptMapper receiptMapper;
  private final ConversationReadCursorService readCursorService;
  private final ObjectMapper objectMapper;

  /** 创建已读回执服务。 */
  public ReadReceiptService(
      ImMessageMapper messageMapper,
      MessageConversationMapper conversationMapper,
      ImMessageReadReceiptMapper receiptMapper,
      ConversationReadCursorService readCursorService,
      ObjectMapper objectMapper) {
    this.messageMapper = messageMapper;
    this.conversationMapper = conversationMapper;
    this.receiptMapper = receiptMapper;
    this.readCursorService = readCursorService;
    this.objectMapper = objectMapper;
  }

  /** 异步上报入口：跳过非法项、跨会话消息与发送者本人；剩余项按消息幂等追加成员。 */
  @Transactional
  public ReadReceiptReportResult report(
      long tenantId, long memberId, String conversationId, List<ReadReceiptItem> items) {
    long conversation = parseConversationId(conversationId);
    if (items.isEmpty()) {
      return new ReadReceiptReportResult(0, 0);
    }
    if (items.size() > MAX_ITEMS) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    ConversationRow conversationRow = conversationMapper.selectActiveById(tenantId, conversation);
    if (conversationRow == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }
    if (conversationMapper.countMember(tenantId, conversation, memberId) == 0) {
      throw new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER);
    }

    List<String> messageUuids = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (ReadReceiptItem item : items) {
      if (item.messageId() == null || item.messageId().isBlank() || item.seq() <= 0) {
        continue;
      }
      if (seen.add(item.messageId())) {
        messageUuids.add(item.messageId());
      }
    }
    if (messageUuids.isEmpty()) {
      return new ReadReceiptReportResult(0, 0);
    }

    Map<String, ImMessage> messages = new LinkedHashMap<>();
    for (ImMessage message : messageMapper.selectByMessageUuids(tenantId, messageUuids)) {
      messages.put(message.getMessageUuid(), message);
    }

    List<ReadReceiptFact> facts = new ArrayList<>(messageUuids.size());
    long maxReadSeq = 0L;
    for (String messageUuid : messageUuids) {
      ImMessage message = messages.get(messageUuid);
      if (message == null) {
        continue;
      }
      if (message.getConversationId() == null || message.getConversationId() != conversation) {
        continue;
      }
      // 发送者不能给自己的消息制造已读事实。
      if (message.getSenderMemberId() != null && message.getSenderMemberId() == memberId) {
        continue;
      }
      facts.add(new ReadReceiptFact(tenantId, message.getId(), memberId));
      if (message.getSeq() != null) {
        maxReadSeq = Math.max(maxReadSeq, message.getSeq());
      }
    }
    if (facts.isEmpty()) {
      return new ReadReceiptReportResult(0, 0);
    }
    int recorded = 0;
    for (ReadReceiptFact fact : facts) {
      int inserted =
          receiptMapper.insertIgnoreMember(
              fact.getTenantId(), fact.getMessageId(), fact.getRecipientMemberId());
      int appended =
          inserted > 0
              ? 0
              : receiptMapper.appendMemberIfAbsent(
                  fact.getTenantId(), fact.getMessageId(), fact.getRecipientMemberId());
      if (inserted > 0 || appended > 0) {
        recorded++;
      }
    }
    // 逐消息回执与水位同步推进：水位只服务未读/红点，精确已读仍以回执表为准。
    readCursorService.advance(tenantId, conversation, memberId, maxReadSeq);
    return new ReadReceiptReportResult(facts.size(), recorded);
  }

  /** 已读汇总：只返回已读人数与成员 ID，不推断未读、不返回逐用户时间。 未读集合需要发送时刻成员快照，当前未落库（设计禁止成员接收表）。 */
  public ReadReceiptView list(long tenantId, long memberId, String messageUuid) {
    ImMessage message = messageMapper.selectByMessageUuid(tenantId, messageUuid);
    if (message == null) {
      throw new BusinessException(MessageErrorCode.MESSAGE_NOT_FOUND);
    }
    if (conversationMapper.selectActiveById(tenantId, message.getConversationId()) == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }
    if (conversationMapper.countMember(tenantId, message.getConversationId(), memberId) == 0) {
      throw new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER);
    }
    List<String> memberIds =
        parseMemberIds(receiptMapper.selectReadMembers(tenantId, message.getId()));
    return new ReadReceiptView(memberIds.size(), memberIds);
  }

  /** 解析 read_members JSON 数组；空值按空列表处理，损坏数据按内部错误返回。 */
  private List<String> parseMemberIds(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      return objectMapper.readValue(json, new TypeReference<List<String>>() {});
    } catch (JsonProcessingException e) {
      throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
    }
  }

  /** 解析会话 ID，非正整数字符串抛 40001。 */
  private static long parseConversationId(String conversationId) {
    try {
      long parsed = Long.parseLong(conversationId);
      if (parsed <= 0) {
        throw new NumberFormatException("non-positive");
      }
      return parsed;
    } catch (NumberFormatException e) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
  }
}
