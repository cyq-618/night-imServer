package com.nightim.common.nacos;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * gRPC 客户端通道池：优先按 Nacos 发现结果轮询选实例，发现为空时回退到配置文件地址。 通道按 host:port 缓存；实例从 Nacos 消失后对应通道会被关闭。 gRPC
 * 目标必须用 forGrpc 创建：Nacos 实例的主端口通常是 HTTP/WS 端口，gRPC 端口在 metadata 里。
 */
public class GrpcChannelPool implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(GrpcChannelPool.class);
  private static final String FALLBACK_KEY = "fallback";

  private final String serviceName;
  private final ServiceInstanceSelector selector;
  private final String fallbackHost;
  private final int fallbackPort;
  private final Function<ServiceInstance, Integer> portResolver;
  private final BiFunction<String, Integer, ManagedChannel> channelFactory;
  private final Map<String, ManagedChannel> channels = new ConcurrentHashMap<>();
  private final AtomicInteger next = new AtomicInteger();

  /** 创建使用实例主端口的通道池。 */
  public GrpcChannelPool(
      String serviceName, ServiceInstanceSelector selector, String fallbackHost, int fallbackPort) {
    this(
        serviceName,
        selector,
        fallbackHost,
        fallbackPort,
        ServiceInstance::port,
        GrpcChannelPool::defaultChannel);
  }

  /** 从注册 metadata 的 grpc-port 解析目标端口，缺失时退回实例主端口。 */
  public static GrpcChannelPool forGrpc(
      String serviceName, ServiceInstanceSelector selector, String fallbackHost, int fallbackPort) {
    return forGrpc(
        serviceName, selector, fallbackHost, fallbackPort, GrpcChannelPool::defaultChannel);
  }

  /** 创建支持自定义通道工厂的 gRPC 通道池。 */
  static GrpcChannelPool forGrpc(
      String serviceName,
      ServiceInstanceSelector selector,
      String fallbackHost,
      int fallbackPort,
      BiFunction<String, Integer, ManagedChannel> channelFactory) {
    return new GrpcChannelPool(
        serviceName,
        selector,
        fallbackHost,
        fallbackPort,
        GrpcChannelPool::grpcPort,
        channelFactory);
  }

  /** 创建带自定义通道工厂、使用实例主端口的通道池。 */
  GrpcChannelPool(
      String serviceName,
      ServiceInstanceSelector selector,
      String fallbackHost,
      int fallbackPort,
      BiFunction<String, Integer, ManagedChannel> channelFactory) {
    this(serviceName, selector, fallbackHost, fallbackPort, ServiceInstance::port, channelFactory);
  }

  /** 创建带端口解析与通道工厂的通道池。 */
  GrpcChannelPool(
      String serviceName,
      ServiceInstanceSelector selector,
      String fallbackHost,
      int fallbackPort,
      Function<ServiceInstance, Integer> portResolver,
      BiFunction<String, Integer, ManagedChannel> channelFactory) {
    this.serviceName = serviceName;
    this.selector = selector;
    this.fallbackHost = fallbackHost;
    this.fallbackPort = fallbackPort;
    this.portResolver = portResolver;
    this.channelFactory = channelFactory;
  }

  /** 按发现结果轮询取一个通道；发现为空时回退配置地址，并清理失效通道。 */
  public ManagedChannel channel() {
    List<ServiceInstance> instances = discovered();
    if (instances.isEmpty()) {
      return channels.computeIfAbsent(
          FALLBACK_KEY, key -> channelFactory.apply(fallbackHost, fallbackPort));
    }
    ServiceInstance picked = instances.get(Math.floorMod(next.getAndIncrement(), instances.size()));
    int port = port(picked);
    String key = picked.host() + ":" + port;
    ManagedChannel channel =
        channels.computeIfAbsent(key, ignored -> channelFactory.apply(picked.host(), port));
    prune(
        instances.stream()
            .map(instance -> instance.host() + ":" + port(instance))
            .collect(Collectors.toSet()));
    return channel;
  }

  /** 优先用解析结果，为空或非正数时退回实例主端口。 */
  private int port(ServiceInstance instance) {
    Integer resolved = portResolver.apply(instance);
    return resolved == null || resolved <= 0 ? instance.port() : resolved;
  }

  /** 从 metadata 的 grpc-port 解析端口，缺失或非法时退回实例主端口。 */
  private static int grpcPort(ServiceInstance instance) {
    String value = instance.metadata("grpc-port");
    if (value != null && !value.isBlank()) {
      try {
        return Integer.parseInt(value.trim());
      } catch (NumberFormatException e) {
        log.warn(
            "Invalid grpc-port metadata, fallback to instance port: host={}, grpcPort={}",
            instance.host(),
            value);
      }
    }
    return instance.port();
  }

  /** 获取可路由实例；发现异常时告警并返回空列表以触发回退。 */
  private List<ServiceInstance> discovered() {
    if (selector == null) {
      return List.of();
    }
    try {
      return selector.instances(serviceName).stream().filter(ServiceInstance::routable).toList();
    } catch (RuntimeException e) {
      log.warn(
          "Service discovery failed, fallback to configured address: service={}, error={}",
          serviceName,
          e.toString());
      return List.of();
    }
  }

  /** 关闭并移除已不在发现结果中的通道，保留回退通道。 */
  private void prune(Set<String> activeKeys) {
    if (channels.size() <= 1) {
      return;
    }
    Iterator<Map.Entry<String, ManagedChannel>> iterator = channels.entrySet().iterator();
    while (iterator.hasNext()) {
      Map.Entry<String, ManagedChannel> entry = iterator.next();
      if (FALLBACK_KEY.equals(entry.getKey()) || activeKeys.contains(entry.getKey())) {
        continue;
      }
      iterator.remove();
      shutdown(entry.getValue());
    }
  }

  /** 创建明文传输的 gRPC 通道。 */
  private static ManagedChannel defaultChannel(String host, int port) {
    return ManagedChannelBuilder.forAddress(host, port).usePlaintext().build();
  }

  /** 优雅关闭通道，2 秒内未结束则强制关闭。 */
  private static void shutdown(ManagedChannel channel) {
    channel.shutdown();
    try {
      if (!channel.awaitTermination(2, TimeUnit.SECONDS)) {
        channel.shutdownNow();
      }
    } catch (InterruptedException e) {
      channel.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }

  /** 关闭并清空所有缓存的通道。 */
  @Override
  public void close() {
    channels.values().forEach(GrpcChannelPool::shutdown);
    channels.clear();
  }
}
