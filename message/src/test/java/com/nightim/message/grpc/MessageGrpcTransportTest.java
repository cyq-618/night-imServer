package com.nightim.message.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.nightim.common.proto.message.v1.MessageServiceGrpc;
import com.nightim.common.proto.message.v1.SendMessageGrpcRequest;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.ws.v1.AckStatus;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.message.message.dto.SendAckStatus;
import com.nightim.message.message.dto.SendMessageResult;
import com.nightim.message.message.service.MessageSendService;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 真实 gRPC 传输冒烟：验证 proto 服务注册、序列化与端口监听，不依赖 MySQL。 */
class MessageGrpcTransportTest {

  @Test
  void servesSendMessageOverNettyTransport() throws Exception {
    MessageSendService sendService = mock(MessageSendService.class);
    when(sendService.send(any()))
        .thenReturn(new SendMessageResult(SendAckStatus.OK, "cmid-1", "101", "200", 7L, 1234L));

    Server server =
        NettyServerBuilder.forPort(0)
            .addService(new MessageGrpcService(sendService, mock(SendMetrics.class)))
            .build()
            .start();
    ManagedChannel channel =
        NettyChannelBuilder.forAddress("127.0.0.1", server.getPort()).usePlaintext().build();
    try {
      SendMessageGrpcResponse response =
          MessageServiceGrpc.newBlockingStub(channel)
              .withDeadlineAfter(5, TimeUnit.SECONDS)
              .sendMessage(
                  SendMessageGrpcRequest.newBuilder()
                      .setTenantId(1L)
                      .setSenderMemberId(10L)
                      .setDeviceId("dev-1")
                      .setConversationId("200")
                      .setClientMsgId("cmid-1")
                      .setType(MessageType.TEXT)
                      .setText("hello")
                      .setClientTimestamp(123L)
                      .build());

      assertThat(response.getStatus()).isEqualTo(AckStatus.OK);
      assertThat(response.getClientMsgId()).isEqualTo("cmid-1");
      assertThat(response.getMessageId()).isEqualTo("101");
      assertThat(response.getSeq()).isEqualTo(7L);
    } finally {
      channel.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
      server.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
    }
  }
}
