package com.nightim.connect.push;

import com.nightim.common.proto.push.v1.ConnectPushServiceGrpc;
import com.nightim.common.proto.push.v1.PushBatchRequest;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushMessage;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.common.proto.ws.v1.Command;
import com.nightim.common.proto.ws.v1.MessagePush;
import com.nightim.common.proto.ws.v1.RecallPush;
import com.nightim.common.proto.ws.v1.WsEnvelope;
import com.nightim.connect.auth.ConnectionIdentity;
import com.nightim.connect.metrics.ConnectMetrics;
import com.nightim.connect.metrics.ConnectPerfMetrics;
import com.nightim.connect.netty.ConnectionRegistry;
import com.nightim.connect.netty.WsWriteTrace;
import io.grpc.stub.StreamObserver;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Dispatch 的内部推送入口。一次 RPC 处理同一节点上的多条连接； Channel 写入成功只代表进入 Netty 写队列，不代表设备已接收或成员已读。 消息下行 */
public class ConnectPushService extends ConnectPushServiceGrpc.ConnectPushServiceImplBase {

  private static final Logger log = LoggerFactory.getLogger(ConnectPushService.class);

  private static final int PROTOCOL_VERSION = 1;

  private final String nodeId;
  private final ConnectionRegistry registry;
  private final ConnectMetrics metrics;
  private final ConnectPerfMetrics perfMetrics;

  /** 创建推送服务，绑定本节点 ID、连接表与指标（默认不带 D02 耗时指标）。 */
  public ConnectPushService(String nodeId, ConnectionRegistry registry, ConnectMetrics metrics) {
    this(nodeId, registry, metrics, ConnectPerfMetrics.noop());
  }

  /** 创建带 PushBatch 请求处理与写耗时指标的推送服务。 */
  public ConnectPushService(
      String nodeId,
      ConnectionRegistry registry,
      ConnectMetrics metrics,
      ConnectPerfMetrics perfMetrics) {
    this.nodeId = nodeId;
    this.registry = registry;
    this.metrics = metrics;
    this.perfMetrics = perfMetrics == null ? ConnectPerfMetrics.noop() : perfMetrics;
  }

  /** 处理节点内一批推送：节点不匹配全判 MISROUTED，逐目标写 Channel 并汇总状态。 */
  @Override
  public void pushBatch(PushBatchRequest request, StreamObserver<PushBatchResponse> observer) {
    long requestStart = System.nanoTime();
    boolean misrouted = !nodeId.equals(request.getNodeId());
    metrics.pushBatch(request.getTargetsCount());
    List<PushResult> results = new ArrayList<>(request.getTargetsCount());
    for (PushTarget target : request.getTargetsList()) {
      PushResult.Builder result =
          PushResult.newBuilder()
              .setDeviceId(target.getDeviceId())
              .setConnectionId(target.getConnectionId());
      PushStatus status = misrouted ? PushStatus.MISROUTED : push(target);
      result.setStatus(status);
      metrics.pushResult(status);
      tracePush(target, status);
      results.add(result.build());
    }
    observer.onNext(
        PushBatchResponse.newBuilder().setNodeId(nodeId).addAllResults(results).build());
    observer.onCompleted();
    perfMetrics.pushRequest(misrouted, System.nanoTime() - requestStart);
    log.debug(
        "PushBatch handled: nodeId={}, targetCount={}, misrouted={}",
        nodeId,
        request.getTargetsCount(),
        misrouted);
  }

  /** 抽样记录单个推送目标追踪日志；只含定位字段，不含正文与 Token。 */
  private void tracePush(PushTarget target, PushStatus status) {
    PushMessage message = target.getMessage();
    if (!perfMetrics.trace().sampled(message.getCopyId())) {
      return;
    }
    log.info(
        "PERF_TRACE svc=connect phase=push messageId={} seq={} copyId={} deviceId={} status={}",
        message.getMessageId(),
        message.getSeq(),
        message.getCopyId(),
        target.getDeviceId(),
        status);
  }

  /** 按 connection_id 定位连接并校验身份，连接不存在或不可写返回 NOT_CONNECTED。 */
  private PushStatus push(PushTarget target) {
    ConnectionRegistry.RegisteredConnection connection =
        registry.find(target.getConnectionId()).orElse(null);
    if (connection == null || !matches(connection.identity(), target)) {
      // 路由可能已过期（设备重连换 connection_id），按未连接处理，由同步补齐。
      return PushStatus.NOT_CONNECTED;
    }
    Channel channel = connection.channel();
    if (!channel.isActive() || !channel.isWritable()) {
      // 写缓冲超过高水位：不排队，避免慢客户端拖垮本节点。
      return PushStatus.NOT_CONNECTED;
    }
    WsEnvelope envelope = envelope(target.getMessage());
    WsWriteTrace.mark(channel, ConnectPerfMetrics.WriteKind.PUSH);
    channel.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(envelope.toByteArray())));
    return PushStatus.DELIVERED;
  }

  /** 校验目标连接身份与推送目标一致。 */
  private static boolean matches(ConnectionIdentity identity, PushTarget target) {
    return identity.tenantId() == target.getTenantId()
        && identity.memberId() == target.getTargetMemberId()
        && identity.deviceId().equals(target.getDeviceId());
  }

  /** 按是否撤回构造 MESSAGE 或 MESSAGE_RECALLED 信封。 */
  private static WsEnvelope envelope(PushMessage message) {
    if (message.getRecalled()) {
      // 撤回复用 PushBatch 通道，不携带正文；旧客户端不认识该命令时忽略，靠同步补偿。
      RecallPush push =
          RecallPush.newBuilder()
              .setMessageId(message.getMessageId())
              .setConversationId(message.getConversationId())
              .setSeq(message.getSeq())
              .setOperatorMemberId(Long.toString(message.getOperatorMemberId()))
              .setRecalledAt(message.getRecalledAt())
              .build();
      return WsEnvelope.newBuilder()
          .setProtocolVersion(PROTOCOL_VERSION)
          .setCommand(Command.MESSAGE_RECALLED)
          .setTimestamp(System.currentTimeMillis())
          .setRecallPush(push)
          .build();
    }
    MessagePush.Builder push =
        MessagePush.newBuilder()
            .setMessageId(message.getMessageId())
            .setConversationId(message.getConversationId())
            .setSeq(message.getSeq())
            .setSenderMemberId(Long.toString(message.getSenderMemberId()))
            .setType(message.getType())
            .setClientTimestamp(message.getClientTimestamp())
            .setServerTimestamp(message.getServerTimestamp());
    if (message.hasAttachment()) {
      // WS 协议的 content 是 oneof：附件消息只设置 attachment，不设置 text。
      push.setAttachment(message.getAttachment());
    } else {
      push.setText(message.getText());
    }
    WsEnvelope.Builder envelope =
        WsEnvelope.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setCommand(Command.MESSAGE)
            .setTimestamp(System.currentTimeMillis())
            .setMessagePush(push);
    if (!message.getClientMsgId().isEmpty()) {
      envelope.setClientMsgId(message.getClientMsgId());
    }
    return envelope.build();
  }
}
