package com.nightim.message.message.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.message.conversation.cache.GroupMemberCache;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mq.MessageEventPublisher;
import com.nightim.message.message.mq.MessageMqProperties;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MessageRecipientExpansionServiceTest {

  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final GroupMemberCache groupMemberCache = mock(GroupMemberCache.class);
  private final MessageEventPublisher publisher = mock(MessageEventPublisher.class);
  private final MessageRecipientExpansionService service = newService(200);

  @Test
  void publishesGroupRecipientsAsSingleShard() {
    when(groupMemberCache.getMemberIds(1L, 200L)).thenReturn(List.of(10L, 11L, 12L));

    service.publishCopies(message(), "GROUP", textPayload(), command());

    ArgumentCaptor<MessageCreatedEvent> captor = ArgumentCaptor.forClass(MessageCreatedEvent.class);
    verify(publisher).publish(captor.capture());
    MessageCreatedEvent event = captor.getValue();
    assertThat(event.copyId()).isEqualTo("uuid-1|G|0");
    assertThat(event.targetMemberIds()).containsExactly(11L, 12L);
    // targetMemberId 保留片内第一个成员，供未升级的 Dispatch 消费。
    assertThat(event.targetMemberId()).isEqualTo(11L);
    assertThat(event.shardIndex()).isZero();
    assertThat(event.totalShards()).isEqualTo(1);
    assertThat(event.conversationType()).isEqualTo("GROUP");
    assertThat(event.senderMemberId()).isEqualTo(10L);
    assertThat(event.originDeviceId()).isEqualTo("dev-1");
    assertThat(event.seq()).isEqualTo(9L);
    assertThat(event.text()).isEqualTo("hello");
    assertThat(event.clientMsgId()).isEqualTo("cmid-1");
    verify(conversationMapper, never()).selectRecipientMemberIds(anyLong(), anyLong(), anyLong());
  }

  @Test
  void splitsLargeRecipientSetIntoShards() {
    when(groupMemberCache.getMemberIds(1L, 200L)).thenReturn(List.of(10L, 11L, 12L, 13L, 14L, 15L));

    newService(2).publishCopies(message(), "GROUP", textPayload(), command());

    ArgumentCaptor<MessageCreatedEvent> captor = ArgumentCaptor.forClass(MessageCreatedEvent.class);
    verify(publisher, times(3)).publish(captor.capture());
    List<MessageCreatedEvent> events = captor.getAllValues();
    assertThat(events)
        .extracting(MessageCreatedEvent::copyId)
        .containsExactly("uuid-1|G|0", "uuid-1|G|1", "uuid-1|G|2");
    assertThat(events)
        .extracting(MessageCreatedEvent::targetMemberIds)
        .containsExactly(List.of(11L, 12L), List.of(13L, 14L), List.of(15L));
    assertThat(events)
        .extracting(MessageCreatedEvent::targetMemberId)
        .containsExactly(11L, 13L, 15L);
    assertThat(events).extracting(MessageCreatedEvent::shardIndex).containsExactly(0, 1, 2);
    assertThat(events).extracting(MessageCreatedEvent::totalShards).containsOnly(3);
  }

  @Test
  void publishesSingleCopyToPeer() {
    when(conversationMapper.selectRecipientMemberIds(1L, 200L, 10L)).thenReturn(List.of(22L));

    service.publishCopies(message(), "SINGLE", textPayload(), command());

    ArgumentCaptor<MessageCreatedEvent> captor = ArgumentCaptor.forClass(MessageCreatedEvent.class);
    verify(publisher).publish(captor.capture());
    assertThat(captor.getValue().copyId()).isEqualTo("uuid-1|S|0");
    assertThat(captor.getValue().targetMemberIds()).containsExactly(22L);
    assertThat(captor.getValue().targetMemberId()).isEqualTo(22L);
    assertThat(captor.getValue().conversationType()).isEqualTo("SINGLE");
    verifyNoInteractions(groupMemberCache);
  }

  @Test
  void doesNotPublishWhenConversationHasNoRecipients() {
    when(groupMemberCache.getMemberIds(1L, 200L)).thenReturn(List.of(10L));

    service.publishCopies(message(), "GROUP", textPayload(), command());

    verifyNoInteractions(publisher);
  }

  @Test
  void doesNotExpandWhenMqDisabled() {
    newService(false, 200).publishCopies(message(), "GROUP", textPayload(), command());

    verifyNoInteractions(conversationMapper, groupMemberCache, publisher);
  }

  @Test
  void publishesAttachmentMetadataFromCommittedPayload() {
    when(conversationMapper.selectRecipientMemberIds(1L, 200L, 10L)).thenReturn(List.of(22L));
    ImMessage message = message();
    message.setMsgType("IMAGE");
    message.setPayloadJson(
        """
                {"fileId":"file-1","fileName":"photo.png","fileSize":1024,
                 "contentType":"image/png","checksum":"sha256-abc"}
                """);
    SendMessageCommand command =
        new SendMessageCommand(
            1L, 10L, "dev-1", 200L, "cmid-1", MessageType.IMAGE, null, "file-1", 123L);

    service.publishCopies(message, "SINGLE", attachmentPayload(), command);

    ArgumentCaptor<MessageCreatedEvent> captor = ArgumentCaptor.forClass(MessageCreatedEvent.class);
    verify(publisher).publish(captor.capture());
    MessageCreatedEvent event = captor.getValue();
    assertThat(event.text()).isNull();
    assertThat(event.fileId()).isEqualTo("file-1");
    assertThat(event.fileName()).isEqualTo("photo.png");
    assertThat(event.fileSize()).isEqualTo(1024L);
    assertThat(event.contentType()).isEqualTo("image/png");
    assertThat(event.checksum()).isEqualTo("sha256-abc");
  }

  private MessageRecipientExpansionService newService(int shardSize) {
    return newService(true, shardSize);
  }

  private MessageRecipientExpansionService newService(boolean enabled, int shardSize) {
    return new MessageRecipientExpansionService(
        conversationMapper,
        groupMemberCache,
        publisher,
        new MessageMqProperties(enabled, null, null, null, null, 0, shardSize),
        com.nightim.message.metrics.MessagePerfMetrics.noop());
  }

  private static ImMessage message() {
    ImMessage message = new ImMessage();
    message.setId(500L);
    message.setMessageUuid("uuid-1");
    message.setTenantId(1L);
    message.setConversationId(200L);
    message.setSeq(9L);
    message.setSenderMemberId(10L);
    message.setClientMsgId("cmid-1");
    message.setMsgType("TEXT");
    message.setPayloadJson("{\"text\":\"hello\"}");
    return message;
  }

  private static SendMessageCommand command() {
    return new SendMessageCommand(
        1L, 10L, "dev-1", 200L, "cmid-1", MessageType.TEXT, "hello", null, 123L);
  }

  private static MessagePayload textPayload() {
    return new MessagePayload("hello", null, null, null, null, null);
  }

  private static MessagePayload attachmentPayload() {
    return new MessagePayload(null, "file-1", "photo.png", 1024L, "image/png", "sha256-abc");
  }
}
