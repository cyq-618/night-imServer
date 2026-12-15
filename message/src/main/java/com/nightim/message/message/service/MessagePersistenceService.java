package com.nightim.message.message.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.attachment.dto.AttachmentDescriptor;
import com.nightim.message.attachment.mapper.ImAttachmentMapper;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.dto.PersistedMessage;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.metrics.MessagePerfMetrics;
import com.nightim.message.read.service.ConversationReadCursorService;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 消息权威写入事务：锁会话序号行 -> 分配 seq -> 插入正文 -> 绑定附件 -> 更新 last_seq，全部同事务提交。
 * 事务内只做数据库操作，不发起任何网络调用；附件内容是否真实上传由对象存储在校验下载时兜底。
 */
@Service
public class MessagePersistenceService {

  private static final Logger log = LoggerFactory.getLogger(MessagePersistenceService.class);

  private final ImMessageMapper messageMapper;
  private final MessageConversationMapper conversationMapper;
  private final ImAttachmentMapper attachmentMapper;
  private final ConversationReadCursorService readCursorService;
  private final ObjectMapper objectMapper;
  private final MessagePerfMetrics perfMetrics;

  /** 创建消息持久化服务。 */
  public MessagePersistenceService(
      ImMessageMapper messageMapper,
      MessageConversationMapper conversationMapper,
      ImAttachmentMapper attachmentMapper,
      ConversationReadCursorService readCursorService,
      ObjectMapper objectMapper,
      MessagePerfMetrics perfMetrics) {
    this.messageMapper = messageMapper;
    this.conversationMapper = conversationMapper;
    this.attachmentMapper = attachmentMapper;
    this.readCursorService = readCursorService;
    this.objectMapper = objectMapper;
    this.perfMetrics = perfMetrics;
  }

  /** 单事务写权威正文：锁会话行分配 seq、校验成员、插入正文并条件绑定附件，任一步失败整体回滚。 返回正文与事务内读到的会话类型，供提交后展开扇出时直接使用。 */
  @Transactional
  public PersistedMessage persist(SendMessageCommand command, AttachmentDescriptor attachment) {
    registerCommitTimer();
    // 获取当前会话
    long selectStart = System.nanoTime();
    ConversationRow conversation =
        conversationMapper.selectActiveForUpdate(command.tenantId(), command.conversationId());
    long selectNanos = System.nanoTime() - selectStart;
    perfMetrics.recordStage(MessagePerfMetrics.Stage.SELECT_FOR_UPDATE, selectNanos);

    // 如果会话为空，抛出异常
    if (conversation == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }

    // 权限校验
    if (conversationMapper.countMember(
            command.tenantId(), command.conversationId(), command.senderMemberId())
        == 0) {
      throw new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER);
    }

    long seq = (conversation.getLastSeq() == null ? 0L : conversation.getLastSeq()) + 1;

    // 更新会话
    if (conversationMapper.updateLastSeq(command.tenantId(), command.conversationId(), seq) != 1) {
      throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
    }

    // 构建消息体
    ImMessage message = new ImMessage();
    message.setMessageUuid(UUID.randomUUID().toString());
    message.setTenantId(command.tenantId());
    message.setConversationId(command.conversationId());
    message.setSeq(seq);
    message.setSenderMemberId(command.senderMemberId());
    message.setClientMsgId(command.clientMsgId());
    message.setMsgType(command.type().name());
    // 事务内不做对象存储 HEAD；未真实上传时下载 URL 会由存储返回 404。
    long insertStart = System.nanoTime();
    MessagePayload payload = buildPayload(command.text(), attachment);
    message.setPayloadJson(serialize(payload));
    // 入库
    messageMapper.insert(message);
    long insertNanos = System.nanoTime() - insertStart;
    perfMetrics.recordStage(MessagePerfMetrics.Stage.MESSAGE_INSERT, insertNanos);

    if (attachment != null
        && attachmentMapper.bind(
                command.tenantId(),
                attachment.fileId(),
                command.senderMemberId(),
                command.conversationId(),
                message.getId())
            != 1) {
      // 并发发送或重复使用附件：抛异常回滚消息与 seq，file_id 不能被两条消息共用。
      throw new BusinessException(MessageErrorCode.ATTACHMENT_ALREADY_BOUND);
    }
    // 发送者本人显然已读自己的消息；推进水位，避免其其他设备因自己的消息产生红点。
    long cursorStart = System.nanoTime();
    readCursorService.advance(
        command.tenantId(), command.conversationId(), command.senderMemberId(), seq);
    long cursorNanos = System.nanoTime() - cursorStart;
    perfMetrics.recordStage(MessagePerfMetrics.Stage.READ_CURSOR_UPDATE, cursorNanos);
    tracePersist(
        message, conversation.getConversationType(), selectNanos, insertNanos, cursorNanos);
    return new PersistedMessage(message, conversation.getConversationType(), payload);
  }

  /** 注册事务提交耗时统计；beforeCommit 起算、afterCommit 记账，回滚单独计数。 */
  private void registerCommitTimer() {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          private long commitStartNanos;

          @Override
          public void beforeCommit(boolean readOnly) {
            commitStartNanos = System.nanoTime();
          }

          @Override
          public void afterCommit() {
            perfMetrics.recordStage(
                MessagePerfMetrics.Stage.TX_COMMIT, System.nanoTime() - commitStartNanos);
          }

          @Override
          public void afterCompletion(int status) {
            perfMetrics.txResult(status == STATUS_COMMITTED ? "committed" : "rolled_back");
          }
        });
  }

  /** 抽样记录单消息持久化阶段追踪日志；仅含定位与耗时字段，不含正文与 Token。 */
  private void tracePersist(
      ImMessage message,
      String conversationType,
      long selectNanos,
      long insertNanos,
      long cursorNanos) {
    if (!perfMetrics.trace().sampled("persist:" + message.getClientMsgId())) {
      return;
    }
    String copyId = message.getMessageUuid() + ("GROUP".equals(conversationType) ? "|G|0" : "|S|0");
    log.info(
        "PERF_TRACE svc=message phase=persist messageId={} seq={} copyId={} selectLockMs={} insertMs={} cursorMs={}",
        message.getId(),
        message.getSeq(),
        copyId,
        selectNanos / 1_000_000L,
        insertNanos / 1_000_000L,
        cursorNanos / 1_000_000L);
  }

  /** 构造正文或附件引用对象。 */
  private static MessagePayload buildPayload(String text, AttachmentDescriptor attachment) {
    return attachment == null
        ? new MessagePayload(text, null, null, null, null, null)
        : new MessagePayload(
            null,
            attachment.fileId(),
            attachment.fileName(),
            attachment.fileSize(),
            attachment.contentType(),
            attachment.checksum());
  }

  /** 序列化正文为 payload_json；序列化失败抛内部错误以回滚事务。 */
  private String serialize(MessagePayload payload) {
    try {
      return objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException e) {
      throw new BusinessException(
          CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.message(), e);
    }
  }
}
