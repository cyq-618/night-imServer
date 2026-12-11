package com.nightim.connect.netty;

import com.nightim.connect.auth.ConnectionIdentity;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;

/** 连接级状态。所有字段只在所属 Channel 的 EventLoop 上修改（gRPC 回调只读 identity 快照）。 */
final class WsSession {

  static final AttributeKey<WsSession> KEY = AttributeKey.valueOf("nightim.ws.session");

  private final String connectionId = UUID.randomUUID().toString();
  private final SendRateLimiter sendLimiter;
  private volatile ConnectionIdentity identity;
  private volatile String ip;
  private volatile boolean ipSlotHeld;
  private volatile int authFailures;
  private ScheduledFuture<?> authTimeout;
  private ScheduledFuture<?> lifetimeTimeout;

  /** 创建会话并初始化单连接发送限流器。 */
  WsSession(int sendRatePerSecond) {
    this.sendLimiter = new SendRateLimiter(sendRatePerSecond);
  }

  /** 从 Channel 属性取会话，未初始化时抛出异常。 */
  static WsSession of(Channel channel) {
    WsSession session = channel.attr(KEY).get();
    if (session == null) {
      throw new IllegalStateException("WebSocket session not initialized");
    }
    return session;
  }

  /** 获取连接 ID。 */
  String connectionId() {
    return connectionId;
  }

  /** 获取单连接发送限流器。 */
  SendRateLimiter sendLimiter() {
    return sendLimiter;
  }

  /** 获取认证身份，未认证时为 null。 */
  ConnectionIdentity identity() {
    return identity;
  }

  /** 设置认证身份。 */
  void setIdentity(ConnectionIdentity identity) {
    this.identity = identity;
  }

  /** 获取客户端 IP。 */
  String ip() {
    return ip;
  }

  /** 设置客户端 IP。 */
  void setIp(String ip) {
    this.ip = ip;
  }

  /** 是否占用着未认证名额。 */
  boolean isIpSlotHeld() {
    return ipSlotHeld;
  }

  /** 设置是否占用未认证名额。 */
  void setIpSlotHeld(boolean ipSlotHeld) {
    this.ipSlotHeld = ipSlotHeld;
  }

  /** 鉴权失败次数加一并返回。 */
  int incrementAuthFailures() {
    return ++authFailures;
  }

  /** 获取首帧鉴权超时任务。 */
  ScheduledFuture<?> authTimeout() {
    return authTimeout;
  }

  /** 设置首帧鉴权超时任务。 */
  void setAuthTimeout(ScheduledFuture<?> authTimeout) {
    this.authTimeout = authTimeout;
  }

  /** 获取连接存活上限任务。 */
  ScheduledFuture<?> lifetimeTimeout() {
    return lifetimeTimeout;
  }

  /** 设置连接存活上限任务。 */
  void setLifetimeTimeout(ScheduledFuture<?> lifetimeTimeout) {
    this.lifetimeTimeout = lifetimeTimeout;
  }
}
