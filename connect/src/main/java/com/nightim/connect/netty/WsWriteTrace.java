package com.nightim.connect.netty;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

/** WebSocket 写路径追踪标记：调用方在 writeAndFlush 前打上写类别与入队时间，出站处理器据此拆分队列等待与写出耗时。 */
public final class WsWriteTrace {

  static final AttributeKey<String> KIND = AttributeKey.valueOf("nightim.ws.write.kind");
  static final AttributeKey<Long> ENQUEUED_AT = AttributeKey.valueOf("nightim.ws.write.enqueuedAt");

  /** 工具类禁止实例化。 */
  private WsWriteTrace() {}

  /** 在写请求入队前记录写类别与当前纳秒时间；未打标记的握手等帧不计入业务写耗时。 */
  public static void mark(Channel channel, String kind) {
    if (channel == null) {
      return;
    }
    channel.attr(KIND).set(kind);
    channel.attr(ENQUEUED_AT).set(System.nanoTime());
  }
}
