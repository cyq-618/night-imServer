package com.nightim.connect.netty;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.protobuf.InvalidProtocolBufferException;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.event.ReadReceiptEvent;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.ws.v1.AckItem;
import com.nightim.common.proto.ws.v1.AckStatus;
import com.nightim.common.proto.ws.v1.AuthResult;
import com.nightim.common.proto.ws.v1.ClientAckResult;
import com.nightim.common.proto.ws.v1.Command;
import com.nightim.common.proto.ws.v1.ErrorInfo;
import com.nightim.common.proto.ws.v1.Kick;
import com.nightim.common.proto.ws.v1.KickReason;
import com.nightim.common.proto.ws.v1.Pong;
import com.nightim.common.proto.ws.v1.ReadReceiptAck;
import com.nightim.common.proto.ws.v1.ReadReceiptBatch;
import com.nightim.common.proto.ws.v1.ReadReceiptItem;
import com.nightim.common.proto.ws.v1.SendMessageAck;
import com.nightim.common.proto.ws.v1.SendMessageRequest;
import com.nightim.common.proto.ws.v1.WsEnvelope;
import com.nightim.connect.ack.AckReporter;
import com.nightim.connect.auth.ConnectionIdentity;
import com.nightim.connect.auth.JwtVerifier;
import com.nightim.connect.config.ConnectProperties;
import com.nightim.connect.error.WsErrorCode;
import com.nightim.connect.message.MessageSender;
import com.nightim.connect.metrics.ConnectMetrics;
import com.nightim.connect.metrics.ConnectPerfMetrics;
import com.nightim.connect.presence.PresenceStore;
import com.nightim.connect.read.ReadReceiptPublisher;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.group.ChannelGroup;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleState;
import io.netty.handler.timeout.IdleStateEvent;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** WebSocket 帧处理：首帧 AUTH、心跳、发送转发、错误与踢下线。 无状态（连接状态在 WsSession 属性里），可被多个 Channel 共享。 */
@ChannelHandler.Sharable
public class WsFrameHandler extends SimpleChannelInboundHandler<WebSocketFrame> {

  private static final Logger log = LoggerFactory.getLogger(WsFrameHandler.class);

  private static final int PROTOCOL_VERSION = 1;
  private static final int MAX_AUTH_FAILURES = 3;
  private static final int MAX_ACK_ITEMS = 200;
  private static final int MAX_READ_RECEIPT_ITEMS = 200;
  private static final int MAX_FILE_ID_LENGTH = 36;

  private final ConnectProperties properties;
  private final JwtVerifier jwtVerifier;
  private final MessageSender messageSender;
  private final ConnectionGuard connectionGuard;
  private final PresenceStore presenceStore;
  private final ConnectionRegistry connectionRegistry;
  private final AckReporter ackReporter;
  private final ReadReceiptPublisher readReceiptPublisher;
  private final ChannelGroup channels;
  private final ConnectMetrics metrics;
  private final ConnectPerfMetrics perfMetrics;

  /** 创建帧处理器并保存转发所需依赖（默认不带 D02 阶段耗时指标）。 */
  public WsFrameHandler(
      ConnectProperties properties,
      JwtVerifier jwtVerifier,
      MessageSender messageSender,
      ConnectionGuard connectionGuard,
      PresenceStore presenceStore,
      ConnectionRegistry connectionRegistry,
      AckReporter ackReporter,
      ReadReceiptPublisher readReceiptPublisher,
      ChannelGroup channels,
      ConnectMetrics metrics) {
    this(
        properties,
        jwtVerifier,
        messageSender,
        connectionGuard,
        presenceStore,
        connectionRegistry,
        ackReporter,
        readReceiptPublisher,
        channels,
        metrics,
        ConnectPerfMetrics.noop());
  }

  /** 创建带发送转发、gRPC 调用与 WebSocket 写耗时指标的帧处理器。 */
  public WsFrameHandler(
      ConnectProperties properties,
      JwtVerifier jwtVerifier,
      MessageSender messageSender,
      ConnectionGuard connectionGuard,
      PresenceStore presenceStore,
      ConnectionRegistry connectionRegistry,
      AckReporter ackReporter,
      ReadReceiptPublisher readReceiptPublisher,
      ChannelGroup channels,
      ConnectMetrics metrics,
      ConnectPerfMetrics perfMetrics) {
    this.properties = properties;
    this.jwtVerifier = jwtVerifier;
    this.messageSender = messageSender;
    this.connectionGuard = connectionGuard;
    this.presenceStore = presenceStore;
    this.connectionRegistry = connectionRegistry;
    this.ackReporter = ackReporter;
    this.readReceiptPublisher = readReceiptPublisher;
    this.channels = channels;
    this.metrics = metrics;
    this.perfMetrics = perfMetrics == null ? ConnectPerfMetrics.noop() : perfMetrics;
  }

  /** 新连接建立：初始化会话、按 IP 限流与未认证名额，超限直接关闭，并启动首帧鉴权超时。 */
  @Override
  public void channelActive(ChannelHandlerContext ctx) throws Exception {
    WsSession session = new WsSession(properties.limits().sendRatePerSecond());
    ctx.channel().attr(WsSession.KEY).set(session);
    String ip = remoteIp(ctx.channel());
    session.setIp(ip);
    if (ip != null) {
      if (!connectionGuard.tryHandshake(ip)) {
        log.info("WebSocket handshake rate limited: ip={}", ip);
        ctx.close();
        return;
      }
      if (!connectionGuard.tryAcquireUnauthenticated(ip)) {
        log.info("WebSocket unauthenticated connection limit reached: ip={}", ip);
        ctx.close();
        return;
      }
      session.setIpSlotHeld(true);
    }
    ScheduledFuture<?> timeout =
        ctx.executor()
            .schedule(
                () -> onAuthTimeout(ctx),
                properties.limits().authTimeoutMs(),
                TimeUnit.MILLISECONDS);
    session.setAuthTimeout(timeout);
    super.channelActive(ctx);
  }

  /** 处理握手完成时校验子协议、读空闲超时关闭连接。 */
  @Override
  public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
    if (evt instanceof WebSocketServerProtocolHandler.HandshakeComplete complete) {
      if (!properties.ws().subprotocol().equals(complete.selectedSubprotocol())) {
        writeError(
            ctx, null, CommonErrorCode.INVALID_ARGUMENT, "子协议必须是 " + properties.ws().subprotocol());
        ctx.close();
        return;
      }
      channels.add(ctx.channel());
      return;
    }
    if (evt instanceof IdleStateEvent idle && idle.state() == IdleState.READER_IDLE) {
      WsSession session = ctx.channel().attr(WsSession.KEY).get();
      log.debug(
          "WebSocket idle timeout: connectionId={}",
          session == null ? null : session.connectionId());
      ctx.close();
      return;
    }
    super.userEventTriggered(ctx, evt);
  }

  /** 帧入口：仅接受二进制帧，解析后按命令分发；未认证的非 AUTH 帧计入失败次数。 */
  @Override
  protected void channelRead0(ChannelHandlerContext ctx, WebSocketFrame frame) {
    long receivedNanos = System.nanoTime();
    if (frame instanceof TextWebSocketFrame) {
      writeError(ctx, null, CommonErrorCode.INVALID_ARGUMENT, "只接受二进制帧");
      ctx.close();
      return;
    }
    if (!(frame instanceof BinaryWebSocketFrame)) {
      return;
    }
    WsEnvelope envelope;
    try {
      envelope = WsEnvelope.parseFrom(ByteBufUtil.getBytes(frame.content()));
    } catch (InvalidProtocolBufferException e) {
      writeError(ctx, null, WsErrorCode.MALFORMED_FRAME, WsErrorCode.MALFORMED_FRAME.message());
      ctx.close();
      return;
    }
    if (envelope.getProtocolVersion() != PROTOCOL_VERSION) {
      writeError(
          ctx,
          envelope.getRequestId(),
          WsErrorCode.UNSUPPORTED_PROTOCOL_VERSION,
          WsErrorCode.UNSUPPORTED_PROTOCOL_VERSION.message());
      ctx.close();
      return;
    }

    WsSession session = WsSession.of(ctx.channel());
    if (envelope.getCommand() == Command.AUTH) {
      handleAuth(ctx, session, envelope);
      return;
    }
    if (session.identity() == null) {
      handleUnauthenticatedFrame(ctx, session, envelope);
      return;
    }
    switch (envelope.getCommand()) {
      case PING -> {
        renewPresence(session);
        writePong(ctx, envelope);
      }
      case SEND_MESSAGE -> handleSendMessage(ctx, session, envelope, receivedNanos);
      case CLIENT_ACK -> handleClientAck(ctx, session, envelope);
      case READ_RECEIPT_BATCH -> handleReadReceiptBatch(ctx, session, envelope);
      default ->
          writeError(
              ctx,
              envelope.getRequestId(),
              WsErrorCode.UNSUPPORTED_COMMAND,
              WsErrorCode.UNSUPPORTED_COMMAND.message());
    }
  }

  /** 首帧鉴权：验签 token 后绑定身份、登记连接与 Presence，回 AUTH_RESULT；失败即关闭。 */
  private void handleAuth(ChannelHandlerContext ctx, WsSession session, WsEnvelope envelope) {
    if (session.identity() != null) {
      writeError(
          ctx,
          envelope.getRequestId(),
          WsErrorCode.ALREADY_AUTHENTICATED,
          WsErrorCode.ALREADY_AUTHENTICATED.message());
      return;
    }
    try {
      ConnectionIdentity identity = jwtVerifier.verify(envelope.getAuth().getAccessToken());
      session.setIdentity(identity);
      // 已认证连接才能接收 PushBatch；与 Presence 注册解耦，Redis 故障不影响推送路由表。
      connectionRegistry.register(session.connectionId(), identity, ctx.channel());
      cancel(session.authTimeout());
      session.setAuthTimeout(null);
      releaseIpSlot(session);
      // Presence 是可重建的路由缓存而非权威；Redis 异常不阻断 AUTH，注册失败只告警。
      presenceStore.register(
          identity.tenantId(), identity.memberId(), identity.deviceId(), session.connectionId());
      writeAuthResult(ctx, envelope.getRequestId(), true, null);
      long lifetime = properties.limits().maxConnectionLifetimeMs();
      session.setLifetimeTimeout(
          ctx.executor()
              .schedule(
                  () -> {
                    writeKick(ctx, KickReason.CONNECTION_EXPIRED);
                    ctx.close();
                  },
                  lifetime,
                  TimeUnit.MILLISECONDS));
      log.info(
          "WebSocket authenticated: connectionId={}, tenantId={}, memberId={}, deviceId={}",
          session.connectionId(),
          identity.tenantId(),
          identity.memberId(),
          identity.deviceId());
    } catch (BusinessException e) {
      log.info(
          "WebSocket authentication failed: connectionId={}, code={}",
          session.connectionId(),
          e.errorCode().code());
      writeAuthResult(ctx, envelope.getRequestId(), false, e.errorCode());
      ctx.close();
    }
  }

  /** 未认证帧累计失败次数，达到上限回错误并关闭，否则返回 UNAUTHENTICATED。 */
  private void handleUnauthenticatedFrame(
      ChannelHandlerContext ctx, WsSession session, WsEnvelope envelope) {
    int failures = session.incrementAuthFailures();
    if (failures >= MAX_AUTH_FAILURES) {
      writeError(
          ctx,
          envelope.getRequestId(),
          WsErrorCode.AUTH_ATTEMPTS_EXCEEDED,
          WsErrorCode.AUTH_ATTEMPTS_EXCEEDED.message());
      ctx.close();
      return;
    }
    writeError(
        ctx,
        envelope.getRequestId(),
        CommonErrorCode.UNAUTHENTICATED,
        CommonErrorCode.UNAUTHENTICATED.message());
  }

  /** 校验会话、类型与长度并限流后异步转发 Message，成功/失败都回 SEND_ACK。 */
  private void handleSendMessage(
      ChannelHandlerContext ctx, WsSession session, WsEnvelope envelope, long receivedNanos) {
    SendMessageRequest request = envelope.getSendMessage();
    String requestId = envelope.getRequestId();
    String clientMsgId = envelope.getClientMsgId();

    if (!isPositiveLong(request.getConversationId()) || clientMsgId.isBlank()) {
      writeSendAckError(ctx, envelope, CommonErrorCode.INVALID_ARGUMENT);
      return;
    }
    String text = request.getText();
    String fileId = request.getFileId();
    switch (request.getType()) {
      case TEXT -> {
        if (!fileId.isEmpty() || text.isEmpty()) {
          writeSendAckError(ctx, envelope, CommonErrorCode.INVALID_ARGUMENT);
          return;
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > properties.limits().maxTextBytes()) {
          writeSendAckError(ctx, envelope, CommonErrorCode.PAYLOAD_TOO_LARGE);
          return;
        }
      }
      case IMAGE, FILE, VOICE -> {
        // 附件消息只携带 file_id（上传凭证签发），不携带文本正文。
        if (fileId.isEmpty() || fileId.length() > MAX_FILE_ID_LENGTH || !text.isEmpty()) {
          writeSendAckError(ctx, envelope, CommonErrorCode.INVALID_ARGUMENT);
          return;
        }
      }
      default -> {
        writeSendAckError(ctx, envelope, CommonErrorCode.INVALID_ARGUMENT);
        return;
      }
    }
    if (!session.sendLimiter().tryAcquire()) {
      long retryAfter = session.sendLimiter().retryAfterMillis();
      writeError(
          ctx,
          requestId,
          CommonErrorCode.RATE_LIMITED,
          CommonErrorCode.RATE_LIMITED.message(),
          (int) Math.max(1L, retryAfter));
      return;
    }

    ConnectionIdentity identity = session.identity();
    final ListenableFuture<SendMessageGrpcResponse> future;
    long forwardStart = System.nanoTime();
    perfMetrics.receivedToForward(forwardStart - receivedNanos);
    final long grpcStart = forwardStart;
    try {
      future =
          messageSender.send(
              identity.tenantId(),
              identity.memberId(),
              identity.deviceId(),
              request.getConversationId(),
              clientMsgId,
              request.getType(),
              text,
              fileId,
              envelope.getTimestamp());
    } catch (RuntimeException e) {
      perfMetrics.grpcDuration(false, System.nanoTime() - grpcStart);
      // 通道获取失败是单条消息的可重试错误，不能放大成整条连接被断开。
      log.warn(
          "SendMessage channel unavailable: connectionId={}, error={}",
          session.connectionId(),
          e.toString());
      writeSendAckError(
          ctx,
          requestId,
          clientMsgId,
          request.getConversationId(),
          CommonErrorCode.SERVICE_UNAVAILABLE);
      return;
    }
    Futures.addCallback(
        future,
        new FutureCallback<>() {
          /** 转发成功时回 SEND_ACK。 */
          @Override
          public void onSuccess(SendMessageGrpcResponse result) {
            perfMetrics.grpcDuration(true, System.nanoTime() - grpcStart);
            writeSendAck(ctx, requestId, clientMsgId, result);
          }

          /** 转发失败且连接仍活时回可重试的 SEND_ACK。 */
          @Override
          public void onFailure(Throwable error) {
            perfMetrics.grpcDuration(false, System.nanoTime() - grpcStart);
            if (!ctx.channel().isActive()) {
              return;
            }
            log.warn(
                "SendMessage gRPC call failed: connectionId={}, error={}",
                session.connectionId(),
                error.toString());
            writeSendAckError(
                ctx,
                requestId,
                clientMsgId,
                request.getConversationId(),
                CommonErrorCode.SERVICE_UNAVAILABLE);
          }
        },
        MoreExecutors.directExecutor());
  }

  /**
   * 客户端接收 ACK：只用于删除该设备的离线副本，不代表已读。 默认不回帧；客户端显式 want_result=true 时，在 Dispatch 返回后异步回
   * CLIENT_ACK_RESULT。 校验与转发都在 EventLoop 上做，gRPC 调用是 future stub，不阻塞。
   */
  private void handleClientAck(ChannelHandlerContext ctx, WsSession session, WsEnvelope envelope) {
    List<AckItem> items = envelope.getClientAck().getItemsList();
    if (items.isEmpty()) {
      return;
    }
    if (items.size() > MAX_ACK_ITEMS) {
      writeError(
          ctx,
          envelope.getRequestId(),
          CommonErrorCode.INVALID_ARGUMENT,
          "单次 CLIENT_ACK 最多 " + MAX_ACK_ITEMS + " 条");
      return;
    }
    List<AckItem> accepted = new ArrayList<>(items.size());
    for (AckItem item : items) {
      if (isPositiveLong(item.getConversationId()) && item.getSeq() > 0) {
        accepted.add(item);
      }
    }
    if (accepted.isEmpty()) {
      writeError(
          ctx,
          envelope.getRequestId(),
          CommonErrorCode.INVALID_ARGUMENT,
          "CLIENT_ACK 缺少有效的 conversation_id/seq");
      return;
    }
    ConnectionIdentity identity = session.identity();
    ListenableFuture<Integer> report =
        ackReporter.report(identity.tenantId(), identity.memberId(), identity.deviceId(), accepted);
    if (!envelope.getClientAck().getWantResult()) {
      return;
    }
    String requestId = envelope.getRequestId();
    String connectionId = session.connectionId();
    int acceptedCount = accepted.size();
    Futures.addCallback(
        report,
        new FutureCallback<>() {
          /** 上报成功时回 CLIENT_ACK_RESULT。 */
          @Override
          public void onSuccess(Integer removed) {
            writeClientAckResult(
                ctx, requestId, acceptedCount, removed == null ? 0 : removed, null);
          }

          /** 上报失败且连接仍活时回带错误的结果帧。 */
          @Override
          public void onFailure(Throwable error) {
            if (!ctx.channel().isActive()) {
              return;
            }
            // 只影响结果回帧；离线副本仍由 TTL 与后续同步兜底，客户端可安全重试同一批 ACK。
            log.debug(
                "ClientAck result unavailable: connectionId={}, error={}",
                connectionId,
                error.toString());
            writeClientAckResult(
                ctx, requestId, acceptedCount, 0, CommonErrorCode.SERVICE_UNAVAILABLE);
          }
        },
        MoreExecutors.directExecutor());
  }

  /**
   * 批量已读上报：校验形状后按 tenantId:senderId 异步直投 MQ，投递完成再回 READ_RECEIPT_ACK。 身份只取鉴权上下文；非法项跳过，全部非法不回
   * ACK；EventLoop 不做阻塞发送。
   */
  private void handleReadReceiptBatch(
      ChannelHandlerContext ctx, WsSession session, WsEnvelope envelope) {
    ReadReceiptBatch batch = envelope.getReadReceiptBatch();
    if (!isPositiveLong(batch.getConversationId())) {
      writeError(
          ctx, envelope.getRequestId(), CommonErrorCode.INVALID_ARGUMENT, "conversation_id 必须是正整数");
      return;
    }
    List<ReadReceiptItem> items = batch.getItemsList();
    if (items.isEmpty() || items.size() > MAX_READ_RECEIPT_ITEMS) {
      writeError(
          ctx,
          envelope.getRequestId(),
          CommonErrorCode.INVALID_ARGUMENT,
          "单次 READ_RECEIPT_BATCH 需要 1~" + MAX_READ_RECEIPT_ITEMS + " 条");
      return;
    }
    long conversationId = Long.parseLong(batch.getConversationId());
    ConnectionIdentity identity = session.identity();
    List<ReadReceiptEvent> events = new ArrayList<>(items.size());
    for (ReadReceiptItem item : items) {
      if (item.getMessageId().isBlank() || item.getSenderId() <= 0 || item.getSeq() <= 0) {
        continue;
      }
      events.add(
          new ReadReceiptEvent(
              identity.tenantId(),
              item.getSenderId(),
              identity.memberId(),
              conversationId,
              item.getMessageId(),
              item.getSeq()));
    }
    if (events.isEmpty()) {
      writeError(
          ctx,
          envelope.getRequestId(),
          CommonErrorCode.INVALID_ARGUMENT,
          "READ_RECEIPT_BATCH 没有有效项");
      return;
    }
    String requestId = envelope.getRequestId();
    String connectionId = session.connectionId();
    readReceiptPublisher
        .publish(events)
        .whenComplete(
            (accepted, error) ->
                ctx.executor()
                    .execute(
                        () -> {
                          if (!ctx.channel().isActive()) {
                            return;
                          }
                          if (error != null) {
                            metrics.readReceiptPublishFailed();
                            log.warn(
                                "Read receipt publish failed: connectionId={}, count={}, error={}",
                                connectionId,
                                events.size(),
                                error.toString());
                            writeError(
                                ctx,
                                requestId,
                                CommonErrorCode.SERVICE_UNAVAILABLE,
                                CommonErrorCode.SERVICE_UNAVAILABLE.message());
                            return;
                          }
                          writeReadReceiptAck(ctx, requestId, accepted == null ? 0 : accepted);
                        }));
  }

  /** 回 READ_RECEIPT_ACK，accepted_count 是已投递 MQ 的条数，不代表已落库。 */
  private void writeReadReceiptAck(ChannelHandlerContext ctx, String requestId, int acceptedCount) {
    if (!ctx.channel().isActive()) {
      return;
    }
    write(
        ctx,
        baseEnvelope(requestId, null)
            .setCommand(Command.READ_RECEIPT_ACK)
            .setReadReceiptAck(
                ReadReceiptAck.newBuilder().setAcceptedCount(Math.max(0, acceptedCount)))
            .build(),
        ConnectPerfMetrics.WriteKind.READ_RECEIPT_ACK);
  }

  /** 首帧鉴权超时：仍未认证则回 AUTH_TIMEOUT 并关闭连接。 */
  private void onAuthTimeout(ChannelHandlerContext ctx) {
    WsSession session = ctx.channel().attr(WsSession.KEY).get();
    if (session == null || session.identity() != null) {
      return;
    }
    writeError(ctx, null, WsErrorCode.AUTH_TIMEOUT, WsErrorCode.AUTH_TIMEOUT.message());
    ctx.close();
  }

  /** 连接关闭：取消定时器、注销连接，并按 connection_id 条件删除 Presence 路由。 */
  @Override
  public void channelInactive(ChannelHandlerContext ctx) throws Exception {
    WsSession session = ctx.channel().attr(WsSession.KEY).getAndSet(null);
    if (session != null) {
      cancel(session.authTimeout());
      cancel(session.lifetimeTimeout());
      releaseIpSlot(session);
      ConnectionIdentity identity = session.identity();
      connectionRegistry.unregister(session.connectionId());
      if (identity != null) {
        // 条件删除：只有当前路由仍属于本连接时才清理，旧连接不能误删新连接。
        presenceStore.remove(
            identity.tenantId(), identity.memberId(), identity.deviceId(), session.connectionId());
      }
      log.debug("WebSocket connection closed: connectionId={}", session.connectionId());
    }
    super.channelInactive(ctx);
  }

  /** 处理链异常只记日志并关闭连接，不向上抛。 */
  @Override
  public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
    WsSession session = ctx.channel().attr(WsSession.KEY).get();
    log.warn(
        "WebSocket handler error: connectionId={}, error={}",
        session == null ? null : session.connectionId(),
        cause.toString());
    ctx.close();
  }

  /** 回 AUTH_RESULT，记认证成功/失败指标；失败时附带错误信息。 */
  private void writeAuthResult(
      ChannelHandlerContext ctx, String requestId, boolean success, ErrorCode errorCode) {
    if (success) {
      metrics.authSucceeded();
    } else {
      metrics.authFailed();
    }
    AuthResult.Builder result =
        AuthResult.newBuilder()
            .setSuccess(success)
            .setHeartbeatIntervalMs(properties.limits().heartbeatIntervalMs());
    if (!success && errorCode != null) {
      result.setError(errorInfo(errorCode, errorCode.message()));
    }
    write(
        ctx,
        baseEnvelope(requestId, null).setCommand(Command.AUTH_RESULT).setAuthResult(result).build(),
        ConnectPerfMetrics.WriteKind.AUTH);
  }

  /** 回复 PONG 并携带服务端时间戳。 */
  private void writePong(ChannelHandlerContext ctx, WsEnvelope request) {
    long now = System.currentTimeMillis();
    write(
        ctx,
        baseEnvelope(request.getRequestId(), null)
            .setCommand(Command.PONG)
            .setPong(Pong.newBuilder().setServerTimestamp(now))
            .build(),
        ConnectPerfMetrics.WriteKind.PONG);
  }

  /** 回 SEND_ACK 并记发送结果指标；连接已失效则静默丢弃。 */
  private void writeSendAck(
      ChannelHandlerContext ctx,
      String requestId,
      String clientMsgId,
      SendMessageGrpcResponse result) {
    if (!ctx.channel().isActive()) {
      return;
    }
    if (result.hasError()) {
      metrics.sendRejected();
    } else {
      metrics.sendAccepted();
    }
    SendMessageAck.Builder ack =
        SendMessageAck.newBuilder()
            .setStatus(result.getStatus())
            .setConversationId(result.getConversationId())
            .setSeq(result.getSeq())
            .setServerTimestamp(result.getServerTimestamp());
    if (!result.getMessageId().isEmpty()) {
      ack.setMessageId(result.getMessageId());
    }
    if (result.hasError()) {
      ack.setError(result.getError());
    }
    write(
        ctx,
        baseEnvelope(requestId, clientMsgId).setCommand(Command.SEND_ACK).setSendAck(ack).build(),
        ConnectPerfMetrics.WriteKind.ACK);
  }

  /** 回错误的 SEND_ACK，复用请求中的 requestId、clientMsgId 与会话 ID。 */
  private void writeSendAckError(
      ChannelHandlerContext ctx, WsEnvelope request, ErrorCode errorCode) {
    writeSendAckError(
        ctx,
        request.getRequestId(),
        request.getClientMsgId(),
        request.getSendMessage().getConversationId(),
        errorCode);
  }

  /** 回错误的 SEND_ACK，按错误是否可重试设置状态并计数。 */
  private void writeSendAckError(
      ChannelHandlerContext ctx,
      String requestId,
      String clientMsgId,
      String conversationId,
      ErrorCode errorCode) {
    if (!ctx.channel().isActive()) {
      return;
    }
    metrics.sendRejected();
    SendMessageAck ack =
        SendMessageAck.newBuilder()
            .setStatus(errorCode.retryable() ? AckStatus.RETRYABLE : AckStatus.REJECTED)
            .setConversationId(conversationId == null ? "" : conversationId)
            .setServerTimestamp(System.currentTimeMillis())
            .setError(errorInfo(errorCode, errorCode.message()))
            .build();
    write(
        ctx,
        baseEnvelope(requestId, clientMsgId).setCommand(Command.SEND_ACK).setSendAck(ack).build(),
        ConnectPerfMetrics.WriteKind.ACK);
  }

  /** 回 CLIENT_ACK_RESULT，带回接收与删除条数，失败时附错误信息。 */
  private void writeClientAckResult(
      ChannelHandlerContext ctx,
      String requestId,
      int acceptedCount,
      int removedCount,
      ErrorCode errorCode) {
    if (!ctx.channel().isActive()) {
      return;
    }
    ClientAckResult.Builder result =
        ClientAckResult.newBuilder()
            .setAcceptedCount(Math.max(0, acceptedCount))
            .setRemovedCount(Math.max(0, removedCount));
    if (errorCode != null) {
      result.setError(errorInfo(errorCode, errorCode.message()));
    }
    write(
        ctx,
        baseEnvelope(requestId, null)
            .setCommand(Command.CLIENT_ACK_RESULT)
            .setClientAckResult(result)
            .build(),
        ConnectPerfMetrics.WriteKind.CLIENT_ACK);
  }

  /** 回 ERROR 帧，重试等待时间默认 0 毫秒。 */
  private void writeError(
      ChannelHandlerContext ctx, String requestId, ErrorCode errorCode, String message) {
    writeError(ctx, requestId, errorCode, message, 0);
  }

  /** 构造并发送 ERROR 帧，携带错误码、可重试标记与重试等待时间。 */
  private void writeError(
      ChannelHandlerContext ctx,
      String requestId,
      ErrorCode errorCode,
      String message,
      int retryAfterMs) {
    ErrorInfo error =
        ErrorInfo.newBuilder()
            .setCode(errorCode.code())
            .setMessage(message)
            .setRetryable(errorCode.retryable())
            .setRetryAfterMs(retryAfterMs)
            .build();
    write(
        ctx,
        baseEnvelope(requestId, null).setCommand(Command.ERROR).setError(error).build(),
        ConnectPerfMetrics.WriteKind.ERROR);
  }

  /** 发送 KICK 帧并携带下线原因。 */
  private void writeKick(ChannelHandlerContext ctx, KickReason reason) {
    write(
        ctx,
        baseEnvelope(null, null)
            .setCommand(Command.KICK)
            .setKick(Kick.newBuilder().setReason(reason))
            .build(),
        ConnectPerfMetrics.WriteKind.KICK);
  }

  /** 构造带协议版本与时间戳的信封构造器，按需填 ID。 */
  private static WsEnvelope.Builder baseEnvelope(String requestId, String clientMsgId) {
    WsEnvelope.Builder builder =
        WsEnvelope.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setTimestamp(System.currentTimeMillis());
    if (requestId != null && !requestId.isEmpty()) {
      builder.setRequestId(requestId);
    }
    if (clientMsgId != null && !clientMsgId.isEmpty()) {
      builder.setClientMsgId(clientMsgId);
    }
    return builder;
  }

  /** 按错误码构造 ErrorInfo。 */
  private static ErrorInfo errorInfo(ErrorCode errorCode, String message) {
    return ErrorInfo.newBuilder()
        .setCode(errorCode.code())
        .setMessage(message)
        .setRetryable(errorCode.retryable())
        .build();
  }

  /** 写出二进制帧；写缓冲越过高水位时直接关闭，避免慢客户端拖垮 EventLoop。 */
  private static void write(ChannelHandlerContext ctx, WsEnvelope envelope) {
    write(ctx, envelope, ConnectPerfMetrics.WriteKind.OTHER);
  }

  /** 写出二进制帧并标记写类别，供出站处理器拆分队列等待与写出耗时。 */
  private static void write(ChannelHandlerContext ctx, WsEnvelope envelope, String kind) {
    if (!ctx.channel().isActive()) {
      return;
    }
    WsWriteTrace.mark(ctx.channel(), kind);
    ctx.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(envelope.toByteArray())));
    if (!ctx.channel().isWritable()) {
      // 写缓冲超过高水位：慢客户端直接断开，避免拖垮 EventLoop。
      ctx.close();
    }
  }

  /** PING 时续期 Presence TTL，未认证连接忽略。 */
  private void renewPresence(WsSession session) {
    ConnectionIdentity identity = session.identity();
    if (identity != null) {
      presenceStore.renew(
          identity.tenantId(), identity.memberId(), identity.deviceId(), session.connectionId());
    }
  }

  /** 归还此前占用的未认证名额。 */
  private void releaseIpSlot(WsSession session) {
    if (session.isIpSlotHeld()) {
      connectionGuard.releaseUnauthenticated(session.ip());
      session.setIpSlotHeld(false);
    }
  }

  /** 取消定时任务，忽略 null。 */
  private static void cancel(ScheduledFuture<?> future) {
    if (future != null) {
      future.cancel(false);
    }
  }

  /** 判断字符串是否为正整数，解析失败返回 false。 */
  private static boolean isPositiveLong(String value) {
    try {
      return Long.parseLong(value) > 0;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  /** 取 Channel 对端 IP，非 Inet 地址返回 null。 */
  private static String remoteIp(io.netty.channel.Channel channel) {
    SocketAddress address = channel.remoteAddress();
    if (address instanceof InetSocketAddress inet && inet.getAddress() != null) {
      return inet.getAddress().getHostAddress();
    }
    return null;
  }
}
