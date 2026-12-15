package com.nightim.dispatch.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.dispatch.push.RecallPushDispatcher;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;

class MessageRecalledConsumerTest {

  private static final String TOPIC = "im-message-recalled";

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final RecallPushDispatcher dispatcher = mock(RecallPushDispatcher.class);
  private final DeadLetterQueue deadLetterQueue = mock(DeadLetterQueue.class);
  private final MessageRecalledConsumer consumer =
      new MessageRecalledConsumer(objectMapper, dispatcher, deadLetterQueue, TOPIC);

  @Test
  void parsesBatchAndDispatchesOnce() throws Exception {
    MessageRecalledEvent event = event();
    MessageExt message = message(1L, objectMapper.writeValueAsString(event));

    ConsumeConcurrentlyStatus status = consumer.consumeMessage(List.of(message), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    verify(dispatcher).dispatch(List.of(event));
    verifyNoInteractions(deadLetterQueue);
  }

  @Test
  void malformedMessageIsRecordedToDeadLetter() {
    MessageExt message = message(2L, "not-json");

    ConsumeConcurrentlyStatus status = consumer.consumeMessage(List.of(message), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    verifyNoInteractions(dispatcher);
    verify(deadLetterQueue)
        .record(eq(TOPIC), eq("mq-2"), eq("MALFORMED"), any(), aryEq(message.getBody()));
  }

  @Test
  void dispatchFailureRecordsFailedMessagesToDeadLetter() {
    MessageRecalledEvent event = event();
    doThrow(new IllegalStateException("boom")).when(dispatcher).dispatch(any());

    ConsumeConcurrentlyStatus status =
        consumer.consumeMessage(List.of(message(3L, toJson(event))), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    verify(deadLetterQueue)
        .record(
            eq(TOPIC),
            eq("mq-3"),
            eq("DISPATCH_FAILED"),
            any(),
            aryEq(toJson(event).getBytes(StandardCharsets.UTF_8)));
  }

  private MessageRecalledEvent event() {
    return new MessageRecalledEvent(
        "evt-1", 1L, 200L, "GROUP", "uuid-1", 5L, 10L, 10L, 123L, List.of(11L, 12L));
  }

  private String toJson(MessageRecalledEvent event) {
    try {
      return objectMapper.writeValueAsString(event);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static MessageExt message(long queueOffset, String body) {
    MessageExt message = new MessageExt();
    message.setMsgId("mq-" + queueOffset);
    message.setBody(body.getBytes(StandardCharsets.UTF_8));
    return message;
  }
}
