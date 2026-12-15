package com.nightim.connect.ack;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.push.v1.ClientAckReport;
import com.nightim.common.proto.push.v1.ClientAckResponse;
import com.nightim.common.proto.push.v1.ClientAckServiceGrpc;
import com.nightim.common.proto.ws.v1.AckItem;
import com.nightim.common.proto.ws.v1.AuthRequest;
import com.nightim.common.proto.ws.v1.ClientAck;
import com.nightim.common.proto.ws.v1.Command;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.common.proto.ws.v1.WsEnvelope;
import com.nightim.connect.auth.JwtVerifier;
import com.nightim.connect.config.ConnectProperties;
import com.nightim.connect.message.MessageSender;
import com.nightim.connect.metrics.ConnectMetrics;
import com.nightim.connect.netty.ConnectionGuard;
import com.nightim.connect.netty.ConnectionRegistry;
import com.nightim.connect.netty.NettyWsServer;
import com.nightim.connect.presence.PresenceStore;
import com.nightim.connect.presence.PresenceWriteMode;
import com.nightim.connect.read.NoopReadReceiptPublisher;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * 真实 WebSocket + gRPC 传输验证：客户端 CLIENT_ACK 经 Connect 异步上报到 Dispatch。 Dispatch 用本地假 ClientAckService
 * 替代，不依赖 Redis / MySQL / RocketMQ。
 */
class ConnectAckTransportTest {

  @Test
  void forwardsClientAckOverRealWebSocketAndGrpc() throws Exception {
    BlockingQueue<ClientAckReport> reports = new LinkedBlockingQueue<>();
    Server dispatchServer =
        NettyServerBuilder.forPort(0)
            .addService(
                new ClientAckServiceGrpc.ClientAckServiceImplBase() {
                  @Override
                  public void reportClientAck(
                      ClientAckReport request, StreamObserver<ClientAckResponse> observer) {
                    reports.add(request);
                    observer.onNext(ClientAckResponse.newBuilder().setRemoved(2).build());
                    observer.onCompleted();
                  }
                })
            .build()
            .start();

    KeyPair keyPair = generateKeyPair();
    ConnectProperties properties = properties(dispatchServer.getPort());
    GrpcAckReporter ackReporter =
        new GrpcAckReporter(properties.dispatchGrpc(), ServiceInstanceSelector.empty());
    ConnectionRegistry registry = new ConnectionRegistry();
    NettyWsServer wsServer =
        new NettyWsServer(
            properties,
            new JwtVerifier((RSAPublicKey) keyPair.getPublic(), "night-im", "night-im-client", 60),
            new NoopMessageSender(),
            new ConnectionGuard(20, 10),
            new NoopPresenceStore(),
            registry,
            ackReporter,
            new NoopReadReceiptPublisher(),
            new ConnectMetrics(new SimpleMeterRegistry(), registry));
    WebSocket webSocket = null;
    RecordingListener listener = new RecordingListener();
    wsServer.start();
    try {
      webSocket =
          HttpClient.newHttpClient()
              .newWebSocketBuilder()
              .subprotocols("im.v1.protobuf")
              .buildAsync(URI.create("ws://127.0.0.1:" + wsServer.port() + "/ws"), listener)
              .get(5, TimeUnit.SECONDS);
      webSocket
          .sendBinary(ByteBuffer.wrap(authEnvelope(accessToken(keyPair)).toByteArray()), true)
          .get(5, TimeUnit.SECONDS);

      ClientAckReport report = null;
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (System.nanoTime() < deadline && report == null) {
        webSocket
            .sendBinary(ByteBuffer.wrap(ackEnvelope().toByteArray()), true)
            .get(5, TimeUnit.SECONDS);
        report = reports.poll(500, TimeUnit.MILLISECONDS);
      }

      assertThat(report).as("Dispatch did not receive ClientAckReport").isNotNull();
      assertThat(report.getTenantId()).isEqualTo(1L);
      assertThat(report.getMemberId()).isEqualTo(11L);
      assertThat(report.getDeviceId()).isEqualTo("dev-1");
      assertThat(report.getItemsCount()).isEqualTo(2);
      assertThat(report.getItems(0).getConversationId()).isEqualTo("200");
      assertThat(report.getItems(0).getSeq()).isEqualTo(5L);
      assertThat(report.getItems(1).getSeq()).isEqualTo(6L);

      WsEnvelope ackResult = null;
      deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (System.nanoTime() < deadline && ackResult == null) {
        WsEnvelope frame = listener.envelopes.poll(500, TimeUnit.MILLISECONDS);
        if (frame != null && frame.getCommand() == Command.CLIENT_ACK_RESULT) {
          ackResult = frame;
        }
      }
      assertThat(ackResult).as("Connect did not return CLIENT_ACK_RESULT").isNotNull();
      assertThat(ackResult.getRequestId()).isEqualTo("req-ack");
      assertThat(ackResult.getClientAckResult().getAcceptedCount()).isEqualTo(2);
      assertThat(ackResult.getClientAckResult().getRemovedCount()).isEqualTo(2);
      assertThat(ackResult.getClientAckResult().hasError()).isFalse();
    } finally {
      if (webSocket != null) {
        try {
          webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
          // 连接可能已被服务端关闭。
        }
      }
      wsServer.stop();
      ackReporter.close();
      dispatchServer.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
    }
  }

  private static ConnectProperties properties(int dispatchPort) {
    return new ConnectProperties(
        "connect-ack-test",
        new ConnectProperties.Ws(0, "/ws", "im.v1.protobuf"),
        new ConnectProperties.Grpc(0),
        new ConnectProperties.Auth("unused", "night-im", "night-im-client", 60),
        new ConnectProperties.MessageGrpc("127.0.0.1", 1, 1000),
        new ConnectProperties.DispatchGrpc("127.0.0.1", dispatchPort, 2000),
        new ConnectProperties.Limits(
            65536, 16384, 30000, 90000, 10000, 20, 20, 10, 86_400_000L, 1_048_576L),
        new ConnectProperties.Presence(120_000L, PresenceWriteMode.V1, 64),
        new ConnectProperties.DeviceRegistry(60_000L, 20),
        new ConnectProperties.Netty(0, 1024, 0));
  }

  private static WsEnvelope authEnvelope(String token) {
    return WsEnvelope.newBuilder()
        .setProtocolVersion(1)
        .setCommand(Command.AUTH)
        .setRequestId("req-auth")
        .setTimestamp(System.currentTimeMillis())
        .setAuth(AuthRequest.newBuilder().setAccessToken(token))
        .build();
  }

  private static WsEnvelope ackEnvelope() {
    return WsEnvelope.newBuilder()
        .setProtocolVersion(1)
        .setCommand(Command.CLIENT_ACK)
        .setRequestId("req-ack")
        .setTimestamp(System.currentTimeMillis())
        .setClientAck(
            ClientAck.newBuilder()
                .setWantResult(true)
                .addItems(
                    AckItem.newBuilder().setMessageId("uuid-1").setConversationId("200").setSeq(5L))
                .addItems(
                    AckItem.newBuilder()
                        .setMessageId("uuid-1")
                        .setConversationId("200")
                        .setSeq(6L)))
        .build();
  }

  /** 收集服务端帧，用于断言 CLIENT_ACK_RESULT；AUTH_RESULT 等帧也会进入队列。 */
  private static final class RecordingListener implements WebSocket.Listener {

    private final BlockingQueue<WsEnvelope> envelopes = new LinkedBlockingQueue<>();

    @Override
    public void onOpen(WebSocket webSocket) {
      webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
      byte[] bytes = new byte[data.remaining()];
      data.get(bytes);
      try {
        envelopes.add(WsEnvelope.parseFrom(bytes));
      } catch (Exception ignored) {
        // 非 protobuf 帧与本用例无关。
      }
      webSocket.request(1);
      return null;
    }
  }

  private static KeyPair generateKeyPair() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    return generator.generateKeyPair();
  }

  private static String accessToken(KeyPair keyPair) throws Exception {
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer("night-im")
            .audience("night-im-client")
            .subject("7")
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(600)))
            .jwtID(UUID.randomUUID().toString())
            .claim("type", "access")
            .claim("tenant_id", 1L)
            .claim("member_id", 11L)
            .claim("device_id", "dev-1")
            .claim("roles", List.of("ADMIN"))
            .build();
    SignedJWT jwt =
        new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
    jwt.sign(new RSASSASigner((RSAPrivateKey) keyPair.getPrivate()));
    return jwt.serialize();
  }

  private static final class NoopMessageSender implements MessageSender {

    @Override
    public com.google.common.util.concurrent.ListenableFuture<SendMessageGrpcResponse> send(
        long tenantId,
        long senderMemberId,
        String deviceId,
        String conversationId,
        String clientMsgId,
        MessageType type,
        String text,
        String fileId,
        long clientTimestamp) {
      return com.google.common.util.concurrent.Futures.immediateFuture(
          SendMessageGrpcResponse.getDefaultInstance());
    }
  }

  private static final class NoopPresenceStore implements PresenceStore {

    @Override
    public void register(long tenantId, long memberId, String deviceId, String connectionId) {}

    @Override
    public void renew(long tenantId, long memberId, String deviceId, String connectionId) {}

    @Override
    public void remove(long tenantId, long memberId, String deviceId, String connectionId) {}

    @Override
    public Optional<PresenceRoute> find(long tenantId, long memberId, String deviceId) {
      return Optional.empty();
    }
  }
}
