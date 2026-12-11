package com.nightim.dispatch.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightim.common.nacos.ServiceInstance;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.common.proto.push.v1.ConnectPushServiceGrpc;
import com.nightim.common.proto.push.v1.PushBatchRequest;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushMessage;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.dispatch.config.DispatchProperties;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GrpcPushClientTest {

  @Test
  void sendsBatchToConfiguredConnectNode() throws Exception {
    AtomicReference<PushBatchRequest> received = new AtomicReference<>();
    Server server =
        NettyServerBuilder.forPort(0)
            .addService(
                new ConnectPushServiceGrpc.ConnectPushServiceImplBase() {
                  @Override
                  public void pushBatch(
                      PushBatchRequest request, StreamObserver<PushBatchResponse> observer) {
                    received.set(request);
                    observer.onNext(
                        PushBatchResponse.newBuilder()
                            .setNodeId(request.getNodeId())
                            .addResults(
                                PushResult.newBuilder()
                                    .setDeviceId("dev-1")
                                    .setConnectionId("conn-1")
                                    .setStatus(PushStatus.DELIVERED))
                            .build());
                    observer.onCompleted();
                  }
                })
            .build()
            .start();
    try (GrpcPushClient client =
        new GrpcPushClient(
            Map.of("node-a", "127.0.0.1:" + server.getPort()),
            new DispatchProperties.Push(100, 2000L))) {
      assertThat(client.isConfigured("node-a")).isTrue();
      assertThat(client.isConfigured("node-b")).isFalse();

      PushBatchResponse response = client.pushBatch("node-a", List.of(target()));

      assertThat(response.getResults(0).getStatus()).isEqualTo(PushStatus.DELIVERED);
      assertThat(received.get().getNodeId()).isEqualTo("node-a");
      assertThat(received.get().getTargetsCount()).isEqualTo(1);
      assertThat(received.get().getTargets(0).getMessage().getText()).isEqualTo("hello");
    } finally {
      server.shutdownNow().awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS);
    }
  }

  @Test
  void rejectsNodeWithoutConfiguredAddress() {
    try (GrpcPushClient client =
        new GrpcPushClient(Map.of(), new DispatchProperties.Push(100, 1000L))) {
      assertThatThrownBy(() -> client.pushBatch("node-x", List.of(target())))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void resolvesConnectNodesFromDiscoveredInstanceMetadata() {
    ServiceInstanceSelector selector =
        name ->
            List.of(
                new ServiceInstance(
                    "i-1",
                    "192.168.10.107",
                    9001,
                    Map.of("node-id", "connect-9", "grpc-port", "9001")),
                new ServiceInstance("i-2", "192.168.10.112", 9001, Map.of("grpc-port", "9001")));
    try (GrpcPushClient client =
        new GrpcPushClient(Map.of(), new DispatchProperties.Push(100, 1000L), selector)) {
      assertThat(client.isConfigured("connect-9")).isTrue();
      assertThat(client.isConfigured("connect-1")).isFalse();
    }
  }

  private static PushTarget target() {
    PushMessage message =
        PushMessage.newBuilder()
            .setMessageId("uuid-1")
            .setConversationId("200")
            .setSeq(5L)
            .setSenderMemberId(10L)
            .setType(MessageType.TEXT)
            .setText("hello")
            .build();
    return PushTarget.newBuilder()
        .setTenantId(1L)
        .setTargetMemberId(11L)
        .setDeviceId("dev-1")
        .setConnectionId("conn-1")
        .setMessage(message)
        .build();
  }
}
