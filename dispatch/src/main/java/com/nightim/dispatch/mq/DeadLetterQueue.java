package com.nightim.dispatch.mq;

/** 死信队列边界：消费失败时记录失败消息，供人工检查"哪些消息消费失败"。 只做尽力而为的记录，失败不得影响主消费链路，也不改变"实时推送尽力而为、同步兜底"的语义。 */
public interface DeadLetterQueue {

  /**
   * 记录一条消费失败的消息。
   *
   * @param originalTopic 原始 Topic
   * @param originalMsgId 原始消息在 Broker 侧的 msgId
   * @param reason 失败原因分类
   * @param error 具体异常信息
   * @param body 原始消息正文
   */
  void record(String originalTopic, String originalMsgId, String reason, String error, byte[] body);
}
