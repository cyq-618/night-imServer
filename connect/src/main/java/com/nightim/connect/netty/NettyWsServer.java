package com.nightim.connect.netty;

import com.nightim.common.proto.ws.v1.Kick;
import com.nightim.common.proto.ws.v1.KickReason;
import com.nightim.common.proto.ws.v1.WsEnvelope;
import com.nightim.connect.ack.AckReporter;
import com.nightim.connect.auth.JwtVerifier;
import com.nightim.connect.config.ConnectProperties;
import com.nightim.connect.message.MessageSender;
import com.nightim.connect.metrics.ConnectMetrics;
import com.nightim.connect.metrics.ConnectPerfMetrics;
import com.nightim.connect.presence.PresenceStore;
import com.nightim.connect.read.ReadReceiptPublisher;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.GlobalEventExecutor;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Netty WebSocket 入口。只做协议接入与转发，不承载业务事务。 */
public class NettyWsServer {

  private static final Logger log = LoggerFactory.getLogger(NettyWsServer.class);

  private final ConnectProperties properties;
  private final ChannelGroup channels = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
  private final WsFrameHandler handler;
  private final ConnectMetrics metrics;
  private final ConnectPerfMetrics perfMetrics;
  private final AtomicInteger activeConnections = new AtomicInteger();
  private EventLoopGroup bossGroup;
  private EventLoopGroup workerGroup;
  private Channel serverChannel;
  private volatile int boundPort;

  /** 创建 WebSocket 服务并构造共享帧处理器（默认不带 D02 耗时指标）。 */
  public NettyWsServer(
      ConnectProperties properties,
      JwtVerifier jwtVerifier,
      MessageSender messageSender,
      ConnectionGuard connectionGuard,
      PresenceStore presenceStore,
      ConnectionRegistry connectionRegistry,
      AckReporter ackReporter,
      ReadReceiptPublisher readReceiptPublisher,
      ConnectMetrics connectMetrics) {
    this(
        properties,
        jwtVerifier,
        messageSender,
        connectionGuard,
        presenceStore,
        connectionRegistry,
        ackReporter,
        readReceiptPublisher,
        connectMetrics,
        ConnectPerfMetrics.noop());
  }

  /** 创建带发送转发与 WebSocket 写耗时指标的 WebSocket 服务。 */
  public NettyWsServer(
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
    this.properties = properties;
    this.metrics = connectMetrics;
    this.perfMetrics = connectPerfMetrics == null ? ConnectPerfMetrics.noop() : connectPerfMetrics;
    this.handler =
        new WsFrameHandler(
            properties,
            jwtVerifier,
            messageSender,
            connectionGuard,
            presenceStore,
            connectionRegistry,
            ackReporter,
            readReceiptPublisher,
            channels,
            connectMetrics,
            this.perfMetrics);
  }

  /** 启动服务并装配 pipeline；端口配置为 0 时由系统分配。 */
  public void start() throws InterruptedException {
    ConnectProperties.Netty netty = properties.netty();
    bossGroup = new NioEventLoopGroup(1);
    // workerThreads=0 交给 Netty 默认值（2 * CPU），高核数机器上避免线程过多。
    workerGroup =
        netty.workerThreads() > 0
            ? new NioEventLoopGroup(netty.workerThreads())
            : new NioEventLoopGroup();
    int highWaterMark =
        (int) Math.min(Integer.MAX_VALUE, properties.limits().writeBufferLimitBytes());
    int lowWaterMark = Math.min(32 * 1024, highWaterMark / 2);
    ServerBootstrap bootstrap =
        new ServerBootstrap()
            .group(bossGroup, workerGroup)
            .channel(NioServerSocketChannel.class)
            .option(ChannelOption.SO_BACKLOG, netty.soBacklog())
            .childOption(ChannelOption.TCP_NODELAY, true)
            .childOption(ChannelOption.SO_KEEPALIVE, true)
            .childOption(
                ChannelOption.WRITE_BUFFER_WATER_MARK,
                new WriteBufferWaterMark(lowWaterMark, highWaterMark))
            .childHandler(
                new ChannelInitializer<SocketChannel>() {
                  /** 装配新连接的限流、HTTP/WebSocket 编解码与业务处理器。 */
                  @Override
                  protected void initChannel(SocketChannel channel) {
                    ChannelPipeline pipeline = channel.pipeline();
                    pipeline.addLast(
                        new ConnectionLimitHandler(
                            activeConnections,
                            netty.maxConnections(),
                            metrics::connectionRejected));
                    pipeline.addLast(new HttpServerCodec());
                    pipeline.addLast(new HttpObjectAggregator(properties.limits().maxFrameBytes()));
                    pipeline.addLast(
                        new WebSocketServerProtocolHandler(
                            properties.ws().path(),
                            properties.ws().subprotocol(),
                            true,
                            properties.limits().maxFrameBytes()));
                    // 聚合分片帧：客户端对较大载荷会分片（FIN=0 + Continuation），未聚合会被误判为坏帧或静默丢弃。
                    pipeline.addLast(
                        new WebSocketFrameAggregator(properties.limits().maxFrameBytes()));
                    pipeline.addLast(
                        new IdleStateHandler(
                            properties.limits().heartbeatTimeoutMs(), 0, 0, TimeUnit.MILLISECONDS));
                    // 出站写追踪：仅对带写类别标记的业务帧记录队列等待与写出耗时。
                    pipeline.addLast(new WsWriteTraceHandler(perfMetrics));
                    pipeline.addLast(handler);
                  }
                });
    serverChannel = bootstrap.bind(properties.ws().port()).sync().channel();
    boundPort = ((InetSocketAddress) serverChannel.localAddress()).getPort();
    log.info(
        "Connect WebSocket server started: port={}, path={}, subprotocol={}",
        boundPort,
        properties.ws().path(),
        properties.ws().subprotocol());
  }

  /** 停机：先向所有连接广播 KICK，再关闭服务端与事件循环。 */
  public void stop() {
    WsEnvelope kick =
        WsEnvelope.newBuilder()
            .setProtocolVersion(1)
            .setCommand(com.nightim.common.proto.ws.v1.Command.KICK)
            .setTimestamp(System.currentTimeMillis())
            .setKick(Kick.newBuilder().setReason(KickReason.SERVER_SHUTTING_DOWN))
            .build();
    // ChannelGroupFuture 不是 ChannelFuture，不能在组上直接挂 CLOSE 监听。
    channels
        .writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(kick.toByteArray())))
        .addListener(future -> channels.close());
    if (serverChannel != null) {
      serverChannel.close();
    }
    if (bossGroup != null) {
      bossGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS);
    }
    if (workerGroup != null) {
      workerGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS);
    }
    log.info("Connect WebSocket server stopped");
  }

  /** 测试使用：端口配置为 0 时返回实际绑定端口。 */
  public int port() {
    return boundPort;
  }
}
