package com.nightim.dispatch.push;

import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstance;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.common.proto.push.v1.ConnectPushServiceGrpc;
import com.nightim.common.proto.push.v1.PushBatchRequest;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.dispatch.config.DispatchProperties;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 按 node_id 维护到各 Connect 实例的 gRPC Channel。 节点地址优先取 Nacos 中 Connect 实例的 metadata（node-id +
 * grpc-port）； 发现为空或不可用时回退到 nightim.dispatch.connect-nodes 配置。
 */
public class GrpcPushClient implements PushClient {

  private static final Logger log = LoggerFactory.getLogger(GrpcPushClient.class);

  private final Map<String, String> configuredNodes;
  private final ServiceInstanceSelector selector;
  private final long deadlineMs;
  private final Map<String, NodeChannel> channels = new ConcurrentHashMap<>();

  /** 创建仅用配置地址的推送客户端。 */
  public GrpcPushClient(Map<String, String> connectNodes, DispatchProperties.Push properties) {
    this(connectNodes, properties, ServiceInstanceSelector.empty());
  }

  /** 创建支持服务发现的推送客户端。 */
  public GrpcPushClient(
      Map<String, String> connectNodes,
      DispatchProperties.Push properties,
      ServiceInstanceSelector selector) {
    this.configuredNodes = Map.copyOf(connectNodes);
    this.deadlineMs = properties.deadlineMs();
    this.selector = selector;
    if (configuredNodes.isEmpty()) {
      log.warn(
          "No Connect node configured; Dispatch will not push until Nacos discovery or "
              + "nightim.dispatch.connect-nodes is available");
    }
  }

  /** 节点是否可解析出地址（发现实例优先，其次配置地址）。 */
  @Override
  public boolean isConfigured(String nodeId) {
    return nodeId != null && address(nodeId) != null;
  }

  /** 取节点通道并带 deadline 推送一批目标；地址未知时抛异常交给调用方转离线。 */
  @Override
  public PushBatchResponse pushBatch(String nodeId, List<PushTarget> targets) {
    String address = nodeId == null ? null : address(nodeId);
    if (address == null) {
      throw new IllegalArgumentException("Unknown Connect node: " + nodeId);
    }
    pruneStaleChannels(nodeId, address);
    NodeChannel node =
        channels.computeIfAbsent(nodeId + "@" + address, key -> channel(nodeId, address));
    if (node == null) {
      throw new IllegalStateException("Invalid Connect node address: " + nodeId);
    }
    PushBatchRequest request =
        PushBatchRequest.newBuilder().setNodeId(nodeId).addAllTargets(targets).build();
    return node.stub.withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).pushBatch(request);
  }

  /** 优先返回发现实例的地址，发现为空时回退配置地址。 */
  private String address(String nodeId) {
    String discovered = discoveredNodes().get(nodeId);
    if (discovered != null) {
      return discovered;
    }
    return configuredNodes.get(nodeId);
  }

  /** 从 Nacos 解析 Connect 实例的 node-id 到 grpc 地址；发现失败或无实例返回空表。 */
  private Map<String, String> discoveredNodes() {
    if (selector == null) {
      return Map.of();
    }
    List<ServiceInstance> instances;
    try {
      instances = selector.instances(NacosServices.CONNECT);
    } catch (RuntimeException e) {
      log.warn("Connect discovery failed, fallback to configured nodes: error={}", e.toString());
      return Map.of();
    }
    if (instances.isEmpty()) {
      return Map.of();
    }
    Map<String, String> nodes = new HashMap<>();
    for (ServiceInstance instance : instances) {
      String nodeId = instance.metadata("node-id");
      String grpcPort = instance.metadata("grpc-port");
      if (!instance.routable()
          || nodeId == null
          || nodeId.isBlank()
          || grpcPort == null
          || grpcPort.isBlank()) {
        continue;
      }
      int port;
      try {
        port = Integer.parseInt(grpcPort.trim());
      } catch (NumberFormatException e) {
        log.warn(
            "Connect instance has invalid grpc-port metadata: nodeId={}, grpcPort={}",
            nodeId,
            grpcPort);
        continue;
      }
      nodes.put(nodeId, instance.host() + ":" + port);
    }
    return nodes;
  }

  /** 把同一节点名下指向旧地址的通道从缓存移除并关闭，避免实例迁移后复用失效地址或泄漏通道。 */
  private void pruneStaleChannels(String nodeId, String address) {
    String activeKey = nodeId + "@" + address;
    String prefix = nodeId + "@";
    channels
        .entrySet()
        .removeIf(
            entry -> {
              if (!entry.getKey().startsWith(prefix) || entry.getKey().equals(activeKey)) {
                return false;
              }
              entry.getValue().channel.shutdown();
              return true;
            });
  }

  /** 关闭全部 gRPC 通道，最多等待 2 秒，超时强制关闭。 */
  @Override
  public void close() {
    channels
        .values()
        .forEach(
            node -> {
              node.channel.shutdown();
              try {
                if (!node.channel.awaitTermination(2, TimeUnit.SECONDS)) {
                  node.channel.shutdownNow();
                }
              } catch (InterruptedException e) {
                node.channel.shutdownNow();
                Thread.currentThread().interrupt();
              }
            });
    channels.clear();
  }

  /** 解析 host:port 建明文通道；地址或端口非法时记录告警并返回 null。 */
  private static NodeChannel channel(String nodeId, String address) {
    String trimmed = address.trim();
    int separator = trimmed.lastIndexOf(':');
    if (separator <= 0 || separator == trimmed.length() - 1) {
      log.warn("Connect node address must be host:port: nodeId={}, address={}", nodeId, address);
      return null;
    }
    String host = trimmed.substring(0, separator);
    int port;
    try {
      port = Integer.parseInt(trimmed.substring(separator + 1));
    } catch (NumberFormatException e) {
      log.warn("Connect node port is invalid: nodeId={}, address={}", nodeId, address);
      return null;
    }
    ManagedChannel channel = NettyChannelBuilder.forAddress(host, port).usePlaintext().build();
    return new NodeChannel(channel);
  }

  private static final class NodeChannel {

    private final ManagedChannel channel;
    private final ConnectPushServiceGrpc.ConnectPushServiceBlockingStub stub;

    /** 基于通道创建节点通道与阻塞桩。 */
    private NodeChannel(ManagedChannel channel) {
      this.channel = channel;
      this.stub = ConnectPushServiceGrpc.newBlockingStub(channel);
    }
  }
}
