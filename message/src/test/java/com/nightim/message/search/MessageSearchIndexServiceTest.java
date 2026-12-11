package com.nightim.message.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.recall.dto.RecallOutcome;
import com.nightim.message.search.config.MessageSearchProperties;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.service.MessageSearchIndexService;
import com.nightim.message.search.store.MessageSearchStore;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MessageSearchIndexServiceTest {

  private final MessageSearchStore store = mock(MessageSearchStore.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final MessageSearchIndexService service =
      new MessageSearchIndexService(
          store,
          conversationMapper,
          objectMapper,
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
          Runnable::run);

  @Test
  void indexesTextMessageWithConversationType() throws Exception {
    ImMessage message =
        message(
            "TEXT",
            objectMapper.writeValueAsString(
                new MessagePayload("hello", null, null, null, null, null)));
    when(conversationMapper.selectConversationType(1L, 200L)).thenReturn("GROUP");

    service.indexAfterCommit(message);

    ArgumentCaptor<MessageSearchDocument> captor =
        ArgumentCaptor.forClass(MessageSearchDocument.class);
    verify(store).index(captor.capture());
    MessageSearchDocument document = captor.getValue();
    assertThat(document.messageUuid()).isEqualTo("m-1");
    assertThat(document.conversationType()).isEqualTo("GROUP");
    assertThat(document.text()).isEqualTo("hello");
    assertThat(document.fileName()).isNull();
    assertThat(document.recalled()).isFalse();
  }

  @Test
  void indexesAttachmentMetadataWithoutFileContent() throws Exception {
    MessagePayload payload =
        new MessagePayload(null, "f-1", "report.pdf", 1024L, "application/pdf", "sha256-abc");
    ImMessage message = message("FILE", objectMapper.writeValueAsString(payload));
    when(conversationMapper.selectConversationType(1L, 200L)).thenReturn("GROUP");

    service.indexAfterCommit(message);

    ArgumentCaptor<MessageSearchDocument> captor =
        ArgumentCaptor.forClass(MessageSearchDocument.class);
    verify(store).index(captor.capture());
    MessageSearchDocument document = captor.getValue();
    assertThat(document.text()).isNull();
    assertThat(document.fileName()).isEqualTo("report.pdf");
    assertThat(document.fileSize()).isEqualTo(1024L);
    assertThat(document.contentType()).isEqualTo("application/pdf");
  }

  @Test
  void recalledMessageIndexContainsNoContent() {
    ImMessage message = message("TEXT", "{\"text\":\"hello\"}");
    message.setRecalledAt(LocalDateTime.of(2026, 12, 3, 10, 5));
    when(conversationMapper.selectConversationType(1L, 200L)).thenReturn("GROUP");

    service.indexAfterCommit(message);

    ArgumentCaptor<MessageSearchDocument> captor =
        ArgumentCaptor.forClass(MessageSearchDocument.class);
    verify(store).index(captor.capture());
    assertThat(captor.getValue().text()).isNull();
    assertThat(captor.getValue().recalled()).isTrue();
    assertThat(captor.getValue().recalledAt()).isNotNull();
  }

  @Test
  void marksRecalledInIndex() {
    RecallOutcome outcome = new RecallOutcome(1L, "m-1", 200L, 5L, 10L, 99L, 1000L, true);

    service.markRecalledAfterCommit(outcome);

    verify(store).markRecalled(1L, "m-1", 1000L);
  }

  @Test
  void disabledSearchDoesNotScheduleAnyWork() {
    MessageSearchIndexService disabled =
        new MessageSearchIndexService(
            store,
            conversationMapper,
            objectMapper,
            new MessageSearchProperties(
                false,
                List.of("http://localhost:9200"),
                "nightim_message_v1",
                "standard",
                20,
                50,
                200,
                1000,
                5000),
            Runnable::run);

    disabled.indexAfterCommit(message("TEXT", "{}"));
    disabled.markRecalledAfterCommit(new RecallOutcome(1L, "m-1", 200L, 5L, 10L, 99L, 1000L, true));

    verifyNoInteractions(store, conversationMapper);
  }

  private static ImMessage message(String type, String payloadJson) {
    ImMessage message = new ImMessage();
    message.setMessageUuid("m-1");
    message.setTenantId(1L);
    message.setConversationId(200L);
    message.setSeq(5L);
    message.setSenderMemberId(10L);
    message.setMsgType(type);
    message.setPayloadJson(payloadJson);
    message.setCreatedAt(LocalDateTime.of(2026, 12, 3, 10, 0));
    return message;
  }
}
