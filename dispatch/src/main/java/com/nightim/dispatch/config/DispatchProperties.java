package com.nightim.dispatch.config;

import java.util.List;
import java.util.Map;
import java.util.Objects;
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

  /** 规范化节点映射与 Presence 配置，避免配置缺失时启动期空指针。 */
  public DispatchProperties {
    if (presence == null) {
      presence = Presence.defaults();
    }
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
      /** 普通消息消费者独立最小线程数；<=0 时沿用 consumeThreadMin，默认行为不变。 */
      int messageConsumeThreadMin,
      /** 普通消息消费者独立最大线程数；<=0 时沿用 consumeThreadMax，默认行为不变。 */
      int messageConsumeThreadMax,
      /** 启动失败重试间隔毫秒。 */
      long retryStartIntervalMs,
      /** 消息创建事件死信 Topic。 */
      String deadLetterTopic,
      /** 消息撤回事件死信 Topic。 */
      String recallDeadLetterTopic,
      /** 死信 producer 消费组。 */
      String deadLetterProducerGroup,
      /** 死信发送超时毫秒。 */
      int deadLetterSendTimeoutMs) {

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
      if (deadLetterTopic == null || deadLetterTopic.isBlank()) {
        deadLetterTopic = "im-message-created-dlq";
      }
      if (recallDeadLetterTopic == null || recallDeadLetterTopic.isBlank()) {
        recallDeadLetterTopic = "im-message-recalled-dlq";
      }
      if (deadLetterProducerGroup == null || deadLetterProducerGroup.isBlank()) {
        deadLetterProducerGroup = "night-im-dispatch-dlq-producer";
      }
      if (deadLetterSendTimeoutMs <= 0) {
        deadLetterSendTimeoutMs = 2000;
      }
    }

    /** 普通消息消费者实际最小消费线程数：独立配置未设置时沿用共享 consumeThreadMin。 */
    public int effectiveMessageConsumeThreadMin() {
      return messageConsumeThreadMin > 0 ? messageConsumeThreadMin : consumeThreadMin;
    }

    /** 普通消息消费者实际最大消费线程数：独立配置未设置时沿用共享 consumeThreadMax，至少不小于最小值。 */
    public int effectiveMessageConsumeThreadMax() {
      int min = effectiveMessageConsumeThreadMin();
      int max = messageConsumeThreadMax > 0 ? messageConsumeThreadMax : consumeThreadMax;
      return Math.max(max, min);
    }
  }

  public record Presence(
      /** 单次 SCAN 数量；仅 V1 legacy 路径使用。 */
      int scanCount,
      /** 单成员最多在线设备数（投递上限，不保证 Redis 最多只有这些 Field）。 */
      int maxDevicesPerMember,
      /** 读取模式：V1 / V2 / CANARY / SHADOW，缺省 V1。 */
      PresenceReadMode readMode,
      /** 是否启用批量查询（V2 Pipeline HGETALL 与 ZREVRANGE 批量）。 */
      boolean batchEnabled,
      /** 单批最多查询的成员数，缺省 200。 */
      int batchSize,
      /** SHADOW 模式的对照采样千分比（0–1000）。 */
      int shadowPermille,
      /** CANARY 模式启用 V2 读取的租户 ID 列表；空列表仍读 V1。 */
      List<Long> v2TenantIds) {

    /** 填充 Presence 配置默认值并归一化非法取值。 */
    public Presence {
      if (scanCount <= 0) {
        scanCount = 200;
      }
      if (maxDevicesPerMember <= 0) {
        maxDevicesPerMember = 10;
      }
      if (readMode == null) {
        readMode = PresenceReadMode.V1;
      }
      if (batchSize <= 0) {
        batchSize = 200;
      }
      if (shadowPermille < 0) {
        shadowPermille = 0;
      }
      if (shadowPermille > 1000) {
        shadowPermille = 1000;
      }
      v2TenantIds =
          v2TenantIds == null
              ? List.of()
              : List.copyOf(v2TenantIds.stream().filter(Objects::nonNull).toList());
    }

    /** 返回 V1 读取、关闭批量的默认配置；供代码内缺省与测试替身使用，不参与 Spring 绑定构造器选择。 */
    public static Presence defaults() {
      return new Presence(200, 10, PresenceReadMode.V1, false, 200, 0, List.of());
    }

    /** 判断该租户是否走 V2 实际读取：V2 恒真，CANARY 命中名单为真，V1/SHADOW 为假。 */
    public boolean readsV2(long tenantId) {
      return switch (readMode) {
        case V2 -> true;
        case CANARY -> v2TenantIds.contains(tenantId);
        case V1, SHADOW -> false;
      };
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
