package com.nightim.dispatch.mq;

/**
 * 一条消费失败的死信记录，写入死信队列供人工检查：保留原始消息的 Topic 与 Broker msgId、失败原因与异常详情， 以及 Base64 编码的原始正文，避免 JSON 二次转义。
 */
public record DeadLetterRecord(
    /** 原始 Topic。 */
    String originalTopic,
    /** 原始消息在 Broker 侧的 msgId。 */
    String originalMsgId,
    /** 失败发生时间戳（毫秒）。 */
    long failedAt,
    /** 失败原因分类，如 MALFORMED / DISPATCH_FAILED。 */
    String reason,
    /** 具体异常信息。 */
    String error,
    /** 原始消息正文，Base64 编码。 */
    String body) {}
