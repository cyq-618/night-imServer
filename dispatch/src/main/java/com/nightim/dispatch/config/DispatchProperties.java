package com.nightim.dispatch.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightim.dispatch")
public record DispatchProperties(
    /** MQ 配置。 */
    Mq mq,
    /** Presence 查询配置。 */
    Presence presence,
    /** 推送配置。 */
    Push push,
    /** gRPC 配置。 */
    Grpc grpc,
    /** 离线缓存配置。 */
    Offline offline,
    /** 配置文件中 Connect 节点地址。 */
    Map<String, String> connectNodes) {

  /** 规范化节点映射为空 Map。 */
  public DispatchProperties {
    if (connectNodes == null) {
      connectNodes = Map.of();
    }
  }

  public record Mq(
      /** 是否启用 MQ 消费。 */
      boolean enabled,
      /** RocketMQ 名称服务地址。 */
      String namesrvAddr,
      /** 消息创建事件 Topic。 */
      String topic,
      /** 消息撤回事件 Topic。 */
      String recallTopic,
      /** 消息创建事件消费组。 */
      String consumerGroup,
      /** 消息撤回事件消费组。 */
      String recallConsumerGroup,
      /** 最小消费线程数。 */
      int consumeThreadMin,
      /** 最大消费线程数。 */
      int consumeThreadMax,
      /** 启动失败重试间隔毫秒。 */
      long retryStartIntervalMs) {

    /** 填充 MQ 配置默认值。 */
    public Mq {
      if (namesrvAddr == null || namesrvAddr.isBlank()) {
        namesrvAddr = "127.0.0.1:9876";
      }
      if (topic == null || topic.isBlank()) {
        topic = "im-message-created";
      }
      if (recallTopic == null || recallTopic.isBlank()) {
        recallTopic = "im-message-recalled";
      }
      if (consumerGroup == null || consumerGroup.isBlank()) {
        consumerGroup = "night-im-dispatch-consumer";
      }
      if (recallConsumerGroup == null || recallConsumerGroup.isBlank()) {
        recallConsumerGroup = "night-im-dispatch-recall-consumer";
      }
      if (consumeThreadMin <= 0) {
        consumeThreadMin = 4;
      }
      if (consumeThreadMax < consumeThreadMin) {
        consumeThreadMax = consumeThreadMin;
      }
      if (retryStartIntervalMs <= 0) {
        retryStartIntervalMs = 30_000L;
      }
    }
  }

  public record Presence(
      /** 单次 SCAN 数量。 */
      int scanCount,
      /** 单成员最多在线设备数。 */
      int maxDevicesPerMember) {

    /** 填充 Presence 配置默认值。 */
    public Presence {
      if (scanCount <= 0) {
        scanCount = 200;
      }
      if (maxDevicesPerMember <= 0) {
        maxDevicesPerMember = 10;
      }
    }
  }

  public record Push(
      /** 单批最大推送目标数。 */
      int maxTargetsPerBatch,
      /** 推送 RPC 超时毫秒。 */
      long deadlineMs) {

    /** 填充推送配置默认值。 */
    public Push {
      if (maxTargetsPerBatch <= 0) {
        maxTargetsPerBatch = 100;
      }
      if (deadlineMs <= 0) {
        deadlineMs = 2000L;
      }
    }
  }

  /** Dispatch 内部 gRPC 入口，目前只接收 Connect 上报的 CLIENT_ACK。 端口 0 表示由系统分配（测试用）。 */
  public record Grpc(
      /** gRPC 监听端口，0 表示系统分配。 */
      int port) {}

  /** 设备维度离线缓存：ZSET 按 seq 排序保存内容快照，单会话只保留最新 N 条， TTL 与离线同步有效期一致（默认 30 天）。 */
  public record Offline(
      /** 是否启用离线缓存。 */
      boolean enabled,
      /** 离线副本 TTL 毫秒。 */
      long ttlMs,
      /** 单会话最多保留消息数。 */
      int maxMessagesPerConversation,
      /** 单成员最多设备数。 */
      int maxDevicesPerMember) {

    /** 填充离线缓存配置默认值。 */
    public Offline {
      if (ttlMs <= 0) {
        ttlMs = 2_592_000_000L;
      }
      if (maxMessagesPerConversation <= 0) {
        maxMessagesPerConversation = 500;
      }
      if (maxDevicesPerMember <= 0) {
        maxDevicesPerMember = 20;
      }
    }
  }
}
