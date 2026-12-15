package com.nightim.message.message.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.message.attachment.service.AttachmentService;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.SendAckStatus;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/**
 * 验证幂等判断不再依赖 MySQL 错误消息里的索引名。 修复前的实现用 {@code causeMessage.contains("uk_client_msg_id")} 区分唯一键，
 * 索引一旦重命名，真实的 client_msg_id 冲突会被误判为内部错误。
 */
class HiddenAssumptionsTest {

  private final ImMessageMapper messageMapper = mock(ImMessageMapper.class);
  private final MessagePersistenceService persistenceService =
      mock(MessagePersistenceService.class);
  private final MessageRecipientExpansionService expansionService =
      mock(MessageRecipientExpansionService.class);
  private final AttachmentService attachmentService = mock(AttachmentService.class);
  private final com.nightim.message.search.service.MessageSearchIndexService searchIndexService =
      mock(com.nightim.message.search.service.MessageSearchIndexService.class);
  private final MessageSendService service =
      new MessageSendService(
          messageMapper,
          persistenceService,
          expansionService,
          attachmentService,
          searchIndexService,
          Runnable::run,
          com.nightim.message.metrics.MessagePerfMetrics.noop());

  /**
   * 核心验证：索引被重命名（错误消息不再含 "uk_client_msg_id"）时， 只要回查 client_msg_id 能查到原消息，幂等重试仍返回 DUPLICATE，
   * 不再因索引名变化被误判为内部错误。
   */
  @Test
  void idempotencyNoLongerDependsOnIndexName() {
    SendMessageCommand command =
        new SendMessageCommand(
            1L, 10L, "dev-1", 200L, "cmid-1", MessageType.TEXT, "hello", null, 0L);
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null, persisted(999L, 88L));
    // 索引被重命名为 uk_cmid，错误消息里没有 "uk_client_msg_id"。
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(
            new DuplicateKeyException("Duplicate entry 'cmid-1' for key 'im_message.uk_cmid'"));

    var result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.DUPLICATE);
    assertThat(result.seq()).isZero();
  }

  /** 其他唯一键（如会话 seq）冲突：回查 client_msg_id 查不到，仍按内部错误拒绝，不误判为幂等。 */
  @Test
  void otherUniqueKeyConflictStillRejected() {
    SendMessageCommand command =
        new SendMessageCommand(
            1L, 10L, "dev-1", 200L, "cmid-1", MessageType.TEXT, "hello", null, 0L);
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(
            new DuplicateKeyException(
                "Duplicate entry '1-200-7' for key 'im_message.uk_tenant_conversation_seq'"));

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(50001));
  }

  private static ImMessage persisted(long id, long seq) {
    ImMessage message = new ImMessage();
    message.setId(id);
    message.setTenantId(1L);
    message.setConversationId(200L);
    message.setSeq(seq);
    message.setSenderMemberId(10L);
    message.setClientMsgId("cmid-1");
    message.setMsgType("TEXT");
    return message;
  }
}
