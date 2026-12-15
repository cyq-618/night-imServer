package com.nightim.message.message.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.error.BusinessException;
import com.nightim.message.attachment.dto.AttachmentDescriptor;
import com.nightim.message.attachment.mapper.ImAttachmentMapper;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.PersistedMessage;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.read.service.ConversationReadCursorService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MessagePersistenceServiceTest {

  private final ImMessageMapper messageMapper = mock(ImMessageMapper.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final ImAttachmentMapper attachmentMapper = mock(ImAttachmentMapper.class);
  private final ConversationReadCursorService readCursorService =
      mock(ConversationReadCursorService.class);
  private final MessagePersistenceService service =
      new MessagePersistenceService(
          messageMapper,
          conversationMapper,
          attachmentMapper,
          readCursorService,
          new ObjectMapper(),
          com.nightim.message.metrics.MessagePerfMetrics.noop());

  @Test
  void allocatesNextSeqAndUpdatesConversationInOneTransaction() {
    when(conversationMapper.selectActiveForUpdate(1L, 200L)).thenReturn(conversation(5L));
    when(conversationMapper.countMember(1L, 200L, 10L)).thenReturn(1);
    when(conversationMapper.updateLastSeq(1L, 200L, 6L)).thenReturn(1);
    stubInsertWithId(77L);

    PersistedMessage persisted = service.persist(command(), null);
    ImMessage message = persisted.message();

    assertThat(message.getId()).isEqualTo(77L);
    assertThat(message.getSeq()).isEqualTo(6L);
    assertThat(message.getTenantId()).isEqualTo(1L);
    assertThat(message.getConversationId()).isEqualTo(200L);
    assertThat(message.getSenderMemberId()).isEqualTo(10L);
    assertThat(message.getClientMsgId()).isEqualTo("cmid-1");
    assertThat(message.getMsgType()).isEqualTo("TEXT");
    assertThat(message.getMessageUuid()).hasSize(36);
    // 会话类型随持久化结果返回，扇出阶段不再回查会话表。
    assertThat(persisted.conversationType()).isEqualTo("SINGLE");
    verify(conversationMapper).updateLastSeq(1L, 200L, 6L);
    // 发送者本人已读自己的消息，避免其其他设备出现自己的未读红点。
    verify(readCursorService).advance(1L, 200L, 10L, 6L);
    ArgumentCaptor<ImMessage> captor = ArgumentCaptor.forClass(ImMessage.class);
    verify(messageMapper).insert(captor.capture());
    assertThat(captor.getValue().getPayloadJson()).isEqualTo("{\"text\":\"hello\"}");
    verify(attachmentMapper, never())
        .bind(any(Long.class), any(), any(Long.class), any(Long.class), any(Long.class));
  }

  @Test
  void bindsPendingAttachmentAndStoresOnlyReferenceInPayload() {
    when(conversationMapper.selectActiveForUpdate(1L, 200L)).thenReturn(conversation(5L));
    when(conversationMapper.countMember(1L, 200L, 10L)).thenReturn(1);
    when(conversationMapper.updateLastSeq(1L, 200L, 6L)).thenReturn(1);
    stubInsertWithId(77L);
    when(attachmentMapper.bind(1L, "file-1", 10L, 200L, 77L)).thenReturn(1);

    PersistedMessage persisted = service.persist(attachmentCommand(), attachment());

    assertThat(persisted.message().getMsgType()).isEqualTo("IMAGE");
    ArgumentCaptor<ImMessage> captor = ArgumentCaptor.forClass(ImMessage.class);
    verify(messageMapper).insert(captor.capture());
    assertThat(captor.getValue().getPayloadJson())
        .contains("\"fileId\":\"file-1\"")
        .contains("\"fileName\":\"photo.png\"")
        .contains("\"fileSize\":1024")
        .doesNotContain("\"text\"");
    verify(attachmentMapper).bind(1L, "file-1", 10L, 200L, 77L);
  }

  @Test
  void rejectsAttachmentAlreadyBoundByAnotherMessage() {
    when(conversationMapper.selectActiveForUpdate(1L, 200L)).thenReturn(conversation(5L));
    when(conversationMapper.countMember(1L, 200L, 10L)).thenReturn(1);
    when(conversationMapper.updateLastSeq(1L, 200L, 6L)).thenReturn(1);
    stubInsertWithId(77L);
    when(attachmentMapper.bind(1L, "file-1", 10L, 200L, 77L)).thenReturn(0);

    assertThatThrownBy(() -> service.persist(attachmentCommand(), attachment()))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40905));
  }

  @Test
  void startsAtSeqOneWhenConversationHasNoMessages() {
    when(conversationMapper.selectActiveForUpdate(1L, 200L)).thenReturn(conversation(null));
    when(conversationMapper.countMember(1L, 200L, 10L)).thenReturn(1);
    when(conversationMapper.updateLastSeq(1L, 200L, 1L)).thenReturn(1);

    PersistedMessage persisted = service.persist(command(), null);

    assertThat(persisted.message().getSeq()).isEqualTo(1L);
  }

  @Test
  void rejectsMissingConversationBeforeCheckingMembership() {
    when(conversationMapper.selectActiveForUpdate(1L, 200L)).thenReturn(null);

    assertThatThrownBy(() -> service.persist(command(), null))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40401));
    verify(conversationMapper, never())
        .countMember(any(Long.class), any(Long.class), any(Long.class));
    verify(messageMapper, never()).insert(any(ImMessage.class));
  }

  @Test
  void rejectsSenderOutsideConversation() {
    when(conversationMapper.selectActiveForUpdate(1L, 200L)).thenReturn(conversation(5L));
    when(conversationMapper.countMember(1L, 200L, 10L)).thenReturn(0);

    assertThatThrownBy(() -> service.persist(command(), null))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40302));
    verify(conversationMapper, never())
        .updateLastSeq(any(Long.class), any(Long.class), any(Long.class));
    verify(messageMapper, never()).insert(any(ImMessage.class));
  }

  @Test
  void doesNotInsertWhenLastSeqUpdateFails() {
    when(conversationMapper.selectActiveForUpdate(1L, 200L)).thenReturn(conversation(5L));
    when(conversationMapper.countMember(1L, 200L, 10L)).thenReturn(1);
    when(conversationMapper.updateLastSeq(1L, 200L, 6L)).thenReturn(0);

    assertThatThrownBy(() -> service.persist(command(), null))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(50001));
    verify(messageMapper, never()).insert(any(ImMessage.class));
  }

  private void stubInsertWithId(long id) {
    doAnswer(
            invocation -> {
              ImMessage message = invocation.getArgument(0);
              message.setId(id);
              return 1;
            })
        .when(messageMapper)
        .insert(any(ImMessage.class));
  }

  private static ConversationRow conversation(Long lastSeq) {
    ConversationRow row = new ConversationRow();
    row.setId(200L);
    row.setConversationType("SINGLE");
    row.setLastSeq(lastSeq);
    return row;
  }

  private static SendMessageCommand command() {
    return new SendMessageCommand(
        1L, 10L, "dev-1", 200L, "cmid-1", MessageType.TEXT, "hello", null, 0L);
  }

  private static SendMessageCommand attachmentCommand() {
    return new SendMessageCommand(
        1L, 10L, "dev-1", 200L, "cmid-1", MessageType.IMAGE, null, "file-1", 0L);
  }

  private static AttachmentDescriptor attachment() {
    return new AttachmentDescriptor("file-1", "photo.png", 1024L, "image/png", "sha256-abc");
  }
}
