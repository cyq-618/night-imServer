package com.nightim.message.sync;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.sync.dto.ConversationSyncView;
import com.nightim.message.sync.dto.ConversationWatermarkView;
import com.nightim.message.sync.dto.OfflineCacheView;
import com.nightim.message.sync.dto.SyncMessageView;
import com.nightim.message.sync.offline.OfflineMessageReader;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 设备增量同步。游标由客户端按 device_id + conversation_id 持有：请求带 afterSeq， 服务端无状态地从 MySQL 权威正文返回可见消息，并给出已经完整扫描到的
 * scannedThroughSeq。
 *
 * <p>seq 允许跳号：客户端只能按 scannedThroughSeq 推进，不能因为可见 seq 不连续自行补拉。 服务端不创建
 * im_device_sync_cursor（设计文档中字段与索引仍待定案）。
 */
@Service
public class MessageSyncService {

  private static final Logger log = LoggerFactory.getLogger(MessageSyncService.class);

  private static final int MAX_DEVICE_ID_LENGTH = 64;

  private final ImMessageMapper messageMapper;
  private final MessageConversationMapper conversationMapper;
  private final ObjectMapper objectMapper;
  private final MessageSyncProperties properties;
  private final OfflineMessageReader offlineMessageReader;

  /** 创建设备增量同步服务。 */
  public MessageSyncService(
      ImMessageMapper messageMapper,
      MessageConversationMapper conversationMapper,
      ObjectMapper objectMapper,
      MessageSyncProperties properties,
      OfflineMessageReader offlineMessageReader) {
    this.messageMapper = messageMapper;
    this.conversationMapper = conversationMapper;
    this.objectMapper = objectMapper;
    this.properties = properties;
    this.offlineMessageReader = offlineMessageReader;
  }

  /** 当前成员的会话同步清单与权威水位。登录、重连和周期性水位检查都走这里。 */
  public List<ConversationWatermarkView> listWatermarks(long tenantId, long memberId) {
    return conversationMapper.selectActiveWatermarksForMember(tenantId, memberId).stream()
        .map(
            row ->
                new ConversationWatermarkView(
                    row.getId(),
                    row.getConversationType(),
                    row.getLastSeq() == null ? 0L : row.getLastSeq()))
        .toList();
  }

  /** 从权威正文做单会话增量同步。分页边界只推进到已经完整检查的位置： 页未满时推进到读取前的会话水位；页满时只推进到本页最后一条消息。 */
  public ConversationSyncView syncConversation(
      long tenantId, long memberId, long conversationId, Long afterSeq, Integer limit) {
    long cursor = cursor(afterSeq);
    int pageSize = pageSize(limit);
    ConversationRow conversation = requireConversation(tenantId, memberId, conversationId);
    long conversationLastSeq = lastSeq(conversation);

    if (cursor >= conversationLastSeq) {
      return new ConversationSyncView(
          conversationId,
          conversation.getConversationType(),
          conversationLastSeq,
          cursor,
          false,
          List.of());
    }

    List<ImMessage> rows =
        messageMapper.selectAfterSeq(tenantId, conversationId, cursor, pageSize + 1);
    boolean hasMore = rows.size() > pageSize;
    List<ImMessage> page = hasMore ? rows.subList(0, pageSize) : rows;

    long scannedThroughSeq = cursor;
    for (ImMessage message : page) {
      scannedThroughSeq = Math.max(scannedThroughSeq, message.getSeq());
    }
    if (!hasMore) {
      // 本轮已把读取前的整个水位范围扫描完；并发写入的新消息留给下一次水位检查。
      scannedThroughSeq = Math.max(scannedThroughSeq, conversationLastSeq);
    }

    List<SyncMessageView> messages = page.stream().map(this::toView).toList();
    return new ConversationSyncView(
        conversationId,
        conversation.getConversationType(),
        conversationLastSeq,
        scannedThroughSeq,
        hasMore,
        messages);
  }

  /** 离线缓存快速预览。先校验会话资格，再读设备维度 ZSET；缓存不完整或 Redis 故障时 返回空/部分内容，由权威增量同步补齐。 */
  public OfflineCacheView readOffline(
      long tenantId,
      long memberId,
      String deviceId,
      long conversationId,
      Long afterSeq,
      Integer limit) {
    if (deviceId == null || deviceId.isBlank() || deviceId.length() > MAX_DEVICE_ID_LENGTH) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    long cursor = cursor(afterSeq);
    int pageSize = pageSize(limit);
    requireConversation(tenantId, memberId, conversationId);

    if (!properties.offlineCacheEnabled()) {
      return new OfflineCacheView(conversationId, cursor, false, List.of());
    }

    var cached =
        offlineMessageReader.read(
            tenantId, memberId, deviceId, conversationId, cursor, pageSize + 1);
    boolean hasMore = cached.size() > pageSize;
    var page = hasMore ? cached.subList(0, pageSize) : cached;

    long cachedThroughSeq = cursor;
    for (var message : page) {
      cachedThroughSeq = Math.max(cachedThroughSeq, message.seq());
    }
    List<SyncMessageView> messages =
        page.stream()
            .map(
                message ->
                    new SyncMessageView(
                        message.messageId(),
                        message.conversationId(),
                        message.seq(),
                        message.senderMemberId(),
                        message.clientMsgId(),
                        message.msgType(),
                        message.text(),
                        message.fileId(),
                        message.fileName(),
                        message.fileSize(),
                        message.contentType(),
                        message.checksum(),
                        message.serverTimestamp(),
                        false,
                        null))
            .toList();
    return new OfflineCacheView(conversationId, cachedThroughSeq, hasMore, messages);
  }

  /** 校验会话存在且请求者为成员，否则抛出对应业务错误。 */
  private ConversationRow requireConversation(long tenantId, long memberId, long conversationId) {
    ConversationRow conversation = conversationMapper.selectActiveById(tenantId, conversationId);
    if (conversation == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }
    if (conversationMapper.countMember(tenantId, conversationId, memberId) == 0) {
      throw new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER);
    }
    return conversation;
  }

  /** 撤回消息只下发标识与 seq 占位，正文和附件引用不下发。 */
  private SyncMessageView toView(ImMessage message) {
    if (message.getRecalledAt() != null) {
      // 撤回后不再下发正文与附件引用，但保留消息标识和 seq 供客户端定位占位。
      return new SyncMessageView(
          message.getMessageUuid(),
          String.valueOf(message.getConversationId()),
          message.getSeq(),
          message.getSenderMemberId(),
          message.getClientMsgId(),
          message.getMsgType(),
          null,
          null,
          null,
          0L,
          null,
          null,
          epochMillis(message.getCreatedAt()),
          true,
          epochMillis(message.getRecalledAt()));
    }
    MessagePayload payload = payloadOf(message);
    return new SyncMessageView(
        message.getMessageUuid(),
        String.valueOf(message.getConversationId()),
        message.getSeq(),
        message.getSenderMemberId(),
        message.getClientMsgId(),
        message.getMsgType(),
        payload == null ? null : payload.text(),
        payload == null ? null : payload.fileId(),
        payload == null ? null : payload.fileName(),
        payload == null || payload.fileSize() == null ? 0L : payload.fileSize(),
        payload == null ? null : payload.contentType(),
        payload == null ? null : payload.checksum(),
        epochMillis(message.getCreatedAt()),
        false,
        null);
  }

  /** 单条正文损坏不应阻断整页同步；记录消息标识（不记录正文）并返回空内容。 */
  private MessagePayload payloadOf(ImMessage message) {
    try {
      return objectMapper.readValue(message.getPayloadJson(), MessagePayload.class);
    } catch (JsonProcessingException | IllegalArgumentException e) {
      log.warn(
          "Cannot parse message payload: messageId={}, error={}",
          message.getMessageUuid(),
          e.toString());
      return null;
    }
  }

  /** 解析同步游标，空值为 0，负数抛 40001。 */
  private static long cursor(Long afterSeq) {
    if (afterSeq == null) {
      return 0L;
    }
    if (afterSeq < 0) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return afterSeq;
  }

  /** 解析分页大小，未传用默认值，越界抛 40001。 */
  private int pageSize(Integer limit) {
    if (limit == null) {
      return properties.defaultPageSize();
    }
    if (limit <= 0 || limit > properties.maxPageSize()) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return limit;
  }

  /** 取会话最新 seq，空值按 0 处理。 */
  private static long lastSeq(ConversationRow conversation) {
    return conversation.getLastSeq() == null ? 0L : conversation.getLastSeq();
  }

  /** 把本地时间转换为毫秒时间戳，空值返回 0。 */
  private static long epochMillis(LocalDateTime time) {
    return time == null ? 0L : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
  }
}
