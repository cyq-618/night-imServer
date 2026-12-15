package com.nightim.message.message.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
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
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionSystemException;

class MessageSendServiceTest {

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

  @Test
  void persistsNewMessageAndReturnsOkAck() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(persistenceService.persist(eq(command), isNull())).thenReturn(persistedResult(101L, 7L));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.OK);
    assertThat(result.clientMsgId()).isEqualTo("cmid-1");
    assertThat(result.messageId()).isEqualTo("101");
    assertThat(result.conversationId()).isEqualTo("200");
    assertThat(result.seq()).isEqualTo(7L);
    verify(persistenceService).persist(eq(command), isNull());
    verify(expansionService).publishCopies(any(ImMessage.class), eq("SINGLE"), any(), eq(command));
    verifyNoInteractions(attachmentService);
  }

  @Test
  void acceptsAttachmentTypeAndPassesDescriptorToPersistence() {
    SendMessageCommand command = attachmentCommand("cmid-1", "file-1");
    AttachmentDescriptor descriptor =
        new AttachmentDescriptor("file-1", "photo.png", 1024L, "image/png", "sha256-abc");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(attachmentService.requirePendingForSend(1L, 10L, "file-1")).thenReturn(descriptor);
    ImMessage image = persisted(102L, 8L);
    image.setMsgType("IMAGE");
    when(persistenceService.persist(command, descriptor))
        .thenReturn(new PersistedMessage(image, "SINGLE", null));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.OK);
    assertThat(result.messageId()).isEqualTo("102");
    verify(persistenceService).persist(command, descriptor);
    verify(expansionService).publishCopies(any(ImMessage.class), eq("SINGLE"), any(), eq(command));
  }

  @Test
  void duplicateRetryDoesNotRequireAttachmentToStillBePending() {
    SendMessageCommand command = attachmentCommand("cmid-1", "file-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(persisted(999L, 88L));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.DUPLICATE);
    assertThat(result.messageId()).isNull();
    verifyNoInteractions(attachmentService, persistenceService, expansionService);
  }

  @Test
  void returnsDuplicateWithoutLeakingOriginalIds() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(persisted(999L, 88L));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.DUPLICATE);
    assertThat(result.clientMsgId()).isEqualTo("cmid-1");
    assertThat(result.messageId()).isNull();
    assertThat(result.seq()).isZero();
    verifyNoInteractions(persistenceService, expansionService);
  }

  @Test
  void duplicateRetryStillMatchesWhenIdsExceedIntegerCacheRange() {
    // tenantId/senderMemberId 是 Long 包装类型，超 127 后用 == 比较引用会恒为 false；
    // 这里用真实大 ID 验证幂等命中依赖值相等而非引用相等。
    SendMessageCommand command =
        new SendMessageCommand(
            100001L, 100010L, "dev-1", 200L, "cmid-1", MessageType.TEXT, "hello", null, 0L);
    ImMessage existing = persisted(999L, 88L);
    existing.setTenantId(100001L);
    existing.setSenderMemberId(100010L);
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(existing);

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.DUPLICATE);
    assertThat(result.messageId()).isNull();
    assertThat(result.seq()).isZero();
    verifyNoInteractions(persistenceService, expansionService);
  }

  @Test
  void rejectsClientMsgIdOwnedByAnotherSender() {
    SendMessageCommand command = command("cmid-1");
    ImMessage existing = persisted(999L, 88L);
    existing.setSenderMemberId(99L);
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(existing);

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40901));
    verifyNoInteractions(persistenceService, expansionService);
  }

  @Test
  void treatsClientMsgIdUniqueConflictAsDuplicateAfterRollback() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null, persisted(999L, 88L));
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(
            new DuplicateKeyException(
                "Duplicate entry 'cmid-1' for key 'im_message.uk_client_msg_id'"));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.DUPLICATE);
    assertThat(result.messageId()).isNull();
    assertThat(result.seq()).isZero();
  }

  @Test
  void doesNotTreatOtherUniqueKeyConflictAsIdempotent() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(
            new DuplicateKeyException(
                "Duplicate entry '1-200-7' for key 'im_message.uk_tenant_conversation_seq'"));

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(50001));
  }

  @Test
  void retriesWholeTransactionOnceOnLockWaitTimeout() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(new CannotAcquireLockException("Lock wait timeout exceeded"))
        .thenReturn(persistedResult(102L, 8L));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.OK);
    assertThat(result.seq()).isEqualTo(8L);
    verify(persistenceService, times(2)).persist(eq(command), isNull());
  }

  @Test
  void retriesWholeTransactionOnceOnDeadlock() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    // MySQL 1213 由 Spring 映射为 DeadlockLoserDataAccessException，与 CannotAcquireLockException 是兄弟类。
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(
            new DeadlockLoserDataAccessException("Deadlock found when trying to get lock", null))
        .thenReturn(persistedResult(103L, 9L));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.OK);
    assertThat(result.seq()).isEqualTo(9L);
    verify(persistenceService, times(2)).persist(eq(command), isNull());
  }

  @Test
  void returnsRetryableErrorWhenLockConflictPersists() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(new CannotAcquireLockException("Lock wait timeout exceeded"));

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(
            ex -> {
              BusinessException businessException = (BusinessException) ex;
              assertThat(businessException.errorCode().code()).isEqualTo(50001);
              assertThat(businessException.errorCode().retryable()).isTrue();
            });
    verify(persistenceService, times(2)).persist(eq(command), isNull());
  }

  @Test
  void treatsCommitUncertaintyAsDuplicateWhenRecordExists() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null, persisted(999L, 88L));
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(new TransactionSystemException("Could not commit JDBC transaction"));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.DUPLICATE);
    assertThat(result.messageId()).isNull();
  }

  @Test
  void retriesSameIdWhenCommitUncertaintyAndNoRecord() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(persistenceService.persist(eq(command), isNull()))
        .thenThrow(new TransactionSystemException("Could not commit JDBC transaction"))
        .thenReturn(persistedResult(103L, 9L));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.OK);
    assertThat(result.messageId()).isEqualTo("103");
    verify(persistenceService, times(2)).persist(eq(command), isNull());
  }

  @Test
  void rejectsAttachmentMessageWithoutFileId() {
    SendMessageCommand command =
        new SendMessageCommand(1L, 10L, "dev-1", 200L, "cmid-1", MessageType.IMAGE, null, null, 0L);

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(messageMapper, persistenceService, attachmentService);
  }

  @Test
  void rejectsAttachmentMessageCarryingText() {
    SendMessageCommand command =
        new SendMessageCommand(
            1L, 10L, "dev-1", 200L, "cmid-1", MessageType.FILE, "caption", "file-1", 0L);

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(messageMapper, persistenceService, attachmentService);
  }

  @Test
  void rejectsTextMessageCarryingFileId() {
    SendMessageCommand command =
        new SendMessageCommand(
            1L, 10L, "dev-1", 200L, "cmid-1", MessageType.TEXT, "hello", "file-1", 0L);

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(messageMapper, persistenceService, attachmentService);
  }

  @Test
  void rejectsAttachmentOwnedByAnotherMemberBeforeWriting() {
    SendMessageCommand command = attachmentCommand("cmid-1", "file-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(attachmentService.requirePendingForSend(1L, 10L, "file-1"))
        .thenThrow(new BusinessException(MessageErrorCode.ATTACHMENT_FORBIDDEN));

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40305));
    verify(persistenceService, never()).persist(any(), any());
  }

  @Test
  void rejectsOversizedText() {
    SendMessageCommand command =
        new SendMessageCommand(
            1L,
            10L,
            "dev-1",
            200L,
            "cmid-1",
            MessageType.TEXT,
            "x".repeat(16 * 1024 + 1),
            null,
            0L);

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40002));
    verifyNoInteractions(messageMapper, persistenceService);
  }

  @Test
  void rejectsBlankClientMsgId() {
    SendMessageCommand command =
        new SendMessageCommand(1L, 10L, "dev-1", 200L, "  ", MessageType.TEXT, "hello", null, 0L);

    assertThatThrownBy(() -> service.send(command))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(messageMapper, persistenceService);
  }

  @Test
  void publishFailureDoesNotFailSend() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(persistenceService.persist(eq(command), isNull())).thenReturn(persistedResult(101L, 7L));
    org.mockito.Mockito.doThrow(new IllegalStateException("mq unavailable"))
        .when(expansionService)
        .publishCopies(any(ImMessage.class), eq("SINGLE"), any(), eq(command));

    SendMessageResult result = service.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.OK);
    assertThat(result.seq()).isEqualTo(7L);
  }

  @Test
  void publishRejectionDoesNotFailSend() {
    SendMessageCommand command = command("cmid-1");
    when(messageMapper.selectByClientMsgId("cmid-1")).thenReturn(null);
    when(persistenceService.persist(eq(command), isNull())).thenReturn(persistedResult(101L, 7L));
    MessageSendService rejectingService =
        new MessageSendService(
            messageMapper,
            persistenceService,
            expansionService,
            attachmentService,
            searchIndexService,
            task -> {
              throw new RejectedExecutionException("queue full");
            },
            com.nightim.message.metrics.MessagePerfMetrics.noop());

    SendMessageResult result = rejectingService.send(command);

    assertThat(result.status()).isEqualTo(SendAckStatus.OK);
    verifyNoInteractions(expansionService);
  }

  private static SendMessageCommand command(String clientMsgId) {
    return new SendMessageCommand(
        1L, 10L, "dev-1", 200L, clientMsgId, MessageType.TEXT, "hello", null, 0L);
  }

  private static SendMessageCommand attachmentCommand(String clientMsgId, String fileId) {
    return new SendMessageCommand(
        1L, 10L, "dev-1", 200L, clientMsgId, MessageType.IMAGE, null, fileId, 0L);
  }

  private static PersistedMessage persistedResult(long id, long seq) {
    return new PersistedMessage(persisted(id, seq), "SINGLE", null);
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
