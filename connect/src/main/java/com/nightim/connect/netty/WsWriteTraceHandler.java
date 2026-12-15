package com.nightim.connect.netty;

import com.nightim.connect.metrics.ConnectPerfMetrics;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;

/**
 * WebSocket 出站写追踪处理器。
 *
 * <p>调用方在 writeAndFlush 前通过 {@link WsWriteTrace} 标记类别与入队时间；本处理器在 EventLoop 执行写时记录「入队到实际写出」的队列等待，
 * 并在写 promise 完成时记录写出耗时。仅对带标记的业务帧计时，Netty 握手等未标记帧跳过。
 */
public class WsWriteTraceHandler extends ChannelOutboundHandlerAdapter {

  private final ConnectPerfMetrics metrics;

  /** 创建写追踪处理器。 */
  public WsWriteTraceHandler(ConnectPerfMetrics metrics) {
    this.metrics = metrics == null ? ConnectPerfMetrics.noop() : metrics;
  }

  /** 记录队列等待与写出耗时，不改变写出行为。 */
  @Override
  public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise)
      throws Exception {
    String kind = ctx.channel().attr(WsWriteTrace.KIND).get();
    Long enqueuedAt = ctx.channel().attr(WsWriteTrace.ENQUEUED_AT).get();
    if (kind != null && enqueuedAt != null) {
      long writeStart = System.nanoTime();
      metrics.writeWait(kind, writeStart - enqueuedAt);
      if (promise != null && !promise.isVoid()) {
        promise.addListener(
            future -> metrics.writeOut(kind, future.isSuccess(), System.nanoTime() - writeStart));
      }
    }
    super.write(ctx, msg, promise);
  }
}
