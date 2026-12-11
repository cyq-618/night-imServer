package com.nightim.message.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.read.dto.ConversationReadCursorView;
import com.nightim.message.read.dto.ConversationUnreadView;
import com.nightim.message.read.mapper.ConversationReadCursorMapper;
import com.nightim.message.read.mapper.row.UnreadCursorRow;
import com.nightim.message.read.service.ConversationReadCursorService;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConversationReadCursorServiceTest {

  private static final long TENANT_ID = 1L;
  private static final long MEMBER_ID = 10L;
  private static final long CONVERSATION_ID = 200L;

  private final ConversationReadCursorMapper cursorMapper =
      mock(ConversationReadCursorMapper.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final ConversationReadCursorService service =
      new ConversationReadCursorService(cursorMapper, conversationMapper);

  @Test
  void computesUnreadFromConversationLastSeqAndMemberCursor() {
    when(cursorMapper.selectUnreadForMember(TENANT_ID, MEMBER_ID))
        .thenReturn(List.of(row(CONVERSATION_ID, 15L, 10L), row(201L, 7L, 7L), row(202L, 5L, 0L)));

    List<ConversationUnreadView> views = service.listUnread(TENANT_ID, MEMBER_ID);

    assertThat(views)
        .containsExactly(
            new ConversationUnreadView(CONVERSATION_ID, 15L, 10L, 5L, true),
            new ConversationUnreadView(201L, 7L, 7L, 0L, false),
            new ConversationUnreadView(202L, 5L, 0L, 5L, true));
  }

  @Test
  void markReadAdvancesCursorToConversationLastSeq() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation(15L));
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(1);

    ConversationReadCursorView view = service.markRead(TENANT_ID, MEMBER_ID, CONVERSATION_ID);

    assertThat(view).isEqualTo(new ConversationReadCursorView(CONVERSATION_ID, 15L));
    verify(cursorMapper).advance(TENANT_ID, CONVERSATION_ID, MEMBER_ID, 15L);
  }

  @Test
  void markReadRejectsUnknownConversation() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID)).thenReturn(null);

    assertThatThrownBy(() -> service.markRead(TENANT_ID, MEMBER_ID, CONVERSATION_ID))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40401));
    verify(cursorMapper, never()).advance(TENANT_ID, CONVERSATION_ID, MEMBER_ID, 15L);
  }

  @Test
  void markReadRejectsNonMember() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation(15L));
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(0);

    assertThatThrownBy(() -> service.markRead(TENANT_ID, MEMBER_ID, CONVERSATION_ID))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40302));
  }

  private static UnreadCursorRow row(long conversationId, long lastSeq, long lastReadSeq) {
    UnreadCursorRow row = new UnreadCursorRow();
    row.setConversationId(conversationId);
    row.setLastSeq(lastSeq);
    row.setLastReadSeq(lastReadSeq);
    return row;
  }

  private static ConversationRow conversation(long lastSeq) {
    ConversationRow row = new ConversationRow();
    row.setId(CONVERSATION_ID);
    row.setLastSeq(lastSeq);
    return row;
  }
}
