package com.nightim.message.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.nightim.common.error.BusinessException;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.search.config.MessageSearchProperties;
import com.nightim.message.search.dto.BulkIndexResult;
import com.nightim.message.search.dto.MessageReindexResult;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.dto.MessageSearchPage;
import com.nightim.message.search.dto.MessageSearchQuery;
import com.nightim.message.search.dto.MessageSearchRequest;
import com.nightim.message.search.service.MessageSearchIndexService;
import com.nightim.message.search.service.MessageSearchService;
import com.nightim.message.search.store.MessageSearchStore;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MessageSearchServiceTest {

  private static final long TENANT_ID = 1L;
  private static final long MEMBER_ID = 10L;
  private static final long CONVERSATION_ID = 200L;

  private final MessageSearchStore store = mock(MessageSearchStore.class);
  private final MessageSearchIndexService indexService = mock(MessageSearchIndexService.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final ImMessageMapper messageMapper = mock(ImMessageMapper.class);
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final MessageSearchService service =
      new MessageSearchService(
          store,
          indexService,
          conversationMapper,
          messageMapper,
          new MessageSearchProperties(
              true,
              List.of("http://localhost:9200"),
              "nightim_message_v1",
              "standard",
              20,
              50,
              200,
              1000,
              5000),
          objectMapper);

  @Test
  void searchesAllActiveConversationsWhenConversationIdMissing() {
    when(conversationMapper.selectActiveConversationIds(TENANT_ID, MEMBER_ID))
        .thenReturn(List.of(200L, 201L));
    when(store.available()).thenReturn(true);
    when(store.search(any())).thenReturn(new MessageSearchPage(List.of(), null));

    service.search(
        TENANT_ID,
        MEMBER_ID,
        new MessageSearchRequest(" hello ", null, null, null, null, null, null, null, null));

    ArgumentCaptor<MessageSearchQuery> captor = ArgumentCaptor.forClass(MessageSearchQuery.class);
    verify(store).search(captor.capture());
    assertThat(captor.getValue().conversationIds()).containsExactly(200L, 201L);
    assertThat(captor.getValue().keyword()).isEqualTo("hello");
    assertThat(captor.getValue().limit()).isEqualTo(20);
  }

  @Test
  void rejectsOutsiderWhenConversationProvided() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation("GROUP"));
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(0);

    assertBusinessError(
        () ->
            service.search(
                TENANT_ID,
                MEMBER_ID,
                new MessageSearchRequest(
                    "hi", CONVERSATION_ID, null, null, null, null, null, null, null)),
        40302);
    verify(store, never()).search(any());
  }

  @Test
  void returnsEmptyWithoutCallingEsWhenMemberHasNoConversations() {
    when(conversationMapper.selectActiveConversationIds(TENANT_ID, MEMBER_ID))
        .thenReturn(List.of());

    MessageSearchPage page =
        service.search(
            TENANT_ID,
            MEMBER_ID,
            new MessageSearchRequest("hi", null, null, null, null, null, null, null, null));

    assertThat(page.items()).isEmpty();
    verify(store, never()).search(any());
  }

  @Test
  void rejectsEmptySearchCriteria() {
    assertBusinessError(
        () ->
            service.search(
                TENANT_ID,
                MEMBER_ID,
                new MessageSearchRequest(null, null, null, null, null, null, null, null, null)),
        40001);
  }

  @Test
  void rejectsInvalidMessageType() {
    assertBusinessError(
        () ->
            service.search(
                TENANT_ID,
                MEMBER_ID,
                new MessageSearchRequest(null, null, null, "VIDEO", null, null, null, null, null)),
        40001);
  }

  @Test
  void decodesCursorIntoSearchAfter() throws Exception {
    when(conversationMapper.selectActiveConversationIds(TENANT_ID, MEMBER_ID))
        .thenReturn(List.of(CONVERSATION_ID));
    when(store.available()).thenReturn(true);
    when(store.search(any())).thenReturn(new MessageSearchPage(List.of(), null));
    ArrayNode sort = objectMapper.createArrayNode().add(1000L).add(5L).add("m-1");
    String cursor =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(objectMapper.writeValueAsBytes(sort));

    service.search(
        TENANT_ID,
        MEMBER_ID,
        new MessageSearchRequest("hi", null, null, null, null, null, null, null, cursor));

    ArgumentCaptor<MessageSearchQuery> captor = ArgumentCaptor.forClass(MessageSearchQuery.class);
    verify(store).search(captor.capture());
    assertThat(captor.getValue().searchAfter()).hasSize(3);
    assertThat(captor.getValue().searchAfter().get(2)).isEqualTo("m-1");
  }

  @Test
  void rejectsInvalidLimit() {
    assertBusinessError(
        () ->
            service.search(
                TENANT_ID,
                MEMBER_ID,
                new MessageSearchRequest("hi", null, null, null, null, null, null, 51, null)),
        40001);
  }

  @Test
  void reindexesOneBatchAndReportsHasMore() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation("GROUP"));
    when(store.available()).thenReturn(true);
    ImMessage first = message("m-1", 1L);
    ImMessage second = message("m-2", 2L);
    when(messageMapper.selectAfterSeq(TENANT_ID, CONVERSATION_ID, 0L, 2))
        .thenReturn(List.of(first, second));
    MessageSearchDocument document = document("m-1");
    when(indexService.document(any(), eq("GROUP"))).thenReturn(document);
    when(store.bulkIndex(anyList())).thenReturn(new BulkIndexResult(1, 0));

    MessageReindexResult result = service.reindex(TENANT_ID, CONVERSATION_ID, null, 1);

    assertThat(result.indexedCount()).isEqualTo(1);
    assertThat(result.scannedThroughSeq()).isEqualTo(1L);
    assertThat(result.hasMore()).isTrue();
  }

  @Test
  void rejectsReindexWhenSearchDisabled() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation("GROUP"));
    when(store.available()).thenReturn(false);

    assertBusinessError(() -> service.reindex(TENANT_ID, CONVERSATION_ID, 0L, 10), 50301);
  }

  private static ConversationRow conversation(String type) {
    ConversationRow row = new ConversationRow();
    row.setId(CONVERSATION_ID);
    row.setConversationType(type);
    row.setLastSeq(10L);
    return row;
  }

  private static ImMessage message(String uuid, long seq) {
    ImMessage message = new ImMessage();
    message.setMessageUuid(uuid);
    message.setTenantId(TENANT_ID);
    message.setConversationId(CONVERSATION_ID);
    message.setSeq(seq);
    message.setSenderMemberId(MEMBER_ID);
    message.setMsgType("TEXT");
    return message;
  }

  private static MessageSearchDocument document(String uuid) {
    return new MessageSearchDocument(
        uuid,
        TENANT_ID,
        CONVERSATION_ID,
        "GROUP",
        1L,
        MEMBER_ID,
        "TEXT",
        "hello",
        null,
        null,
        null,
        1000L,
        false,
        null);
  }

  private static void assertBusinessError(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable callable, int code) {
    assertThatThrownBy(callable)
        .isInstanceOf(BusinessException.class)
        .satisfies(
            error -> assertThat(((BusinessException) error).errorCode().code()).isEqualTo(code));
  }
}
