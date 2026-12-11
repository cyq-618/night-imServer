package com.nightim.connect.netty;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 单节点 TCP 连接上限。计数包含尚未完成握手的连接， 防止握手风暴或半开连接耗尽文件句柄；maxConnections=0 表示不限制。 每个 Channel 独立实例，计数在
 * channelActive/channelInactive 成对增减。
 */
public class ConnectionLimitHandler extends ChannelInboundHandlerAdapter {

  private static final Logger log = LoggerFactory.getLogger(ConnectionLimitHandler.class);

  private final AtomicInteger activeConnections;
  private final int maxConnections;
  private final Runnable onRejected;
  private boolean counted;

  /** 创建连接上限处理器，绑定共享计数、上限与拒绝回调。 */
  public ConnectionLimitHandler(
      AtomicInteger activeConnections, int maxConnections, Runnable onRejected) {
    this.activeConnections = activeConnections;
    this.maxConnections = maxConnections;
    this.onRejected = onRejected;
  }

  /** 超过单节点连接上限时计数回退、上报拒绝并关闭，不进入握手。 */
  @Override
  public void channelActive(ChannelHandlerContext ctx) throws Exception {
    if (maxConnections > 0) {
      if (activeConnections.incrementAndGet() > maxConnections) {
        activeConnections.decrementAndGet();
        if (onRejected != null) {
          onRejected.run();
        }
        log.info(
            "WebSocket connection limit reached: max={}, remote={}",
            maxConnections,
            ctx.channel().remoteAddress());
        ctx.close();
        return;
      }
      counted = true;
    }
    super.channelActive(ctx);
  }

  /** 释放本连接占用的计数并传递关闭事件。 */
  @Override
  public void channelInactive(ChannelHandlerContext ctx) throws Exception {
    if (counted) {
      activeConnections.decrementAndGet();
      counted = false;
    }
    super.channelInactive(ctx);
  }
}
