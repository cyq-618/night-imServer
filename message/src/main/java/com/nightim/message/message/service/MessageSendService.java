package com.nightim.message.message.service;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.attachment.dto.AttachmentDescriptor;
import com.nightim.message.attachment.service.AttachmentService;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.PersistedMessage;
import com.nightim.message.message.dto.SendAckStatus;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.dto.SendMessageResult;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.search.service.MessageSearchIndexService;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionSystemException;

/**
 * 发送编排：幂等前置查询 -> 完整事务（由 MessagePersistenceService 承担）-> 冲突回滚后重新查幂等结果。 重试只针对明确回滚的死锁/锁等待，以及 COMMIT
 * 结果不确定；次数有上限，且始终复用原 client_msg_id。
 */
@Service
public class MessageSendService {

  private static final Logger log = LoggerFactory.getLogger(MessageSendService.class);

  private static final int MAX_TRANSACTION_ATTEMPTS = 2;
  private static final int MAX_TEXT_BYTES = 16 * 1024;
  private static final int MAX_CLIENT_MSG_ID_LENGTH = 64;
  private static final int MAX_DEVICE_ID_LENGTH = 64;
  private static final int MAX_FILE_ID_LENGTH = 36;

  private final ImMessageMapper messageMapper;
  private final MessagePersistenceService persistenceService;
  private final MessageRecipientExpansionService expansionService;
  private final AttachmentService attachmentService;
  private final MessageSearchIndexService searchIndexService;
  private final Executor messageEventExecutor;

  /** 创建消息发送服务。 */
  public MessageSendService(
      ImMessageMapper messageMapper,
      MessagePersistenceService persistenceService,
      MessageRecipientExpansionService expansionService,
      AttachmentService attachmentService,
      MessageSearchIndexService searchIndexService,
      @Qualifier("messageEventExecutor") Executor messageEventExecutor) {
    this.messageMapper = messageMapper;
    this.persistenceService = persistenceService;
    this.expansionService = expansionService;
    this.attachmentService = attachmentService;
    this.searchIndexService = searchIndexService;
    this.messageEventExecutor = messageEventExecutor;
  }

  /** 发送入口：先按 clientMsgId 查幂等，再走完整事务；只对死锁与提交结果不确定做有上限重试。 */
  public SendMessageResult send(SendMessageCommand command) {
    // 校验
    validate(command);

    // 唯一性校验
    ImMessage existing = messageMapper.selectByClientMsgId(command.clientMsgId());
    if (existing != null) {
      return duplicateOrConflict(existing, command);
    }

    // 幂等命中优先于附件状态：重试同一 clientMsgId 时附件可能已经 BOUND，仍应返回 DUPLICATE。
    AttachmentDescriptor attachment =
        command.type() == MessageType.TEXT
            ? null
            : attachmentService.requirePendingForSend(
                command.tenantId(), command.senderMemberId(), command.fileId());

    int attempt = 0;

    // 发消息重试
    while (true) {
      attempt++;
      try {

        // 消息持久化 + seq 分配
        PersistedMessage persisted = persistenceService.persist(command, attachment);
        ImMessage message = persisted.message();
        log.debug(
            "Message persisted: tenantId={}, conversationId={}, messageId={}, seq={}",
            command.tenantId(),
            command.conversationId(),
            message.getId(),
            message.getSeq());
        // 发 mq，在落库之后
        publishAfterCommit(message, persisted.conversationType(), command);
        return new SendMessageResult(
            SendAckStatus.OK,
            command.clientMsgId(),
            String.valueOf(message.getId()),
            String.valueOf(command.conversationId()),
            message.getSeq(),
            System.currentTimeMillis());
      } catch (DuplicateKeyException e) {
        if (!isClientMsgIdDuplicate(e)) {
          // 其他唯一键冲突不能误判为幂等重试。
          throw new BusinessException(
              CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.message(), e);
        }
        ImMessage original = messageMapper.selectByClientMsgId(command.clientMsgId());
        if (original == null) {
          throw new BusinessException(
              CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.message(), e);
        }
        return duplicateOrConflict(original, command);
      } catch (PessimisticLockingFailureException e) {
        // 同时覆盖锁等待超时(1205)与死锁(1213)：两者是兄弟异常，必须捕获父类。
        if (attempt >= MAX_TRANSACTION_ATTEMPTS) {
          throw new BusinessException(CommonErrorCode.INTERNAL_ERROR, "消息写入冲突，请稍后重试", e);
        }
        backoff();
      } catch (TransactionSystemException | DataAccessResourceFailureException e) {
        // COMMIT 结果不确定：先按 client_msg_id 查主库；查到视为已提交，查不到再用同一 ID 重试完整事务。
        ImMessage original;
        try {
          original = messageMapper.selectByClientMsgId(command.clientMsgId());
        } catch (RuntimeException queryFailure) {
          throw new BusinessException(
              CommonErrorCode.SERVICE_UNAVAILABLE,
              CommonErrorCode.SERVICE_UNAVAILABLE.message(),
              queryFailure);
        }
        if (original != null) {
          return duplicateOrConflict(original, command);
        }
        if (attempt >= MAX_TRANSACTION_ATTEMPTS) {
          throw new BusinessException(
              CommonErrorCode.SERVICE_UNAVAILABLE,
              CommonErrorCode.SERVICE_UNAVAILABLE.message(),
              e);
        }
        backoff();
      }
    }
  }

  /** 事务已提交后才异步展开副本并发布 MQ。发布失败或队列满只记录日志，不回滚消息、不影响 ACK。 搜索索引走独立串行线程池，ES 慢或不可用不会拖住 MQ 投递。 */
  private void publishAfterCommit(
      ImMessage message, String conversationType, SendMessageCommand command) {
    try {
      messageEventExecutor.execute(
          () -> {
            try {
              expansionService.publishCopies(message, conversationType, command);
            } catch (RuntimeException e) {
              log.warn(
                  "Post-commit message publish failed: tenantId={}, conversationId={}, messageId={}, error={}",
                  message.getTenantId(),
                  message.getConversationId(),
                  message.getId(),
                  e.toString());
            }
            try {
              searchIndexService.indexAfterCommit(message);
            } catch (RuntimeException e) {
              log.warn(
                  "Post-commit search index submit failed: tenantId={}, messageId={}, error={}",
                  message.getTenantId(),
                  message.getMessageUuid(),
                  e.toString());
            }
          });
    } catch (RejectedExecutionException e) {
      log.warn(
          "Post-commit message publish rejected: tenantId={}, conversationId={}, messageId={}",
          message.getTenantId(),
          message.getConversationId(),
          message.getId());
    }
  }

  /** 已有记录且租户与发送者一致时返回 DUPLICATE，否则视为 clientMsgId 被他人占用而拒绝。 */
  private SendMessageResult duplicateOrConflict(ImMessage existing, SendMessageCommand command) {
    if (existing.getTenantId() != null
        && existing.getTenantId() == command.tenantId()
        && existing.getSenderMemberId() != null
        && existing.getSenderMemberId() == command.senderMemberId()) {
      return new SendMessageResult(
          SendAckStatus.DUPLICATE,
          command.clientMsgId(),
          null,
          String.valueOf(command.conversationId()),
          0L,
          System.currentTimeMillis());
    }
    throw new BusinessException(MessageErrorCode.CLIENT_MSG_ID_CONFLICT);
  }

  /** 判断唯一键冲突是否来自 client_msg_id 索引。 */
  private static boolean isClientMsgIdDuplicate(DuplicateKeyException e) {
    String causeMessage = e.getMostSpecificCause().getMessage();
    return causeMessage != null && causeMessage.contains("uk_client_msg_id");
  }

  /** 重试前随机短退避。 */
  private static void backoff() {
    try {
      Thread.sleep(20L + ThreadLocalRandom.current().nextInt(30));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new BusinessException(
          CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.message(), e);
    }
  }

  /** 校验租户、成员、会话与 clientMsgId/deviceId，并按消息类型约束正文长度或附件必填。 */
  private static void validate(SendMessageCommand command) {
    if (command == null
        || command.tenantId() <= 0
        || command.senderMemberId() <= 0
        || command.conversationId() <= 0) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    String clientMsgId = command.clientMsgId();
    if (clientMsgId == null
        || clientMsgId.isBlank()
        || clientMsgId.length() > MAX_CLIENT_MSG_ID_LENGTH) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    String deviceId = command.deviceId();
    if (deviceId == null || deviceId.isBlank() || deviceId.length() > MAX_DEVICE_ID_LENGTH) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    if (command.type() == null) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    switch (command.type()) {
      case TEXT -> {
        if (command.fileId() != null && !command.fileId().isBlank()) {
          throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        String text = command.text();
        if (text == null || text.isEmpty()) {
          throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) {
          throw new BusinessException(CommonErrorCode.PAYLOAD_TOO_LARGE);
        }
      }
      case IMAGE, FILE, VOICE -> {
        String fileId = command.fileId();
        if (fileId == null || fileId.isBlank() || fileId.length() > MAX_FILE_ID_LENGTH) {
          throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        // 附件消息不携带文本正文；标题等信息由附件元数据提供。
        if (command.text() != null && !command.text().isEmpty()) {
          throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
      }
    }
  }
}
