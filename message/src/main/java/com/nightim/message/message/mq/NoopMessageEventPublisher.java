package com.nightim.message.message.mq;

import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.common.event.MessageRecalledEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** MQ 关闭时的占位实现：消息已持久化并返回 ACK，实时分发由后续同步水位补齐； 撤回状态同样由撤回同步补偿接口补齐。 */
public class NoopMessageEventPublisher implements MessageEventPublisher {

  private static final Logger log = LoggerFactory.getLogger(NoopMessageEventPublisher.class);

  /** MQ 关闭时只记录调试日志。 */
  @Override
  public void publish(MessageCreatedEvent event) {
    log.debug("MQ disabled, skip MessageCreated event: copyId={}", event.copyId());
  }

  /** MQ 关闭时只记录调试日志。 */
  @Override
  public void publish(MessageRecalledEvent event) {
    log.debug("MQ disabled, skip MessageRecalled event: eventId={}", event.eventId());
  }
}
