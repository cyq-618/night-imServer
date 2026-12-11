package com.nightim.connect.message;

import com.google.common.util.concurrent.ListenableFuture;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.ws.v1.MessageType;

/** Connect 到 Message 的发送端口。异步返回，避免在 EventLoop 上等待 gRPC。 */
public interface MessageSender {

  /** 异步转发发送请求到 Message，返回 future 不阻塞 EventLoop。 */
  ListenableFuture<SendMessageGrpcResponse> send(
      long tenantId,
      long senderMemberId,
      String deviceId,
      String conversationId,
      String clientMsgId,
      MessageType type,
      String text,
      String fileId,
      long clientTimestamp);
}
