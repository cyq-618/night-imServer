package com.nightim.connect.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.push.v1.ConnectPushServiceGrpc;
import com.nightim.common.proto.push.v1.PushBatchRequest;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushMessage;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.common.proto.ws.v1.AckItem;
import com.nightim.common.proto.ws.v1.AuthRequest;
import com.nightim.common.proto.ws.v1.Command;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.common.proto.ws.v1.WsEnvelope;
import com.nightim.connect.ack.AckReporter;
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
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayOutputStream;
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
 * 真实 WebSocket + gRPC 传输验证：AUTH 后 Dispatch 通过 PushBatch 把 MESSAGE 写入连接。 不依赖 Redis / MySQL /
 * RocketMQ。
 */
class ConnectPushTransportTest {

  private static final String NODE_ID = "connect-push-test";

  @Test
  void pushesMessageToAuthenticatedConnection() throws Exception {
    KeyPair keyPair = generateKeyPair();
    ConnectionRegistry registry = new ConnectionRegistry();
    ConnectMetrics metrics = new ConnectMetrics(new SimpleMeterRegistry(), registry);
    ConnectProperties properties = properties();
    NettyWsServer wsServer =
        new NettyWsServer(
            properties,
            new JwtVerifier((RSAPublicKey) keyPair.getPublic(), "night-im", "night-im-client", 60),
            new NoopMessageSender(),
            new ConnectionGuard(20, 10),
            new NoopPresenceStore(),
            registry,
            NoopAckReporter.INSTANCE,
            new NoopReadReceiptPublisher(),
            metrics);
    Server grpcServer =
        NettyServerBuilder.forPort(0)
            .addService(new ConnectPushService(NODE_ID, registry, metrics))
            .build()
            .start();
    ManagedChannel channel =
        NettyChannelBuilder.forAddress("127.0.0.1", grpcServer.getPort()).usePlaintext().build();
    ConnectPushServiceGrpc.ConnectPushServiceBlockingStub stub =
        ConnectPushServiceGrpc.newBlockingStub(channel);
    QueueingListener listener = new QueueingListener();
    WebSocket webSocket = null;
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
      assertThat(listener.await(Command.AUTH_RESULT).getAuthResult().getSuccess()).isTrue();

      String connectionId = awaitConnectionId(registry);
      PushBatchResponse response = stub.pushBatch(request(NODE_ID, connectionId, 11L));
      assertThat(response.getResultsCount()).isEqualTo(1);
      assertThat(response.getResults(0).getStatus()).isEqualTo(PushStatus.DELIVERED);

      WsEnvelope push = listener.await(Command.MESSAGE);
      assertThat(push.getClientMsgId()).isEqualTo("cmid-1");
      assertThat(push.getMessagePush().getMessageId()).isEqualTo("uuid-1");
      assertThat(push.getMessagePush().getConversationId()).isEqualTo("200");
      assertThat(push.getMessagePush().getSeq()).isEqualTo(5L);
      assertThat(push.getMessagePush().getSenderMemberId()).isEqualTo("10");
      assertThat(push.getMessagePush().getText()).isEqualTo("hello push");

      PushBatchResponse recallResponse = stub.pushBatch(recallRequest(NODE_ID, connectionId, 11L));
      assertThat(recallResponse.getResults(0).getStatus()).isEqualTo(PushStatus.DELIVERED);
      WsEnvelope recalled = listener.await(Command.MESSAGE_RECALLED);
      assertThat(recalled.getRecallPush().getMessageId()).isEqualTo("uuid-1");
      assertThat(recalled.getRecallPush().getConversationId()).isEqualTo("200");
      assertThat(recalled.getRecallPush().getSeq()).isEqualTo(5L);
      assertThat(recalled.getRecallPush().getOperatorMemberId()).isEqualTo("10");
      assertThat(recalled.getRecallPush().getRecalledAt()).isEqualTo(1000L);

      assertThat(
              stub.pushBatch(request(NODE_ID, "missing-connection", 11L)).getResults(0).getStatus())
          .isEqualTo(PushStatus.NOT_CONNECTED);
      assertThat(
              stub.pushBatch(request("another-node", connectionId, 11L)).getResults(0).getStatus())
          .isEqualTo(PushStatus.MISROUTED);
      assertThat(stub.pushBatch(request(NODE_ID, connectionId, 99L)).getResults(0).getStatus())
          .isEqualTo(PushStatus.NOT_CONNECTED);
    } finally {
      if (webSocket != null) {
        try {
          webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
          // 连接可能已被服务端关闭。
        }
      }
      channel.shutdownNow();
      grpcServer.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
      wsServer.stop();
    }
  }

  private static String awaitConnectionId(ConnectionRegistry registry) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      for (ConnectionRegistry.RegisteredConnection connection : registry.snapshot()) {
        return connection.connectionId();
      }
      Thread.sleep(20L);
    }
    throw new AssertionError("No authenticated connection registered");
  }

  private static PushBatchRequest request(String nodeId, String connectionId, long memberId) {
    PushMessage message =
        PushMessage.newBuilder()
            .setCopyId("uuid-1|G|11")
            .setMessageId("uuid-1")
            .setConversationId("200")
            .setConversationType("GROUP")
            .setSeq(5L)
            .setSenderMemberId(10L)
            .setClientMsgId("cmid-1")
            .setType(MessageType.TEXT)
            .setText("hello push")
            .setClientTimestamp(100L)
            .setServerTimestamp(200L)
            .build();
    PushTarget target =
        PushTarget.newBuilder()
            .setTenantId(1L)
            .setTargetMemberId(memberId)
            .setDeviceId("dev-1")
            .setConnectionId(connectionId)
            .setMessage(message)
            .build();
    return PushBatchRequest.newBuilder().setNodeId(nodeId).addTargets(target).build();
  }

  private static PushBatchRequest recallRequest(String nodeId, String connectionId, long memberId) {
    PushMessage message =
        PushMessage.newBuilder()
            .setCopyId("uuid-1|R|1000")
            .setMessageId("uuid-1")
            .setConversationId("200")
            .setConversationType("GROUP")
            .setSeq(5L)
            .setSenderMemberId(10L)
            .setRecalled(true)
            .setRecalledAt(1000L)
            .setOperatorMemberId(10L)
            .setServerTimestamp(2000L)
            .build();
    PushTarget target =
        PushTarget.newBuilder()
            .setTenantId(1L)
            .setTargetMemberId(memberId)
            .setDeviceId("dev-1")
            .setConnectionId(connectionId)
            .setMessage(message)
            .build();
    return PushBatchRequest.newBuilder().setNodeId(nodeId).addTargets(target).build();
  }

  private static ConnectProperties properties() {
    return new ConnectProperties(
        NODE_ID,
        new ConnectProperties.Ws(0, "/ws", "im.v1.protobuf"),
        new ConnectProperties.Grpc(0),
        new ConnectProperties.Auth("unused", "night-im", "night-im-client", 60),
        new ConnectProperties.MessageGrpc("127.0.0.1", 1, 1000),
        new ConnectProperties.DispatchGrpc("127.0.0.1", 1, 1000),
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
      return Futures.immediateFuture(SendMessageGrpcResponse.getDefaultInstance());
    }
  }

  private static final class NoopAckReporter implements AckReporter {

    private static final NoopAckReporter INSTANCE = new NoopAckReporter();

    @Override
    public ListenableFuture<Integer> report(
        long tenantId, long memberId, String deviceId, List<AckItem> items) {
      return Futures.immediateFuture(0);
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

  private static final class QueueingListener implements WebSocket.Listener {

    private final BlockingQueue<WsEnvelope> frames = new LinkedBlockingQueue<>();
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    @Override
    public void onOpen(WebSocket webSocket) {
      webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
      byte[] bytes = new byte[data.remaining()];
      data.get(bytes);
      buffer.write(bytes, 0, bytes.length);
      if (last) {
        try {
          frames.add(WsEnvelope.parseFrom(buffer.toByteArray()));
        } catch (Exception e) {
          throw new IllegalStateException(e);
        }
        buffer.reset();
      }
      webSocket.request(1);
      return null;
    }

    WsEnvelope await(Command command) throws InterruptedException {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (System.nanoTime() < deadline) {
        WsEnvelope envelope = frames.poll(200, TimeUnit.MILLISECONDS);
        if (envelope != null && envelope.getCommand() == command) {
          return envelope;
        }
      }
      throw new AssertionError("Timed out waiting for " + command);
    }
  }
}
