package com.nightim.message.message.mq;

import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.common.event.MessageRecalledEvent;

public interface MessageEventPublisher {

  /** 发布消息创建事件。 */
  void publish(MessageCreatedEvent event);

  /** 发布消息撤回事件。 */
  void publish(MessageRecalledEvent event);
}
