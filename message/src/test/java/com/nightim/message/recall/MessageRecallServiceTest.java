package com.nightim.message.recall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.recall.dto.RecallOutcome;
import com.nightim.message.recall.dto.RecallResultView;
import com.nightim.message.recall.dto.RecallSyncView;
import com.nightim.message.recall.service.MessageRecallEventService;
import com.nightim.message.recall.service.MessageRecallPersistenceService;
import com.nightim.message.recall.service.MessageRecallService;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.Test;

class MessageRecallServiceTest {

  private static final long TENANT_ID = 1L;
  private static final long MEMBER_ID = 10L;
  private static final long CONVERSATION_ID = 200L;

  private final MessageRecallPersistenceService persistenceService =
      mock(MessageRecallPersistenceService.class);
  private final MessageRecallEventService eventService = mock(MessageRecallEventService.class);
  private final ImMessageMapper messageMapper = mock(ImMessageMapper.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final com.nightim.message.search.service.MessageSearchIndexService searchIndexService =
      mock(com.nightim.message.search.service.MessageSearchIndexService.class);
  private final Executor directExecutor = Runnable::run;
  private final MessageRecallService service =
      new MessageRecallService(
          persistenceService,
          eventService,
          messageMapper,
          conversationMapper,
          new com.nightim.message.sync.MessageSyncProperties(2, 5, true),
          searchIndexService,
          directExecutor);

  @Test
  void publishesEventOnlyWhenMessageWasNewlyRecalled() {
    RecallOutcome outcome = outcome(true);
    when(persistenceService.recall(TENANT_ID, MEMBER_ID, "m-1")).thenReturn(outcome);

    RecallResultView result = service.recall(TENANT_ID, MEMBER_ID, "m-1");

    assertThat(result).isEqualTo(new RecallResultView("m-1", CONVERSATION_ID, 1000L));
    verify(eventService).publish(outcome);
  }

  @Test
  void idempotentRecallDoesNotPublishAgain() {
    RecallOutcome outcome = outcome(false);
    when(persistenceService.recall(TENANT_ID, MEMBER_ID, "m-1")).thenReturn(outcome);

    RecallResultView result = service.recall(TENANT_ID, MEMBER_ID, "m-1");

    assertThat(result.recalledAt()).isEqualTo(1000L);
    verifyNoInteractions(eventService);
  }

  @Test
  void mapsRecallPageAndKeepsCursorWhenPageNotFull() {
    stubActiveConversation();
    when(messageMapper.selectRecallsAfter(anyLong(), anyLong(), any(), anyInt()))
        .thenReturn(List.of(message("m-1", 1L, 1000L), message("m-2", 2L, 2000L)));

    RecallSyncView view = service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 500L, null);

    assertThat(view.conversationId()).isEqualTo(CONVERSATION_ID);
    assertThat(view.scannedThroughRecalledAt()).isEqualTo(2000L);
    assertThat(view.items()).extracting(item -> item.messageId()).containsExactly("m-1", "m-2");
    assertThat(view.items()).extracting(item -> item.recalledAt()).containsExactly(1000L, 2000L);
  }

  @Test
  void fullRecallPageRewindsCursorOneMillisecondForSameMillisecondTies() {
    stubActiveConversation();
    when(messageMapper.selectRecallsAfter(anyLong(), anyLong(), any(), anyInt()))
        .thenReturn(
            List.of(
                message("m-1", 1L, 1000L), message("m-2", 2L, 2000L), message("m-3", 3L, 2000L)));

    RecallSyncView view = service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, 2);

    assertThat(view.items()).extracting(item -> item.messageId()).containsExactly("m-1", "m-2");
    assertThat(view.scannedThroughRecalledAt()).isEqualTo(1999L);
  }

  @Test
  void fullPageOfSameMillisecondAdvancesCursorToAvoidInfiniteLoop() {
    stubActiveConversation();
    when(messageMapper.selectRecallsAfter(anyLong(), anyLong(), any(), anyInt()))
        .thenReturn(
            List.of(
                message("m-1", 1L, 2000L), message("m-2", 2L, 2000L), message("m-3", 3L, 2000L)));

    RecallSyncView view = service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, 2);

    assertThat(view.items()).extracting(item -> item.messageId()).containsExactly("m-1", "m-2");
    assertThat(view.scannedThroughRecalledAt()).isEqualTo(2000L);
  }

  @Test
  void emptyRecallPageKeepsCursor() {
    stubActiveConversation();
    when(messageMapper.selectRecallsAfter(anyLong(), anyLong(), any(), anyInt()))
        .thenReturn(List.of());

    RecallSyncView view = service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 1234L, null);

    assertThat(view.items()).isEmpty();
    assertThat(view.scannedThroughRecalledAt()).isEqualTo(1234L);
  }

  @Test
  void rejectsInvalidRecallCursorAndPageSize() {
    stubActiveConversation();

    assertBusinessError(
        () -> service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, -1L, null), 40001);
    assertBusinessError(
        () -> service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, 0), 40001);
    assertBusinessError(
        () -> service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, 6), 40001);
    verifyNoInteractions(messageMapper);
  }

  @Test
  void rejectsRecallSyncForMissingConversationOrNonMember() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID)).thenReturn(null);
    assertBusinessError(
        () -> service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, null), 40401);

    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation());
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(0);
    assertBusinessError(
        () -> service.listRecalls(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, null), 40302);
    verifyNoInteractions(messageMapper);
  }

  private void stubActiveConversation() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation());
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(1);
  }

  private static ConversationRow conversation() {
    ConversationRow row = new ConversationRow();
    row.setId(CONVERSATION_ID);
    row.setConversationType("GROUP");
    row.setLastSeq(10L);
    return row;
  }

  private static RecallOutcome outcome(boolean newlyRecalled) {
    return new RecallOutcome(
        TENANT_ID, "m-1", CONVERSATION_ID, 3L, MEMBER_ID, MEMBER_ID, 1000L, newlyRecalled);
  }

  private static ImMessage message(String uuid, long seq, long recalledAtMillis) {
    ImMessage message = new ImMessage();
    message.setId(seq);
    message.setMessageUuid(uuid);
    message.setTenantId(TENANT_ID);
    message.setConversationId(CONVERSATION_ID);
    message.setSeq(seq);
    message.setSenderMemberId(MEMBER_ID);
    message.setRecalledByMemberId(MEMBER_ID);
    message.setRecalledAt(
        LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(recalledAtMillis), ZoneId.systemDefault()));
    return message;
  }

  private static void assertBusinessError(Runnable action, int expectedCode) {
    assertThatThrownBy(action::run)
        .isInstanceOf(BusinessException.class)
        .satisfies(
            ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(expectedCode));
  }
}
