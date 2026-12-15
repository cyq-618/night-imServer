package com.nightim.connect.config;

import com.nightim.connect.presence.PresenceWriteMode;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightim.connect")
public record ConnectProperties(
    /** 本节点标识。 */
    String nodeId,
    /** WebSocket 接入配置。 */
    Ws ws,
    /** PushBatch gRPC 配置。 */
    Grpc grpc,
    /** 鉴权配置。 */
    Auth auth,
    /** 到 Message 的 gRPC 配置。 */
    MessageGrpc messageGrpc,
    /** 到 Dispatch 的 gRPC 配置。 */
    DispatchGrpc dispatchGrpc,
    /** 连接与发送限额。 */
    Limits limits,
    /** Presence 配置。 */
    Presence presence,
    /** 设备注册表配置。 */
    DeviceRegistry deviceRegistry,
    /** Netty 资源参数。 */
    Netty netty) {

  /** 创建配置并补默认 Presence 与 Netty 参数，避免配置缺失时启动期空指针。 */
  public ConnectProperties {
    if (presence == null) {
      presence = new Presence(120_000L, PresenceWriteMode.V1, 64);
    }
    if (netty == null) {
      netty = new Netty(0, 1024, 0);
    }
  }

  /** WebSocket 监听端口、路径与子协议。 */
  public record Ws(
      /** 监听端口。 */
      int port,
      /** 握手路径。 */
      String path,
      /** 子协议名称。 */
      String subprotocol) {}

  /** Netty 资源参数。workerThreads=0 使用 Netty 默认值（2 * CPU）； maxConnections=0 表示不限制，非 0 时超出直接关闭，不进入握手。 */
  public record Netty(
      /** worker 线程数，0 表示 Netty 默认。 */
      int workerThreads,
      /** TCP backlog。 */
      int soBacklog,
      /** 单节点最大连接数，0 表示不限制。 */
      int maxConnections) {

    /** 创建 Netty 参数并修正非法取值。 */
    public Netty {
      if (workerThreads < 0) {
        workerThreads = 0;
      }
      if (soBacklog <= 0) {
        soBacklog = 1024;
      }
      if (maxConnections < 0) {
        maxConnections = 0;
      }
    }
  }

  /** PushBatch gRPC 监听端口。 */
  public record Grpc(
      /** 监听端口。 */
      int port) {}

  /** Presence 路由 TTL、写入模式与 V2 成员 Hash 物理保护上限配置。 */
  public record Presence(
      /** 路由 TTL 与设备逻辑过期时长（毫秒）。 */
      long ttlMs,
      /** 写入模式：V1 / DUAL_V1 / DUAL_V2 / V2，缺省 V1。 */
      PresenceWriteMode writeMode,
      /** 单成员 V2 Hash 的 Field 物理保护上限，缺省 64。 */
      int fieldHardLimit) {

    /** 规范化写入模式、TTL 与物理上限，非法值回落默认。 */
    public Presence {
      if (ttlMs <= 0) {
        ttlMs = 120_000L;
      }
      if (writeMode == null) {
        writeMode = PresenceWriteMode.V1;
      }
      if (fieldHardLimit <= 0) {
        fieldHardLimit = 64;
      }
    }
  }

  /** 成员已知设备注册表：AUTH 成功时记录 device_id 与最近认证时间， 供 Dispatch 为离线设备补建离线缓存；TTL 与离线同步有效期一致（30 天）。 */
  public record DeviceRegistry(
      /** 设备注册表过期时长（毫秒）。 */
      long ttlMs,
      /** 每成员保留的设备数上限。 */
      int maxDevices) {

    /** 创建设备注册表配置并补默认值。 */
    public DeviceRegistry {
      if (ttlMs <= 0) {
        ttlMs = 2_592_000_000L;
      }
      if (maxDevices <= 0) {
        maxDevices = 20;
      }
    }
  }

  /** 鉴权参数：公钥路径、签发方、受众与时钟偏差。 */
  public record Auth(
      /** PEM 公钥文件路径。 */
      String publicKeyPath,
      /** 期望的签发方。 */
      String issuer,
      /** 期望的受众。 */
      String audience,
      /** 允许的时钟偏差（秒）。 */
      long clockSkewSeconds) {}

  /** 到 Message 的 gRPC 连接参数。 */
  public record MessageGrpc(
      /** 服务地址。 */
      String host,
      /** 服务端口。 */
      int port,
      /** 调用超时（毫秒）。 */
      long deadlineMs) {}

  /** Connect -> Dispatch 的客户端 ACK 上报通道。 */
  public record DispatchGrpc(
      /** 服务地址。 */
      String host,
      /** 服务端口。 */
      int port,
      /** 调用超时（毫秒）。 */
      long deadlineMs) {

    /** 创建 Dispatch 通道参数并补默认值。 */
    public DispatchGrpc {
      if (host == null || host.isBlank()) {
        host = "127.0.0.1";
      }
      if (port <= 0) {
        port = 9002;
      }
      if (deadlineMs <= 0) {
        deadlineMs = 2000L;
      }
    }
  }

  /** 连接、帧与发送频率限额。 */
  public record Limits(
      /** 单帧最大字节数。 */
      int maxFrameBytes,
      /** 文本消息最大字节数。 */
      int maxTextBytes,
      /** 心跳间隔（毫秒）。 */
      int heartbeatIntervalMs,
      /** 读空闲超时（毫秒）。 */
      int heartbeatTimeoutMs,
      /** 首帧鉴权超时（毫秒）。 */
      int authTimeoutMs,
      /** 单连接每秒发送额度。 */
      int sendRatePerSecond,
      /** 单 IP 未认证连接上限。 */
      int maxUnauthenticatedPerIp,
      /** 单 IP 每秒握手上限。 */
      int handshakeRatePerSecond,
      /** 单连接最长存活时长（毫秒）。 */
      long maxConnectionLifetimeMs,
      /** 写缓冲高水位字节数。 */
      long writeBufferLimitBytes) {}
}
