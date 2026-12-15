package com.nightim.dispatch.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.dispatch.metrics.DispatchPerfMetrics;
import com.nightim.dispatch.metrics.PushBatchMetrics;
import com.nightim.dispatch.push.PushDispatcher;
import com.nightim.dispatch.push.RecallPushDispatcher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;

/** 验证 MQ 消费调用指标（回调并发、批次事件数、回调耗时）真实记到指标。 */
class DispatchConsumerInstrumentationTest {

  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  void messageConsumerRecordsCallbackMetrics() throws Exception {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    DispatchPerfMetrics perf = new DispatchPerfMetrics(registry, true, 0);
    PushDispatcher dispatcher = mock(PushDispatcher.class);
    when(dispatcher.dispatch(anyList()))
        .thenReturn(new PushDispatcher.DispatchSummary(1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
    MessageCreatedConsumer consumer =
        new MessageCreatedConsumer(
            mapper,
            dispatcher,
            mock(PushBatchMetrics.class),
            mock(DeadLetterQueue.class),
            "im-message-created",
            perf);
    MessageCreatedEvent event =
        new MessageCreatedEvent(
            "copy-1",
            11L,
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
            2L,
            List.of(2L),
            0,
            1);
    MessageExt mq = new MessageExt();
    mq.setKeys("copy-1");
    mq.setBody(mapper.writeValueAsBytes(event));

    consumer.consumeMessage(List.of(mq), null);

    assertThat(
            registry
                .get("nightim.dispatch.mq.callback.active")
                .tag("consumer", "message")
                .gauge()
                .value())
        .isZero();
    assertThat(
            registry
                .get("nightim.dispatch.mq.consume.callback.duration")
                .tag("consumer", "message")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.dispatch.mq.consume.events")
                .tag("consumer", "message")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("nightim.dispatch.mq.consume.batch.events")
                .tag("consumer", "message")
                .summary()
                .totalAmount())
        .isEqualTo(1.0);
  }

  @Test
  void recallConsumerRecordsCallbackMetrics() throws Exception {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    DispatchPerfMetrics perf = new DispatchPerfMetrics(registry, true, 0);
    RecallPushDispatcher dispatcher = mock(RecallPushDispatcher.class);
    MessageRecalledConsumer consumer =
        new MessageRecalledConsumer(
            mapper, dispatcher, mock(DeadLetterQueue.class), "im-message-recalled", perf);
    MessageRecalledEvent event =
        new MessageRecalledEvent(
            "evt-1", 1L, 200L, "GROUP", "uuid-1", 5L, 10L, 10L, 1000L, List.of(2L));
    MessageExt mq = new MessageExt();
    mq.setKeys("evt-1");
    mq.setBody(mapper.writeValueAsBytes(event));

    consumer.consumeMessage(List.of(mq), null);

    assertThat(
            registry
                .get("nightim.dispatch.mq.consume.callback.duration")
                .tag("consumer", "recall")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.dispatch.mq.consume.events")
                .tag("consumer", "recall")
                .counter()
                .count())
        .isEqualTo(1.0);
  }
}
