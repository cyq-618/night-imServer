package com.nightim.connect.config;

import com.nightim.common.executor.ExecutorDefinition;
import com.nightim.common.executor.ExecutorRegistry;
import com.nightim.common.grpc.GracefulGrpcServer;
import com.nightim.common.metrics.JvmMetrics;
import com.nightim.common.metrics.MetricsHttpServer;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.connect.ack.AckReporter;
import com.nightim.connect.ack.GrpcAckReporter;
import com.nightim.connect.auth.JwtVerifier;
import com.nightim.connect.message.GrpcMessageSender;
import com.nightim.connect.message.MessageSender;
import com.nightim.connect.metrics.ConnectMetrics;
import com.nightim.connect.metrics.ConnectPerfMetrics;
import com.nightim.connect.metrics.PresenceMetrics;
import com.nightim.connect.netty.ConnectionGuard;
import com.nightim.connect.netty.ConnectionRegistry;
import com.nightim.connect.netty.NettyWsServer;
import com.nightim.connect.presence.PresenceStore;
import com.nightim.connect.presence.RedisPresenceStore;
import com.nightim.connect.push.ConnectPushService;
import com.nightim.connect.read.ReadReceiptPublisher;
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
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
@EnableConfigurationProperties({ConnectProperties.class, ConnectMetricsProperties.class})
public class ConnectConfiguration {

  private static final Logger log = LoggerFactory.getLogger(ConnectConfiguration.class);

  /** 创建基于公钥文件的 JWT 验签器。 */
  @Bean
  public JwtVerifier jwtVerifier(ConnectProperties properties) {
    return JwtVerifier.fromPem(properties.auth());
  }

  /** 创建到 Message 的 gRPC 发送器。 */
  @Bean(destroyMethod = "close")
  public MessageSender messageSender(
      ConnectProperties properties, ServiceInstanceSelector selector) {
    return new GrpcMessageSender(properties.messageGrpc(), selector);
  }

  /** 创建未认证连接与握手限流守卫。 */
  @Bean
  public ConnectionGuard connectionGuard(ConnectProperties properties) {
    return new ConnectionGuard(
        properties.limits().maxUnauthenticatedPerIp(),
        properties.limits().handshakeRatePerSecond());
  }

  /** 创建 Connect 线程池目录：Presence 写队列与推送 gRPC 服务隔离。 */
  @Bean
  public ExecutorRegistry connectExecutorRegistry(
      PrometheusMeterRegistry registry,
      @Value("${nightim.connect.executor.presence.queue-capacity:8192}") int presenceQueueCapacity,
      @Value("${nightim.connect.executor.push-grpc.threads:8}") int pushThreads,
      @Value("${nightim.connect.executor.push-grpc.queue-capacity:64}") int pushQueueCapacity) {
    return new ExecutorRegistry(
        List.of(
            new ExecutorDefinition(
                "connect-presence",
                1,
                1,
                presenceQueueCapacity,
                ExecutorDefinition.RejectionPolicy.ABORT,
                2),
            new ExecutorDefinition(
                "connect-push-grpc",
                pushThreads,
                pushThreads,
                pushQueueCapacity,
                ExecutorDefinition.RejectionPolicy.ABORT,
                5)),
        registry);
  }

  /** 创建 Presence 写入指标记录器。 */
  @Bean
  public PresenceMetrics presenceMetrics(PrometheusMeterRegistry registry) {
    return new PresenceMetrics(registry);
  }

  /** 创建 Redis 版 Presence 存储与设备注册表，写任务交给受管单线程池，按写入模式选择 V1 / V2 / 双写 Lua。 */
  @Bean
  public PresenceStore presenceStore(
      StringRedisTemplate redisTemplate,
      ConnectProperties properties,
      ExecutorRegistry executorRegistry,
      PresenceMetrics metrics) {
    return new RedisPresenceStore(
        redisTemplate,
        properties.nodeId(),
        properties.presence().ttlMs(),
        properties.deviceRegistry().ttlMs(),
        properties.deviceRegistry().maxDevices(),
        properties.presence().writeMode(),
        properties.presence().fieldHardLimit(),
        executorRegistry.executor("connect-presence"),
        metrics);
  }

  /** 创建到 Dispatch 的 ACK 上报器。 */
  @Bean(destroyMethod = "close")
  public AckReporter ackReporter(ConnectProperties properties, ServiceInstanceSelector selector) {
    return new GrpcAckReporter(properties.dispatchGrpc(), selector);
  }

  /** 创建 connection_id 到已认证连接的注册表。 */
  @Bean
  public ConnectionRegistry connectionRegistry() {
    return new ConnectionRegistry();
  }

  /** 创建 Prometheus 注册表并绑定 JVM 指标。 */
  @Bean(destroyMethod = "close")
  public PrometheusMeterRegistry connectMeterRegistry() {
    PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    registry.config().commonTags("application", "night-im-connect");
    JvmMetrics.bind(registry);
    return registry;
  }

  /** 创建连接、认证、发送与推送计数器。 */
  @Bean
  public ConnectMetrics connectMetrics(
      PrometheusMeterRegistry registry, ConnectionRegistry connectionRegistry) {
    return new ConnectMetrics(registry, connectionRegistry);
  }

  /** 创建发送转发、gRPC 调用与 WebSocket 写耗时专项指标。 */
  @Bean
  public ConnectPerfMetrics connectPerfMetrics(
      PrometheusMeterRegistry registry,
      @Value("${nightim.observability.metrics-enabled:true}") boolean metricsEnabled,
      @Value("${nightim.observability.trace-sample-permille:0}") int traceSamplePermille) {
    return new ConnectPerfMetrics(registry, metricsEnabled, traceSamplePermille);
  }

  /** 在独立端口暴露指标与健康检查。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public MetricsHttpServer connectMetricsHttpServer(
      PrometheusMeterRegistry registry, ConnectMetricsProperties properties) throws IOException {
    return new MetricsHttpServer(registry, properties.port());
  }

  /** 创建 WebSocket 服务并注入帧处理所需依赖。 */
  @Bean(initMethod = "start", destroyMethod = "stop")
  public NettyWsServer nettyWsServer(
      ConnectProperties properties,
      JwtVerifier jwtVerifier,
      MessageSender messageSender,
      ConnectionGuard connectionGuard,
      PresenceStore presenceStore,
      ConnectionRegistry connectionRegistry,
      AckReporter ackReporter,
      ReadReceiptPublisher readReceiptPublisher,
      ConnectMetrics connectMetrics,
      ConnectPerfMetrics connectPerfMetrics) {
    return new NettyWsServer(
        properties,
        jwtVerifier,
        messageSender,
        connectionGuard,
        presenceStore,
        connectionRegistry,
        ackReporter,
        readReceiptPublisher,
        connectMetrics,
        connectPerfMetrics);
  }

  /** 构建并托管 PushBatch gRPC 服务，供 Dispatch 推送消息与撤回事件。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public GracefulGrpcServer connectPushGrpcServer(
      ConnectProperties properties,
      ConnectionRegistry connectionRegistry,
      ConnectMetrics connectMetrics,
      ConnectPerfMetrics connectPerfMetrics,
      ExecutorRegistry executorRegistry) {
    Server server =
        NettyServerBuilder.forPort(properties.grpc().port())
            .executor(executorRegistry.get("connect-push-grpc"))
            .addService(
                new ConnectPushService(
                    properties.nodeId(), connectionRegistry, connectMetrics, connectPerfMetrics))
            .build();
    log.info(
        "Connect push gRPC server configured: port={}, nodeId={}",
        properties.grpc().port(),
        properties.nodeId());
    return new GracefulGrpcServer(server, 5);
  }
}
