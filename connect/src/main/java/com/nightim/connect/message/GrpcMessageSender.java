package com.nightim.connect.message;

import com.google.common.util.concurrent.ListenableFuture;
import com.nightim.common.nacos.GrpcChannelPool;
import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.common.proto.message.v1.MessageServiceGrpc;
import com.nightim.common.proto.message.v1.SendMessageGrpcRequest;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.connect.config.ConnectProperties;
import java.util.concurrent.TimeUnit;

public class GrpcMessageSender implements MessageSender, AutoCloseable {

  private final GrpcChannelPool channels;
  private final long deadlineMs;

  /** 创建消息发送器，优先用 Nacos 发现的 Message 实例。 */
  public GrpcMessageSender(
      ConnectProperties.MessageGrpc properties, ServiceInstanceSelector selector) {
    // 优先使用 Nacos 发现的 Message 实例；发现不可用时自动回退到配置地址。
    this.channels =
        GrpcChannelPool.forGrpc(
            NacosServices.MESSAGE, selector, properties.host(), properties.port());
    this.deadlineMs = properties.deadlineMs();
  }

  /** 异步调用 Message 发送消息，返回 future 以免阻塞 EventLoop。 */
  @Override
  public ListenableFuture<SendMessageGrpcResponse> send(
      long tenantId,
      long senderMemberId,
      String deviceId,
      String conversationId,
      String clientMsgId,
      MessageType type,
      String text,
      String fileId,
      long clientTimestamp) {
    SendMessageGrpcRequest request =
        SendMessageGrpcRequest.newBuilder()
            .setTenantId(tenantId)
            .setSenderMemberId(senderMemberId)
            .setDeviceId(deviceId)
            .setConversationId(conversationId)
            .setClientMsgId(clientMsgId)
            .setType(type)
            .setText(text)
            .setFileId(fileId)
            .setClientTimestamp(clientTimestamp)
            .build();
    return MessageServiceGrpc.newFutureStub(channels.channel())
        .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
        .sendMessage(request);
  }

  /** 关闭 gRPC 通道池。 */
  @Override
  public void close() {
    channels.close();
  }
}
