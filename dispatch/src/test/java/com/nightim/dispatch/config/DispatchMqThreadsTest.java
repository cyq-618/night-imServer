package com.nightim.dispatch.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 普通消息消费者独立线程配置默认行为必须与共享 4/16 完全一致。 */
class DispatchMqThreadsTest {

  @Test
  void defaultsInheritSharedThreads() {
    DispatchProperties.Mq mq = mq(4, 16, 0, 0);

    assertThat(mq.consumeThreadMin()).isEqualTo(4);
    assertThat(mq.consumeThreadMax()).isEqualTo(16);
    assertThat(mq.effectiveMessageConsumeThreadMin()).isEqualTo(4);
    assertThat(mq.effectiveMessageConsumeThreadMax()).isEqualTo(16);
  }

  @Test
  void optionalMessageThreadsOverrideOnlyMessageConsumer() {
    DispatchProperties.Mq mq = mq(4, 16, 6, 8);

    assertThat(mq.effectiveMessageConsumeThreadMin()).isEqualTo(6);
    assertThat(mq.effectiveMessageConsumeThreadMax()).isEqualTo(8);
    // 撤回消费者仍使用共享配置
    assertThat(mq.consumeThreadMin()).isEqualTo(4);
    assertThat(mq.consumeThreadMax()).isEqualTo(16);
  }

  @Test
  void partialOverrideFallsBackToSharedMaxAndClampsToMin() {
    assertThat(mq(4, 16, 6, 0).effectiveMessageConsumeThreadMax()).isEqualTo(16);
    assertThat(mq(4, 16, 20, 0).effectiveMessageConsumeThreadMax()).isEqualTo(20);
    assertThat(mq(4, 16, 10, 6).effectiveMessageConsumeThreadMax()).isEqualTo(10);
  }

  private static DispatchProperties.Mq mq(int min, int max, int messageMin, int messageMax) {
    return new DispatchProperties.Mq(
        true,
        "127.0.0.1:9876",
        "im-message-created",
        "im-message-recalled",
        "g1",
        "g2",
        min,
        max,
        messageMin,
        messageMax,
        30_000L,
        null,
        null,
        null,
        0);
  }
}
