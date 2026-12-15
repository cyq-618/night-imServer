package com.nightim.connect.netty;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.protobuf.InvalidProtocolBufferException;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.message.v1.MessageServiceGrpc;
import com.nightim.common.proto.message.v1.SendMessageGrpcRequest;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.ws.v1.AckItem;
import com.nightim.common.proto.ws.v1.AckStatus;
import com.nightim.common.proto.ws.v1.AuthRequest;
import com.nightim.common.proto.ws.v1.Command;
import com.nightim.common.proto.ws.v1.KickReason;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.common.proto.ws.v1.SendMessageRequest;
import com.nightim.common.proto.ws.v1.WsEnvelope;
import com.nightim.connect.ack.AckReporter;
import com.nightim.connect.auth.JwtVerifier;
import com.nightim.connect.config.ConnectProperties;
import com.nightim.connect.message.GrpcMessageSender;
import com.nightim.connect.metrics.ConnectMetrics;
import com.nightim.connect.presence.PresenceStore;
import com.nightim.connect.presence.PresenceWriteMode;
import com.nightim.connect.presence.RedisPresenceStore;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 真实 WebSocket + gRPC 传输冒烟：AUTH -> SEND_MESSAGE -> SEND_ACK。 Message 用本地假服务替代，不依赖 MySQL；持久化路径由
 * message 模块的 MySQL IT 覆盖。
 */
class WsServerSmokeTest {

  @Test
  void completesAuthAndSendOverRealWebSocket() throws Exception {
    KeyPair keyPair = generateKeyPair();
    String token = accessToken(keyPair);

    Server grpcServer =
        NettyServerBuilder.forPort(0)
            .addService(
                new MessageServiceGrpc.MessageServiceImplBase() {
                  @Override
                  public void sendMessage(
                      SendMessageGrpcRequest request,
                      StreamObserver<SendMessageGrpcResponse> observer) {
                    observer.onNext(
                        SendMessageGrpcResponse.newBuilder()
                            .setStatus(AckStatus.OK)
                            .setClientMsgId(request.getClientMsgId())
                            .setMessageId("101")
                            .setConversationId(request.getConversationId())
                            .setSeq(3L)
                            .setServerTimestamp(1234L)
                            .build());
                    observer.onCompleted();
                  }
                })
            .build()
            .start();

    ConnectProperties properties = properties(grpcServer.getPort());
    GrpcMessageSender sender =
        new GrpcMessageSender(properties.messageGrpc(), ServiceInstanceSelector.empty());
    ConnectionRegistry registry = new ConnectionRegistry();
    NettyWsServer server =
        new NettyWsServer(
            properties,
            new JwtVerifier((RSAPublicKey) keyPair.getPublic(), "night-im", "night-im-client", 60),
            sender,
            new ConnectionGuard(20, 10),
            new NoopPresenceStore(),
            registry,
            NoopAckReporter.INSTANCE,
            new NoopReadReceiptPublisher(),
            new ConnectMetrics(new SimpleMeterRegistry(), registry));
    server.start();
    QueueingListener listener = new QueueingListener();
    WebSocket webSocket = null;
    try {
      webSocket =
          HttpClient.newHttpClient()
              .newWebSocketBuilder()
              .subprotocols("im.v1.protobuf")
              .buildAsync(URI.create("ws://127.0.0.1:" + server.port() + "/ws"), listener)
              .get(5, TimeUnit.SECONDS);

      webSocket
          .sendBinary(ByteBuffer.wrap(authEnvelope(token).toByteArray()), true)
          .get(5, TimeUnit.SECONDS);
      WsEnvelope authResult = listener.await(Command.AUTH_RESULT);
      assertThat(authResult.getAuthResult().getSuccess()).isTrue();
      assertThat(authResult.getAuthResult().getHeartbeatIntervalMs()).isEqualTo(30000);

      webSocket
          .sendBinary(ByteBuffer.wrap(sendEnvelope().toByteArray()), true)
          .get(5, TimeUnit.SECONDS);
      WsEnvelope ack = listener.await(Command.SEND_ACK);
      assertThat(ack.getClientMsgId()).isEqualTo("cmid-1");
      assertThat(ack.getSendAck().getStatus()).isEqualTo(AckStatus.OK);
      assertThat(ack.getSendAck().getMessageId()).isEqualTo("101");
      assertThat(ack.getSendAck().getSeq()).isEqualTo(3L);
    } finally {
      if (webSocket != null) {
        try {
          webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
          // 连接可能已由服务端关闭，清理阶段不再抛错。
        }
      }
      sender.close();
      server.stop();
      grpcServer.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
    }
  }

  /** 故障演练：Redis 完全不可达时，Presence 只影响在线路由，不能阻断 AUTH 与心跳。 使用 127.0.0.1:1（拒绝连接）模拟 Redis 故障，不依赖外部环境。 */
  @Test
  void keepsAuthAndPingWorkingWhenRedisIsUnreachable() throws Exception {
    KeyPair keyPair = generateKeyPair();
    String token = accessToken(keyPair);

    LettuceConnectionFactory connectionFactory =
        new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", 1));
    connectionFactory.afterPropertiesSet();
    ExecutorService presenceExecutor = Executors.newSingleThreadExecutor();
    RedisPresenceStore presenceStore =
        new RedisPresenceStore(
            new StringRedisTemplate(connectionFactory),
            "connect-redis-down",
            120_000L,
            2_592_000_000L,
            20,
            presenceExecutor);

    ConnectProperties properties = properties(1);
    ConnectionRegistry registry = new ConnectionRegistry();
    GrpcMessageSender sender =
        new GrpcMessageSender(properties.messageGrpc(), ServiceInstanceSelector.empty());
    NettyWsServer server =
        new NettyWsServer(
            properties,
            new JwtVerifier((RSAPublicKey) keyPair.getPublic(), "night-im", "night-im-client", 60),
            sender,
            new ConnectionGuard(20, 10),
            presenceStore,
            registry,
            NoopAckReporter.INSTANCE,
            new NoopReadReceiptPublisher(),
            new ConnectMetrics(new SimpleMeterRegistry(), registry));
    server.start();
    QueueingListener listener = new QueueingListener();
    WebSocket webSocket = null;
    try {
      webSocket =
          HttpClient.newHttpClient()
              .newWebSocketBuilder()
              .subprotocols("im.v1.protobuf")
              .buildAsync(URI.create("ws://127.0.0.1:" + server.port() + "/ws"), listener)
              .get(5, TimeUnit.SECONDS);

      webSocket
          .sendBinary(ByteBuffer.wrap(authEnvelope(token).toByteArray()), true)
          .get(5, TimeUnit.SECONDS);
      assertThat(listener.await(Command.AUTH_RESULT).getAuthResult().getSuccess()).isTrue();

      WsEnvelope ping = base(Command.PING).setRequestId("ping-1").build();
      webSocket.sendBinary(ByteBuffer.wrap(ping.toByteArray()), true).get(5, TimeUnit.SECONDS);
      assertThat(listener.await(Command.PONG).getCommand()).isEqualTo(Command.PONG);
    } finally {
      if (webSocket != null) {
        try {
          webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
          // 连接可能已由服务端关闭，清理阶段不再抛错。
        }
      }
      sender.close();
      server.stop();
      presenceExecutor.shutdownNow();
      connectionFactory.destroy();
    }
  }

  /** 故障演练：优雅停机必须先向已握手连接发送 KICK SERVER_SHUTTING_DOWN，再关闭连接， 让客户端区分“服务重启”和网络异常。 */
  @Test
  void sendsKickBeforeClosingConnectionsOnShutdown() throws Exception {
    KeyPair keyPair = generateKeyPair();
    String token = accessToken(keyPair);

    ConnectProperties properties = properties(1);
    ConnectionRegistry registry = new ConnectionRegistry();
    GrpcMessageSender sender =
        new GrpcMessageSender(properties.messageGrpc(), ServiceInstanceSelector.empty());
    NettyWsServer server =
        new NettyWsServer(
            properties,
            new JwtVerifier((RSAPublicKey) keyPair.getPublic(), "night-im", "night-im-client", 60),
            sender,
            new ConnectionGuard(20, 10),
            new NoopPresenceStore(),
            registry,
            NoopAckReporter.INSTANCE,
            new NoopReadReceiptPublisher(),
            new ConnectMetrics(new SimpleMeterRegistry(), registry));
    server.start();
    QueueingListener listener = new QueueingListener();
    WebSocket webSocket = null;
    boolean stopped = false;
    try {
      webSocket =
          HttpClient.newHttpClient()
              .newWebSocketBuilder()
              .subprotocols("im.v1.protobuf")
              .buildAsync(URI.create("ws://127.0.0.1:" + server.port() + "/ws"), listener)
              .get(5, TimeUnit.SECONDS);

      webSocket
          .sendBinary(ByteBuffer.wrap(authEnvelope(token).toByteArray()), true)
          .get(5, TimeUnit.SECONDS);
      assertThat(listener.await(Command.AUTH_RESULT).getAuthResult().getSuccess()).isTrue();

      server.stop();
      stopped = true;
      WsEnvelope kick = listener.await(Command.KICK);
      assertThat(kick.getKick().getReason()).isEqualTo(KickReason.SERVER_SHUTTING_DOWN);
    } finally {
      if (webSocket != null) {
        try {
          webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
          // 停机已关闭连接，清理阶段不再抛错。
        }
      }
      sender.close();
      if (!stopped) {
        server.stop();
      }
    }
  }

  private static ConnectProperties properties(int messageGrpcPort) {
    return new ConnectProperties(
        "connect-smoke",
        new ConnectProperties.Ws(0, "/ws", "im.v1.protobuf"),
        new ConnectProperties.Grpc(0),
        new ConnectProperties.Auth("unused", "night-im", "night-im-client", 60),
        new ConnectProperties.MessageGrpc("127.0.0.1", messageGrpcPort, 3000),
        new ConnectProperties.DispatchGrpc("127.0.0.1", 1, 1000),
        new ConnectProperties.Limits(
            65536, 16384, 30000, 90000, 10000, 20, 20, 10, 86_400_000L, 1_048_576L),
        new ConnectProperties.Presence(120_000L, PresenceWriteMode.V1, 64),
        new ConnectProperties.DeviceRegistry(60_000L, 20),
        new ConnectProperties.Netty(0, 1024, 0));
  }

  private static WsEnvelope authEnvelope(String token) {
    return base(Command.AUTH).setAuth(AuthRequest.newBuilder().setAccessToken(token)).build();
  }

  private static WsEnvelope sendEnvelope() {
    return base(Command.SEND_MESSAGE)
        .setClientMsgId("cmid-1")
        .setSendMessage(
            SendMessageRequest.newBuilder()
                .setConversationId("200")
                .setType(MessageType.TEXT)
                .setText("hello"))
        .build();
  }

  private static WsEnvelope.Builder base(Command command) {
    return WsEnvelope.newBuilder()
        .setProtocolVersion(1)
        .setCommand(command)
        .setRequestId("req-1")
        .setTimestamp(System.currentTimeMillis());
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
        } catch (InvalidProtocolBufferException e) {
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
