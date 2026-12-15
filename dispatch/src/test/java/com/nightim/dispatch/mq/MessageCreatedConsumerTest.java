package com.nightim.dispatch.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.dispatch.metrics.PushBatchMetrics;
import com.nightim.dispatch.push.PushDispatcher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MessageCreatedConsumerTest {

  private static final String TOPIC = "im-message-created";

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final PushDispatcher dispatcher = mock(PushDispatcher.class);
  private final DeadLetterQueue deadLetterQueue = mock(DeadLetterQueue.class);
  private final MessageCreatedConsumer consumer =
      new MessageCreatedConsumer(
          objectMapper,
          dispatcher,
          new PushBatchMetrics(new SimpleMeterRegistry()),
          deadLetterQueue,
          TOPIC);

  @Test
  void parsesBatchAndDispatchesOnce() throws Exception {
    MessageCreatedEvent event = event();
    MessageExt message = message(1L, objectMapper.writeValueAsString(event));
    when(dispatcher.dispatch(any()))
        .thenReturn(new PushDispatcher.DispatchSummary(1, 0, 0, 0, 0, 1, 1, 0, 0, 0, 0, 0, 0));

    ConsumeConcurrentlyStatus status = consumer.consumeMessage(List.of(message), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<MessageCreatedEvent>> captor = ArgumentCaptor.forClass(List.class);
    verify(dispatcher).dispatch(captor.capture());
    assertThat(captor.getValue()).containsExactly(event);
    verifyNoInteractions(deadLetterQueue);
  }

  @Test
  void dropsMalformedMessageWithoutFailingConsumer() {
    MessageExt message = message(1L, "not-json");
    ConsumeConcurrentlyStatus status = consumer.consumeMessage(List.of(message), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    verifyNoInteractions(dispatcher);
    verify(deadLetterQueue)
        .record(eq(TOPIC), eq("mq-1"), eq("MALFORMED"), any(), aryEq(message.getBody()));
  }

  @Test
  void recordsMalformedMessageBodyVerbatim() {
    String raw = "{\"broken\":";
    consumer.consumeMessage(List.of(message(9L, raw)), null);

    verify(deadLetterQueue)
        .record(
            eq(TOPIC),
            eq("mq-9"),
            eq("MALFORMED"),
            any(),
            aryEq(raw.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void dispatchFailureRecordsFailedMessagesToDeadLetter() {
    MessageCreatedEvent event = event();
    org.mockito.Mockito.doThrow(new IllegalStateException("boom")).when(dispatcher).dispatch(any());

    ConsumeConcurrentlyStatus status =
        consumer.consumeMessage(List.of(message(1L, toJson(event))), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    verify(deadLetterQueue)
        .record(
            eq(TOPIC),
            eq("mq-1"),
            eq("DISPATCH_FAILED"),
            any(),
            aryEq(toJson(event).getBytes(StandardCharsets.UTF_8)));
  }

  private MessageCreatedEvent event() {
    return new MessageCreatedEvent(
        "copy-1",
        1L,
        "uuid-1",
        1L,
        200L,
        "GROUP",
        5L,
        10L,
        "dev-1",
        "cmid-1",
        "TEXT",
        "hello",
        null,
        null,
        0L,
        null,
        null,
        100L,
        200L,
        11L,
        List.of(11L, 12L),
        0,
        1);
  }

  private String toJson(MessageCreatedEvent event) {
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
