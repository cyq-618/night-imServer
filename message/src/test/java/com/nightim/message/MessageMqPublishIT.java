package com.nightim.message;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.message.message.mq.MessageEventPublisher;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** 真实 RocketMQ 发布冒烟。默认构建不会运行： 设置 NIGHT_IM_MQ_NAMESRV（例如 192.168.10.102:9876）以及 MySQL 环境变量后手动执行。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "nightim.message.mq.enabled=true",
      "nightim.message.mq.namesrv-addr=${NIGHT_IM_MQ_NAMESRV}",
      "nightim.message.mq.topic=im-message-created-it",
      "nightim.message.mq.producer-group=night-im-message-producer-it"
    })
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_MQ_NAMESRV", matches = ".+")
class MessageMqPublishIT {

  private static final String TOPIC = "im-message-created-it";

  @Autowired private MessageEventPublisher publisher;

  @Test
  void publishesMessageCreatedEventToRocketMq() throws Exception {
    String namesrv = System.getenv("NIGHT_IM_MQ_NAMESRV");
    String copyId = "it-" + UUID.randomUUID();
    String consumerGroup = "night-im-message-it-consumer-" + UUID.randomUUID();

    // 先用一条预热事件触发 Topic 自动创建，避免消费者订阅尚不存在的 Topic。
    publisher.publish(event("warmup-" + UUID.randomUUID()));
    Thread.sleep(1500L);

    DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(consumerGroup);
    consumer.setNamesrvAddr(namesrv);
    consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
    consumer.subscribe(TOPIC, "*");
    CountDownLatch latch = new CountDownLatch(1);
    AtomicReference<String> received = new AtomicReference<>();
    consumer.registerMessageListener(
        (MessageListenerConcurrently)
            (messages, context) -> {
              for (var message : messages) {
                String body = new String(message.getBody(), StandardCharsets.UTF_8);
                if (body.contains(copyId)) {
                  received.set(body);
                  latch.countDown();
                }
              }
              return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
    consumer.start();
    try {
      publisher.publish(event(copyId));
      assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
      assertThat(received.get())
          .contains(copyId)
          .contains("\"targetMemberId\":11")
          .contains("\"targetMemberIds\":[11]");
    } finally {
      consumer.shutdown();
    }
  }

  private static MessageCreatedEvent event(String copyId) {
    return new MessageCreatedEvent(
        copyId,
        1L,
        "uuid-it",
        1L,
        200L,
        "GROUP",
        5L,
        10L,
        "dev-1",
        "cmid-it",
        "TEXT",
        "hello-mq",
        null,
        null,
        0L,
        null,
        null,
        1L,
        2L,
        11L,
        java.util.List.of(11L),
        0,
        1);
  }
}
