package com.nightim.message.recall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.message.conversation.cache.GroupMemberCache;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.message.mq.MessageEventPublisher;
import com.nightim.message.recall.dto.RecallOutcome;
import com.nightim.message.recall.service.MessageRecallEventService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MessageRecallEventServiceTest {

  private static final long TENANT_ID = 1L;
  private static final long CONVERSATION_ID = 200L;
  private static final long SENDER_ID = 10L;

  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final GroupMemberCache groupMemberCache = mock(GroupMemberCache.class);
  private final MessageEventPublisher publisher = mock(MessageEventPublisher.class);
  private final MessageRecallEventService service =
      new MessageRecallEventService(conversationMapper, groupMemberCache, publisher);

  @Test
  void groupRecallTargetsAllCurrentMembers() {
    when(conversationMapper.selectConversationType(TENANT_ID, CONVERSATION_ID)).thenReturn("GROUP");
    when(groupMemberCache.getMemberIds(TENANT_ID, CONVERSATION_ID)).thenReturn(List.of(10L, 11L));

    service.publish(outcome());

    MessageRecalledEvent event = published();
    assertThat(event.eventId()).isEqualTo("m-1|R|1000");
    assertThat(event.conversationType()).isEqualTo("GROUP");
    assertThat(event.targetMemberIds()).containsExactly(10L, 11L);
    assertThat(event.operatorMemberId()).isEqualTo(SENDER_ID);
  }

  @Test
  void singleRecallIncludesSenderForMultiDeviceEcho() {
    when(conversationMapper.selectConversationType(TENANT_ID, CONVERSATION_ID))
        .thenReturn("SINGLE");
    when(conversationMapper.selectRecipientMemberIds(TENANT_ID, CONVERSATION_ID, SENDER_ID))
        .thenReturn(List.of(11L));

    service.publish(outcome());

    assertThat(published().targetMemberIds()).containsExactly(10L, 11L);
  }

  @Test
  void missingConversationSkipsPublish() {
    when(conversationMapper.selectConversationType(TENANT_ID, CONVERSATION_ID)).thenReturn(null);

    service.publish(outcome());

    verify(publisher, never())
        .publish(org.mockito.ArgumentMatchers.any(MessageRecalledEvent.class));
  }

  private MessageRecalledEvent published() {
    ArgumentCaptor<MessageRecalledEvent> captor =
        ArgumentCaptor.forClass(MessageRecalledEvent.class);
    verify(publisher).publish(captor.capture());
    return captor.getValue();
  }

  private static RecallOutcome outcome() {
    return new RecallOutcome(
        TENANT_ID, "m-1", CONVERSATION_ID, 3L, SENDER_ID, SENDER_ID, 1000L, true);
  }
}
