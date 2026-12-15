package com.nightim.message.message.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.attachment.mapper.ImAttachmentMapper;
import com.nightim.message.attachment.service.AttachmentService;
import com.nightim.message.conversation.cache.GroupMemberCache;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.PersistedMessage;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.message.mq.MessageEventPublisher;
import com.nightim.message.message.mq.MessageMqProperties;
import com.nightim.message.metrics.MessagePerfMetrics;
import com.nightim.message.read.service.ConversationReadCursorService;
import com.nightim.message.search.service.MessageSearchIndexService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 验证发送编排、持久化与成员展开的阶段指标、事务同步记账与拒绝/跳过计数。 */
class MessageInstrumentationTest {

  @Test
  void asyncQueueWaitAndRejectedAreCounted() {
    ImMessageMapper messageMapper = mock(ImMessageMapper.class);
    MessagePersistenceService persistenceService = mock(MessagePersistenceService.class);
    MessageRecipientExpansionService expansionService =
        mock(MessageRecipientExpansionService.class);
    AttachmentService attachmentService = mock(AttachmentService.class);
    MessageSearchIndexService searchService = mock(MessageSearchIndexService.class);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    MessagePerfMetrics metrics = new MessagePerfMetrics(registry, true, 0);
    SendMessageCommand command = command("cmid-1");
    when(persistenceService.persist(eq(command), isNull()))
        .thenReturn(
            new PersistedMessage(
                message(), "SINGLE", new MessagePayload("hi", null, null, null, null, null)));

    new MessageSendService(
            messageMapper,
            persistenceService,
            expansionService,
            attachmentService,
            searchService,
            Runnable::run,
            metrics)
        .send(command);
    assertThat(
            registry
                .get("nightim.message.send.stage")
                .tag("stage", "async_queue_wait")
                .timer()
                .count())
        .isEqualTo(1);

    new MessageSendService(
            messageMapper,
            persistenceService,
            expansionService,
            attachmentService,
            searchService,
            task -> {
              throw new RejectedExecutionException("full");
            },
            metrics)
        .send(command);
    assertThat(registry.get("nightim.message.async.rejected").counter().count()).isEqualTo(1.0);
  }

  @Test
  void persistenceRecordsStagesAndCommitSynchronization() {
    ImMessageMapper messageMapper = mock(ImMessageMapper.class);
    MessageConversationMapper conversationMapper = mock(MessageConversationMapper.class);
    ImAttachmentMapper attachmentMapper = mock(ImAttachmentMapper.class);
    ConversationReadCursorService cursorService = mock(ConversationReadCursorService.class);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    MessagePerfMetrics metrics = new MessagePerfMetrics(registry, true, 0);
    when(conversationMapper.selectActiveForUpdate(anyLong(), anyLong()))
        .thenReturn(conversation(5L));
    when(conversationMapper.countMember(anyLong(), anyLong(), anyLong())).thenReturn(1);
    when(conversationMapper.updateLastSeq(anyLong(), anyLong(), anyLong())).thenReturn(1);
    when(messageMapper.insert(any(ImMessage.class))).thenReturn(1);

    TransactionSynchronizationManager.initSynchronization();
    try {
      MessagePersistenceService service =
          new MessagePersistenceService(
              messageMapper,
              conversationMapper,
              attachmentMapper,
              cursorService,
              new ObjectMapper(),
              metrics);
      service.persist(command("cmid-p"), null);
      assertThat(
              registry
                  .get("nightim.message.send.stage")
                  .tag("stage", "select_for_update")
                  .timer()
                  .count())
          .isEqualTo(1);
      assertThat(
              registry
                  .get("nightim.message.send.stage")
                  .tag("stage", "message_insert")
                  .timer()
                  .count())
          .isEqualTo(1);
      assertThat(
              registry
                  .get("nightim.message.send.stage")
                  .tag("stage", "read_cursor_update")
                  .timer()
                  .count())
          .isEqualTo(1);
      verify(cursorService).advance(eq(1L), eq(200L), eq(10L), anyLong());
      for (TransactionSynchronization sync :
          TransactionSynchronizationManager.getSynchronizations()) {
        sync.beforeCommit(false);
        sync.afterCommit();
        sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
      }
      assertThat(
              registry.get("nightim.message.send.stage").tag("stage", "tx_commit").timer().count())
          .isEqualTo(1);
      assertThat(
              registry
                  .get("nightim.message.tx.result")
                  .tag("result", "committed")
                  .counter()
                  .count())
          .isEqualTo(1.0);
    } finally {
      TransactionSynchronizationManager.clearSynchronization();
    }
  }

  @Test
  void expansionRecordsMemberAndPublishStagesAndSkippedWhenDisabled() {
    MessageConversationMapper conversationMapper = mock(MessageConversationMapper.class);
    GroupMemberCache cache = mock(GroupMemberCache.class);
    MessageEventPublisher publisher = mock(MessageEventPublisher.class);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    MessagePerfMetrics metrics = new MessagePerfMetrics(registry, true, 0);
    when(cache.getMemberIds(1L, 200L)).thenReturn(List.of(1L, 2L, 3L));

    new MessageRecipientExpansionService(
            conversationMapper,
            cache,
            publisher,
            new MessageMqProperties(true, null, null, null, null, 0, 200),
            metrics)
        .publishCopies(
            message(),
            "GROUP",
            new MessagePayload("hi", null, null, null, null, null),
            command("cmid-e"));

    assertThat(
            registry
                .get("nightim.message.send.stage")
                .tag("stage", "member_expansion")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(
            registry.get("nightim.message.send.stage").tag("stage", "mq_publish").timer().count())
        .isEqualTo(1);
    verify(publisher).publish(any(com.nightim.common.event.MessageCreatedEvent.class));

    new MessageRecipientExpansionService(
            conversationMapper,
            cache,
            publisher,
            new MessageMqProperties(false, null, null, null, null, 0, 200),
            metrics)
        .publishCopies(
            message(),
            "GROUP",
            new MessagePayload("hi", null, null, null, null, null),
            command("cmid-e2"));
    assertThat(
            registry.get("nightim.message.mq.publish").tag("result", "skipped").counter().count())
        .isEqualTo(1.0);
    assertThat(
            registry.get("nightim.message.send.stage").tag("stage", "mq_publish").timer().count())
        .isEqualTo(1);
  }

  private static ConversationRow conversation(Long lastSeq) {
    ConversationRow row = new ConversationRow();
    row.setId(200L);
    row.setConversationType("SINGLE");
    row.setLastSeq(lastSeq);
    return row;
  }

  private static SendMessageCommand command(String clientMsgId) {
    return new SendMessageCommand(
        1L, 10L, "dev-1", 200L, clientMsgId, MessageType.TEXT, "hi", null, 0L);
  }

  private static ImMessage message() {
    ImMessage message = new ImMessage();
    message.setId(77L);
    message.setMessageUuid("uuid-1");
    message.setTenantId(1L);
    message.setConversationId(200L);
    message.setSeq(3L);
    message.setSenderMemberId(1L);
    message.setMsgType("TEXT");
    return message;
  }
}
