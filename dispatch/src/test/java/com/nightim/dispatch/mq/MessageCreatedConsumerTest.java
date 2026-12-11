package com.nightim.dispatch.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final PushDispatcher dispatcher = mock(PushDispatcher.class);
  private final MessageCreatedConsumer consumer =
      new MessageCreatedConsumer(
          objectMapper, dispatcher, new PushBatchMetrics(new SimpleMeterRegistry()));

  @Test
  void parsesBatchAndDispatchesOnce() throws Exception {
    MessageCreatedEvent event =
        new MessageCreatedEvent(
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
    MessageExt message = message(1L, objectMapper.writeValueAsString(event));
    when(dispatcher.dispatch(any()))
        .thenReturn(new PushDispatcher.DispatchSummary(1, 0, 0, 0, 0, 1, 1, 0, 0, 0, 0, 0, 0));

    ConsumeConcurrentlyStatus status = consumer.consumeMessage(List.of(message), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<MessageCreatedEvent>> captor = ArgumentCaptor.forClass(List.class);
    verify(dispatcher).dispatch(captor.capture());
    assertThat(captor.getValue()).containsExactly(event);
  }

  @Test
  void dropsMalformedMessageWithoutFailingConsumer() {
    ConsumeConcurrentlyStatus status =
        consumer.consumeMessage(List.of(message(1L, "not-json")), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
    verifyNoInteractions(dispatcher);
  }

  @Test
  void dispatchFailureDoesNotReturnRetry() {
    MessageCreatedEvent event =
        new MessageCreatedEvent(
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
    org.mockito.Mockito.doThrow(new IllegalStateException("boom")).when(dispatcher).dispatch(any());

    ConsumeConcurrentlyStatus status =
        consumer.consumeMessage(List.of(message(1L, toJson(event))), null);

    assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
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
