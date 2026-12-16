package com.nightim.dispatch.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.executor.ExecutorDefinition;
import com.nightim.common.executor.ExecutorRegistry;
import com.nightim.common.grpc.GracefulGrpcServer;
import com.nightim.common.metrics.JvmMetrics;
import com.nightim.common.metrics.MetricsHttpServer;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.dispatch.ack.ClientAckService;
import com.nightim.dispatch.device.DeviceRegistryReader;
import com.nightim.dispatch.device.RedisDeviceRegistryReader;
import com.nightim.dispatch.metrics.DispatchMetrics;
import com.nightim.dispatch.metrics.DispatchMetricsExporter;
import com.nightim.dispatch.metrics.DispatchMetricsLogger;
import com.nightim.dispatch.metrics.DispatchPerfMetrics;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import com.nightim.dispatch.metrics.PushBatchMetrics;
import com.nightim.dispatch.mq.DeadLetterQueue;
import com.nightim.dispatch.mq.MessageCreatedConsumer;
import com.nightim.dispatch.mq.MessageRecalledConsumer;
import com.nightim.dispatch.mq.RocketMqDeadLetterQueue;
import com.nightim.dispatch.offline.DefaultOfflineMessageWriter;
import com.nightim.dispatch.offline.OfflineMessageStore;
import com.nightim.dispatch.offline.OfflineMessageWriter;
import com.nightim.dispatch.offline.RedisOfflineMessageStore;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import com.nightim.dispatch.presence.RedisPresenceRouteLocator;
import com.nightim.dispatch.presence.RedisShardReader;
import com.nightim.dispatch.push.GrpcPushClient;
import com.nightim.dispatch.push.PushClient;
import com.nightim.dispatch.push.PushDispatcher;
import com.nightim.dispatch.push.RecallPushDispatcher;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties({DispatchProperties.class, DispatchMetricsProperties.class})
public class DispatchConfiguration {

  private static final Logger log = LoggerFactory.getLogger(DispatchConfiguration.class);

  /** 创建 Presence 读取路径指标记录器（V1 / V2 单查 / V2 批查 / 影子流量的操作维度）。 */
  @Bean
  public PresenceReadMetrics presenceReadMetrics(
      PrometheusMeterRegistry registry,
      @Value("${nightim.observability.metrics-enabled:true}") boolean metricsEnabled) {
    return new PresenceReadMetrics(registry, metricsEnabled);
  }

  /** 创建 Dispatch 消费回调、分片、离线写与 gRPC 推送专项指标。 */
  @Bean
  public DispatchPerfMetrics dispatchPerfMetrics(
      PrometheusMeterRegistry registry,
      @Value("${nightim.observability.metrics-enabled:true}") boolean metricsEnabled,
      @Value("${nightim.observability.trace-sample-permille:0}") int traceSamplePermille) {
    return new DispatchPerfMetrics(registry, metricsEnabled, traceSamplePermille);
  }

  /** 创建 Redis Presence 路由查询器（按读取模式选择 V2 成员 Hash 或隔离的 V1 扫描）。 */
  @Bean
  public PresenceRouteLocator presenceRouteLocator(
      StringRedisTemplate redisTemplate,
      DispatchProperties properties,
      PresenceReadMetrics presenceReadMetrics) {
    return new RedisPresenceRouteLocator(redisTemplate, properties.presence(), presenceReadMetrics);
  }

  /** 创建 Redis 设备注册表读取器（支持 Pipeline 批量 ZREVRANGE）。 */
  @Bean
  public DeviceRegistryReader deviceRegistryReader(
      StringRedisTemplate redisTemplate,
      DispatchProperties properties,
      PresenceReadMetrics presenceReadMetrics) {
    return new RedisDeviceRegistryReader(redisTemplate, properties.offline(), presenceReadMetrics);
  }

  /** 创建 Redis 离线消息存储。 */
  @Bean
  public OfflineMessageStore offlineMessageStore(
      StringRedisTemplate redisTemplate,
      ObjectMapper objectMapper,
      DispatchProperties properties,
      @Value("${nightim.dispatch.offline.write-batch-size:0}") int size) {
    return new RedisOfflineMessageStore(
        redisTemplate, objectMapper, properties.offline(), standalone(redisTemplate) ? size : 0);
  }

  /** 创建带开关与失败隔离的离线写入器。 */
  @Bean
  public OfflineMessageWriter offlineMessageWriter(
      OfflineMessageStore offlineMessageStore,
      DispatchProperties properties,
      DispatchMetrics metrics) {
    return new DefaultOfflineMessageWriter(
        offlineMessageStore, properties.offline().enabled(), metrics);
  }

  /** 创建进程内指标容器。 */
  @Bean
  public DispatchMetrics dispatchMetrics() {
    return new DispatchMetrics();
  }

  /** 创建周期指标日志。 */
  @Bean
  public DispatchMetricsLogger dispatchMetricsLogger(DispatchMetrics metrics) {
    return new DispatchMetricsLogger(metrics);
  }

  /** 创建 Prometheus 注册表并绑定 JVM 指标与离线/ACK 计数器。 */
  @Bean(destroyMethod = "close")
  public PrometheusMeterRegistry dispatchMeterRegistry(DispatchMetrics metrics) {
    PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    registry.config().commonTags("application", "night-im-dispatch");
    JvmMetrics.bind(registry);
    DispatchMetricsExporter.bind(registry, metrics);
    return registry;
  }

  /** 创建 Dispatch 线程池目录：ACK gRPC 与 RocketMQ 消费线程隔离。 */
  @Bean
  public ExecutorRegistry dispatchExecutorRegistry(
      PrometheusMeterRegistry registry,
      @Value("${nightim.dispatch.executor.ack-grpc.threads:8}") int ackThreads,
      @Value("${nightim.dispatch.executor.ack-grpc.queue-capacity:64}") int ackQueueCapacity) {
    return new ExecutorRegistry(
        List.of(
            new ExecutorDefinition(
                "dispatch-ack-grpc",
                ackThreads,
                ackThreads,
                ackQueueCapacity,
                ExecutorDefinition.RejectionPolicy.ABORT,
                5)),
        registry);
  }

  /** 创建推送批次指标。 */
  @Bean
  public PushBatchMetrics pushBatchMetrics(PrometheusMeterRegistry registry) {
    return new PushBatchMetrics(registry);
  }

  /** 创建独立端口的指标 HTTP 服务。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public MetricsHttpServer dispatchMetricsHttpServer(
      PrometheusMeterRegistry registry, DispatchMetricsProperties properties) throws IOException {
    return new MetricsHttpServer(registry, properties.port());
  }

  /** 创建 gRPC 推送客户端。 */
  @Bean(destroyMethod = "close")
  public PushClient pushClient(DispatchProperties properties, ServiceInstanceSelector selector) {
    return new GrpcPushClient(properties.connectNodes(), properties.push(), selector);
  }

  private static boolean standalone(StringRedisTemplate redis) {
    return redis.getConnectionFactory() instanceof LettuceConnectionFactory factory
        && !factory.isClusterAware();
  }

  /** 创建消息推送调度器。 */
  @Bean
  public PushDispatcher pushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DeviceRegistryReader deviceRegistryReader,
      OfflineMessageWriter offlineMessageWriter,
      DispatchProperties properties,
      PresenceReadMetrics presenceReadMetrics,
      DispatchPerfMetrics dispatchPerfMetrics,
      StringRedisTemplate redis,
      @Value("${nightim.dispatch.presence.joint-read:false}") boolean joint) {
    RedisShardReader reader =
        joint && standalone(redis)
            ? new RedisShardReader(
                redis,
                properties.presence().maxDevicesPerMember(),
                properties.offline().maxDevicesPerMember(),
                presenceReadMetrics)
            : null;
    return new PushDispatcher(
        routeLocator,
        pushClient,
        deviceRegistryReader,
        offlineMessageWriter,
        properties.push(),
        properties.presence(),
        presenceReadMetrics,
        dispatchPerfMetrics,
        reader);
  }

  /** 创建撤回推送调度器。 */
  @Bean
  public RecallPushDispatcher recallPushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DispatchProperties properties,
      PresenceReadMetrics presenceReadMetrics,
      DispatchPerfMetrics dispatchPerfMetrics) {
    return new RecallPushDispatcher(
        routeLocator,
        pushClient,
        properties.push(),
        properties.presence(),
        presenceReadMetrics,
        dispatchPerfMetrics);
  }

  /** 创建客户端 ACK 处理服务。 */
  @Bean
  public ClientAckService clientAckService(
      OfflineMessageStore offlineMessageStore, DispatchMetrics metrics) {
    return new ClientAckService(offlineMessageStore, metrics);
  }

  /** 内部 gRPC：Connect 上报 CLIENT_ACK。端口 0 表示系统分配，仅供测试。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public GracefulGrpcServer dispatchGrpcServer(
      DispatchProperties properties,
      ClientAckService clientAckService,
      ExecutorRegistry executorRegistry) {
    Server server =
        NettyServerBuilder.forPort(properties.grpc().port())
            .executor(executorRegistry.get("dispatch-ack-grpc"))
            .addService(clientAckService)
            .build();
    log.info("Dispatch gRPC server configured: port={}", properties.grpc().port());
    return new GracefulGrpcServer(server, 5);
  }

  /** 创建 JSON 序列化器。 */
  @Bean
  public ObjectMapper objectMapper() {
    // 事件契约允许加字段做滚动升级，旧消费端忽略未知字段而不是整批进死信。
    return new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  }

  /** 创建死信队列发布器。 */
  @Bean
  public DeadLetterQueue deadLetterQueue(DispatchProperties properties, ObjectMapper objectMapper) {
    return new RocketMqDeadLetterQueue(properties.mq(), objectMapper);
  }

  /** 创建消息创建事件消费者。 */
  @Bean
  public MessageCreatedConsumer messageCreatedConsumer(
      ObjectMapper objectMapper,
      PushDispatcher pushDispatcher,
      PushBatchMetrics pushBatchMetrics,
      DeadLetterQueue deadLetterQueue,
      DispatchProperties properties,
      DispatchPerfMetrics dispatchPerfMetrics) {
    return new MessageCreatedConsumer(
        objectMapper,
        pushDispatcher,
        pushBatchMetrics,
        deadLetterQueue,
        properties.mq().topic(),
        dispatchPerfMetrics);
  }

  /** 创建消息撤回事件消费者。 */
  @Bean
  public MessageRecalledConsumer messageRecalledConsumer(
      ObjectMapper objectMapper,
      RecallPushDispatcher recallPushDispatcher,
      DeadLetterQueue deadLetterQueue,
      DispatchProperties properties,
      DispatchPerfMetrics dispatchPerfMetrics) {
    return new MessageRecalledConsumer(
        objectMapper,
        recallPushDispatcher,
        deadLetterQueue,
        properties.mq().recallTopic(),
        dispatchPerfMetrics);
  }
}
