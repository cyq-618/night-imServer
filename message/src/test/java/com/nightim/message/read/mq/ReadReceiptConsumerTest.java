package com.nightim.message.read.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.ReadReceiptEvent;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.read.service.ConversationReadCursorService;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;

class ReadReceiptConsumerTest {

  private static final long TENANT_ID = 1L;
  private static final long SENDER_ID = 12L;
  private static final long READER_ID = 10L;
  private static final long CONVERSATION_ID = 200L;

  private final ImMessageMapper messageMapper = mock(ImMessageMapper.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final ConversationReadCursorService readCursorService =
      mock(ConversationReadCursorService.class);
  private final ReadReceiptFlushService flushService = mock(ReadReceiptFlushService.class);
  private final ReadReceiptMetrics metrics = mock(ReadReceiptMetrics.class);
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final ReadReceiptBuffer buffer = new ReadReceiptBuffer(properties());
  private final ReadReceiptConsumer consumer =
      new ReadReceiptConsumer(
          messageMapper,
          conversationMapper,
          readCursorService,
          buffer,
          flushService,
          metrics,
          objectMapper,
          properties());

  @Test
  void advancesWatermarkAndBuffersValidEvent() throws Exception {
    stubMessage(101L, 5L, SENDER_ID);
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, READER_ID)).thenReturn(1);

    ConsumeConcurrentlyStatus status =
        consumer.consumeMessage(
            List.of(
                event(
                    new ReadReceiptEvent(
                        TENANT_ID, SENDER_ID, READER_ID, CONVERSATION_ID, "m-1", 5L))),
            null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    assertThat(buffer.size()).isEqualTo(1);
    verify(readCursorService).advance(TENANT_ID, CONVERSATION_ID, READER_ID, 5L);
    verify(metrics).accepted();
  }

  @Test
  void dropsEventWhenSenderDoesNotMatchMessage() throws Exception {
    stubMessage(101L, 5L, SENDER_ID);

    ConsumeConcurrentlyStatus status =
        consumer.consumeMessage(
            List.of(
                event(new ReadReceiptEvent(TENANT_ID, 99L, READER_ID, CONVERSATION_ID, "m-1", 5L))),
            null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    assertThat(buffer.size()).isZero();
    verify(readCursorService, never()).advance(anyLong(), anyLong(), anyLong(), anyLong());
    verify(metrics).invalid();
  }

  @Test
  void retriesWhenDatabaseFails() throws Exception {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenThrow(new RuntimeException("db down"));

    ConsumeConcurrentlyStatus status =
        consumer.consumeMessage(
            List.of(
                event(
                    new ReadReceiptEvent(
                        TENANT_ID, SENDER_ID, READER_ID, CONVERSATION_ID, "m-1", 5L))),
            null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.RECONSUME_LATER);
    assertThat(buffer.size()).isZero();
  }

  private void stubMessage(long id, long seq, long senderId) {
    ImMessage message = new ImMessage();
    message.setId(id);
    message.setSeq(seq);
    message.setSenderMemberId(senderId);
    message.setConversationId(CONVERSATION_ID);
    message.setMessageUuid("m-1");
    message.setTenantId(TENANT_ID);
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1")).thenReturn(message);
    ConversationRow row = new ConversationRow();
    row.setId(CONVERSATION_ID);
    row.setConversationType("GROUP");
    row.setLastSeq(seq);
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID)).thenReturn(row);
  }

  private MessageExt event(ReadReceiptEvent event) throws Exception {
    MessageExt raw = new MessageExt();
    raw.setBody(objectMapper.writeValueAsBytes(event));
    return raw;
  }

  private ReadReceiptMqProperties properties() {
    return new ReadReceiptMqProperties(
        true, "127.0.0.1:9876", "im-read-receipt", "group", 4, 8, 60_000L, 500, 10_000);
  }
}
