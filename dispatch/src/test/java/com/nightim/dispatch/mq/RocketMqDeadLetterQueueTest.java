package com.nightim.dispatch.mq;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.dispatch.config.DispatchProperties;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.apache.rocketmq.common.message.Message;
import org.junit.jupiter.api.Test;

class RocketMqDeadLetterQueueTest {

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final RocketMqDeadLetterQueue queue = new RocketMqDeadLetterQueue(mq(), objectMapper);

  @Test
  void buildsDeadLetterMessageWithDlqTopicAndWrappedBody() throws Exception {
    byte[] body = "{\"broken\":".getBytes(StandardCharsets.UTF_8);

    Message message =
        queue.buildDeadLetterMessage("im-message-created", "mq-1", "MALFORMED", "boom", body);

    assertThat(message.getTopic()).isEqualTo("im-message-created-dlq");
    assertThat(message.getKeys()).isEqualTo("mq-1");
    DeadLetterRecord record = objectMapper.readValue(message.getBody(), DeadLetterRecord.class);
    assertThat(record.originalTopic()).isEqualTo("im-message-created");
    assertThat(record.originalMsgId()).isEqualTo("mq-1");
    assertThat(record.reason()).isEqualTo("MALFORMED");
    assertThat(record.error()).isEqualTo("boom");
    assertThat(record.failedAt()).isPositive();
    assertThat(Base64.getDecoder().decode(record.body())).isEqualTo(body);
  }

  @Test
  void recallTopicMapsToRecallDlqTopic() throws Exception {
    Message message =
        queue.buildDeadLetterMessage(
            "im-message-recalled", "mq-2", "DISPATCH_FAILED", "x", new byte[] {1});

    assertThat(message.getTopic()).isEqualTo("im-message-recalled-dlq");
  }

  @Test
  void unknownTopicFallsBackToSuffixedDlq() throws Exception {
    Message message =
        queue.buildDeadLetterMessage("im-unknown", "mq-3", "MALFORMED", "x", new byte[0]);

    assertThat(message.getTopic()).isEqualTo("im-unknown-dlq");
  }

  private static DispatchProperties.Mq mq() {
    return new DispatchProperties.Mq(
        true,
        "127.0.0.1:9876",
        "im-message-created",
        "im-message-recalled",
        "g1",
        "g2",
        4,
        16,
        0,
        0,
        30_000L,
        null,
        null,
        null,
        0);
  }
}
