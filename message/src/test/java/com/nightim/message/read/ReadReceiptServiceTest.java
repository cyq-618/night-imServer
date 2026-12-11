package com.nightim.message.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.error.BusinessException;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.read.dto.ReadReceiptItem;
import com.nightim.message.read.dto.ReadReceiptReportResult;
import com.nightim.message.read.dto.ReadReceiptView;
import com.nightim.message.read.mapper.ImMessageReadReceiptMapper;
import com.nightim.message.read.service.ConversationReadCursorService;
import com.nightim.message.read.service.ReadReceiptService;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReadReceiptServiceTest {

  private static final long TENANT_ID = 1L;
  private static final long MEMBER_ID = 10L;
  private static final long CONVERSATION_ID = 200L;

  private final ImMessageMapper messageMapper = mock(ImMessageMapper.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final ImMessageReadReceiptMapper receiptMapper = mock(ImMessageReadReceiptMapper.class);
  private final ConversationReadCursorService readCursorService =
      mock(ConversationReadCursorService.class);
  private final ReadReceiptService service =
      new ReadReceiptService(
          messageMapper, conversationMapper, receiptMapper, readCursorService, new ObjectMapper());

  @Test
  void recordsOnlyDedupedMessagesInConversationFromOtherMembers() {
    stubActiveConversation();
    when(messageMapper.selectByMessageUuids(TENANT_ID, List.of("m-1", "m-2", "m-3", "m-4", "m-6")))
        .thenReturn(
            List.of(
                message(101L, "m-1", CONVERSATION_ID, 11L),
                message(102L, "m-2", CONVERSATION_ID, MEMBER_ID),
                message(103L, "m-3", 201L, 12L),
                message(106L, "m-6", CONVERSATION_ID, 13L)));
    when(receiptMapper.insertIgnoreMember(TENANT_ID, 101L, MEMBER_ID)).thenReturn(1);
    when(receiptMapper.insertIgnoreMember(TENANT_ID, 106L, MEMBER_ID)).thenReturn(1);

    ReadReceiptReportResult result =
        service.report(
            TENANT_ID,
            MEMBER_ID,
            "200",
            List.of(
                item("m-1", 1L),
                item("m-1", 2L),
                item("m-2", 3L),
                item("m-3", 4L),
                item("m-4", 5L),
                item("", 6L),
                item("m-6", 0L),
                item("m-6", 7L)));

    assertThat(result.acceptedCount()).isEqualTo(2);
    assertThat(result.recordedCount()).isEqualTo(2);
    verify(receiptMapper).insertIgnoreMember(TENANT_ID, 101L, MEMBER_ID);
    verify(receiptMapper).insertIgnoreMember(TENANT_ID, 106L, MEMBER_ID);
    verify(receiptMapper, never()).appendMemberIfAbsent(anyLong(), anyLong(), anyLong());
  }

  @Test
  void appendsMemberWhenMessageReceiptRowAlreadyExists() {
    stubActiveConversation();
    when(messageMapper.selectByMessageUuids(TENANT_ID, List.of("m-1")))
        .thenReturn(List.of(message(101L, "m-1", CONVERSATION_ID, 11L)));
    when(receiptMapper.insertIgnoreMember(TENANT_ID, 101L, MEMBER_ID)).thenReturn(0);
    when(receiptMapper.appendMemberIfAbsent(TENANT_ID, 101L, MEMBER_ID)).thenReturn(1);

    ReadReceiptReportResult result =
        service.report(TENANT_ID, MEMBER_ID, "200", List.of(item("m-1", 1L)));

    assertThat(result.acceptedCount()).isEqualTo(1);
    assertThat(result.recordedCount()).isEqualTo(1);
    verify(receiptMapper).appendMemberIfAbsent(TENANT_ID, 101L, MEMBER_ID);
  }

  @Test
  void duplicateReportCountsAsNotRecorded() {
    stubActiveConversation();
    when(messageMapper.selectByMessageUuids(TENANT_ID, List.of("m-1")))
        .thenReturn(List.of(message(101L, "m-1", CONVERSATION_ID, 11L)));
    when(receiptMapper.insertIgnoreMember(TENANT_ID, 101L, MEMBER_ID)).thenReturn(0);
    when(receiptMapper.appendMemberIfAbsent(TENANT_ID, 101L, MEMBER_ID)).thenReturn(0);

    ReadReceiptReportResult result =
        service.report(TENANT_ID, MEMBER_ID, "200", List.of(item("m-1", 1L)));

    assertThat(result.acceptedCount()).isEqualTo(1);
    assertThat(result.recordedCount()).isZero();
  }

  @Test
  void advancesReadCursorToMaxSeqOfValidMessages() {
    stubActiveConversation();
    ImMessage first = message(101L, "m-1", CONVERSATION_ID, 11L);
    first.setSeq(11L);
    ImMessage second = message(102L, "m-2", CONVERSATION_ID, 12L);
    second.setSeq(12L);
    ImMessage own = message(103L, "m-3", CONVERSATION_ID, MEMBER_ID);
    own.setSeq(99L);
    when(messageMapper.selectByMessageUuids(TENANT_ID, List.of("m-1", "m-2", "m-3")))
        .thenReturn(List.of(first, second, own));

    service.report(
        TENANT_ID, MEMBER_ID, "200", List.of(item("m-1", 11L), item("m-2", 12L), item("m-3", 99L)));

    // 只推进对方消息的最大 seq；自己的消息不能把水位推到 99。
    verify(readCursorService).advance(TENANT_ID, CONVERSATION_ID, MEMBER_ID, 12L);
  }

  @Test
  void returnsZeroWhenAllItemsAreInvalid() {
    stubActiveConversation();

    ReadReceiptReportResult result =
        service.report(TENANT_ID, MEMBER_ID, "200", List.of(item("", 1L), item("m-1", 0L)));

    assertThat(result.acceptedCount()).isZero();
    assertThat(result.recordedCount()).isZero();
    verify(receiptMapper, never()).insertIgnoreMember(anyLong(), anyLong(), anyLong());
  }

  @Test
  void returnsZeroWhenNoReportedMessageExists() {
    stubActiveConversation();
    when(messageMapper.selectByMessageUuids(TENANT_ID, List.of("m-1"))).thenReturn(List.of());

    ReadReceiptReportResult result =
        service.report(TENANT_ID, MEMBER_ID, "200", List.of(item("m-1", 1L)));

    assertThat(result.acceptedCount()).isZero();
    assertThat(result.recordedCount()).isZero();
    verify(receiptMapper, never()).insertIgnoreMember(anyLong(), anyLong(), anyLong());
  }

  @Test
  void emptyItemsReturnsZeroWithoutLoadingConversation() {
    assertThat(service.report(TENANT_ID, MEMBER_ID, "200", List.of()))
        .isEqualTo(new ReadReceiptReportResult(0, 0));
    verifyNoInteractions(conversationMapper, messageMapper, receiptMapper);
  }

  @Test
  void rejectsInvalidConversationId() {
    assertThatThrownBy(() -> service.report(TENANT_ID, MEMBER_ID, "abc", List.of(item("m-1", 1L))))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(messageMapper, receiptMapper);
  }

  @Test
  void rejectsMoreThanTwoHundredItems() {
    List<ReadReceiptItem> items =
        java.util.stream.IntStream.rangeClosed(1, 201).mapToObj(i -> item("m-" + i, i)).toList();

    assertThatThrownBy(() -> service.report(TENANT_ID, MEMBER_ID, "200", items))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(messageMapper, receiptMapper);
  }

  @Test
  void rejectsReportToInactiveConversation() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID)).thenReturn(null);

    assertThatThrownBy(() -> service.report(TENANT_ID, MEMBER_ID, "200", List.of(item("m-1", 1L))))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40401));
    verifyNoInteractions(messageMapper, receiptMapper);
  }

  @Test
  void rejectsReportFromNonMember() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversationRow());
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(0);

    assertThatThrownBy(() -> service.report(TENANT_ID, MEMBER_ID, "200", List.of(item("m-1", 1L))))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40302));
    verifyNoInteractions(messageMapper, receiptMapper);
  }

  @Test
  void listsReceiptSummary() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(101L, "m-1", CONVERSATION_ID, 11L));
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversationRow());
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(1);
    when(receiptMapper.selectReadMembers(TENANT_ID, 101L)).thenReturn("[\"12\",\"13\"]");

    ReadReceiptView view = service.list(TENANT_ID, MEMBER_ID, "m-1");

    assertThat(view).isEqualTo(new ReadReceiptView(2, List.of("12", "13")));
  }

  @Test
  void listReturnsEmptyWhenNoReceiptRow() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(101L, "m-1", CONVERSATION_ID, 11L));
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversationRow());
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(1);
    when(receiptMapper.selectReadMembers(TENANT_ID, 101L)).thenReturn(null);

    ReadReceiptView view = service.list(TENANT_ID, MEMBER_ID, "m-1");

    assertThat(view).isEqualTo(new ReadReceiptView(0, List.of()));
  }

  @Test
  void listRejectsUnknownMessage() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "missing")).thenReturn(null);

    assertThatThrownBy(() -> service.list(TENANT_ID, MEMBER_ID, "missing"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40402));
    verifyNoInteractions(receiptMapper);
  }

  @Test
  void listRejectsNonMember() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(101L, "m-1", CONVERSATION_ID, 11L));
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversationRow());
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(0);

    assertThatThrownBy(() -> service.list(TENANT_ID, MEMBER_ID, "m-1"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40302));
    verify(receiptMapper, never()).selectReadMembers(anyLong(), anyLong());
  }

  private void stubActiveConversation() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversationRow());
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(1);
  }

  private static ConversationRow conversationRow() {
    ConversationRow row = new ConversationRow();
    row.setId(CONVERSATION_ID);
    row.setConversationType("GROUP");
    row.setLastSeq(7L);
    return row;
  }

  private static ImMessage message(long id, String uuid, long conversationId, long senderMemberId) {
    ImMessage message = new ImMessage();
    message.setId(id);
    message.setMessageUuid(uuid);
    message.setTenantId(TENANT_ID);
    message.setConversationId(conversationId);
    message.setSenderMemberId(senderMemberId);
    return message;
  }

  private static ReadReceiptItem item(String messageId, long seq) {
    return new ReadReceiptItem(messageId, seq);
  }
}
