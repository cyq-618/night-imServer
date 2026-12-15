package com.nightim.connect.netty;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.nightim.common.event.ReadReceiptEvent;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.ws.v1.AckItem;
import com.nightim.common.proto.ws.v1.AckStatus;
import com.nightim.common.proto.ws.v1.AuthRequest;
import com.nightim.common.proto.ws.v1.ClientAck;
import com.nightim.common.proto.ws.v1.Command;
import com.nightim.common.proto.ws.v1.ErrorInfo;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.common.proto.ws.v1.Ping;
import com.nightim.common.proto.ws.v1.ReadReceiptBatch;
import com.nightim.common.proto.ws.v1.ReadReceiptItem;
import com.nightim.common.proto.ws.v1.SendMessageRequest;
import com.nightim.common.proto.ws.v1.WsEnvelope;
import com.nightim.connect.ack.AckReporter;
import com.nightim.connect.auth.JwtVerifier;
import com.nightim.connect.config.ConnectProperties;
import com.nightim.connect.message.MessageSender;
import com.nightim.connect.metrics.ConnectMetrics;
import com.nightim.connect.presence.PresenceStore;
import com.nightim.connect.presence.PresenceWriteMode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.util.concurrent.GlobalEventExecutor;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WsFrameHandlerTest {

  private static final String ISSUER = "night-im";
  private static final String AUDIENCE = "night-im-client";

  private static KeyPair keyPair;

  private FakeMessageSender sender;
  private RecordingPresenceStore presence;
  private RecordingAckReporter ack;
  private List<ReadReceiptEvent> readReceiptEvents;
  private EmbeddedChannel channel;

  @BeforeAll
  static void generateKeyPair() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    keyPair = generator.generateKeyPair();
  }

  @BeforeEach
  void setUp() {
    sender = new FakeMessageSender();
    presence = new RecordingPresenceStore();
    ack = new RecordingAckReporter();
    readReceiptEvents = List.of();
    channel = newChannel(properties(20));
  }

  @AfterEach
  void tearDown() {
    channel.finishAndReleaseAll();
  }

  @Test
  void authSucceedsAndReturnsHeartbeatInterval() {
    write(authEnvelope(token(Instant.now().plusSeconds(600))));

    WsEnvelope result = readEnvelope();

    assertThat(result.getCommand()).isEqualTo(Command.AUTH_RESULT);
    assertThat(result.getAuthResult().getSuccess()).isTrue();
    assertThat(result.getAuthResult().getHeartbeatIntervalMs()).isEqualTo(30000);
  }

  @Test
  void frameBeforeAuthReturnsUnauthenticated() {
    write(pingEnvelope());

    WsEnvelope error = readEnvelope();

    assertThat(error.getCommand()).isEqualTo(Command.ERROR);
    assertThat(error.getError().getCode()).isEqualTo(40101);
    assertThat(channel.isActive()).isTrue();
  }

  @Test
  void thirdUnauthenticatedFrameClosesConnection() {
    for (int i = 0; i < 2; i++) {
      write(pingEnvelope());
      assertThat(readEnvelope().getError().getCode()).isEqualTo(40101);
    }

    write(pingEnvelope());

    assertThat(readEnvelope().getError().getCode()).isEqualTo(40105);
    assertThat(channel.isActive()).isFalse();
  }

  @Test
  void expiredTokenReturnsAuthResultAndCloses() {
    write(authEnvelope(token(Instant.now().minusSeconds(120))));

    WsEnvelope result = readEnvelope();

    assertThat(result.getCommand()).isEqualTo(Command.AUTH_RESULT);
    assertThat(result.getAuthResult().getSuccess()).isFalse();
    assertThat(result.getAuthResult().getError().getCode()).isEqualTo(40102);
    assertThat(channel.isActive()).isFalse();
  }

  @Test
  void duplicateAuthReturnsAlreadyAuthenticated() {
    authenticate();

    write(authEnvelope(token(Instant.now().plusSeconds(600))));

    WsEnvelope error = readEnvelope();
    assertThat(error.getCommand()).isEqualTo(Command.ERROR);
    assertThat(error.getError().getCode()).isEqualTo(40106);
  }

  @Test
  void pingAfterAuthReturnsPong() {
    authenticate();

    write(pingEnvelope());

    WsEnvelope pong = readEnvelope();
    assertThat(pong.getCommand()).isEqualTo(Command.PONG);
    assertThat(pong.getPong().getServerTimestamp()).isPositive();
  }

  @Test
  void authRegistersPresenceForTheConnection() {
    write(authEnvelope(token(Instant.now().plusSeconds(600))));

    assertThat(readEnvelope().getAuthResult().getSuccess()).isTrue();
    assertThat(presence.events).hasSize(1);
    PresenceEvent event = presence.events.get(0);
    assertThat(event.operation()).isEqualTo("register");
    assertThat(event.tenantId()).isEqualTo(1L);
    assertThat(event.memberId()).isEqualTo(11L);
    assertThat(event.deviceId()).isEqualTo("dev-1");
    assertThat(event.connectionId()).isNotBlank();
  }

  @Test
  void failedAuthDoesNotRegisterPresence() {
    write(authEnvelope(token(Instant.now().minusSeconds(120))));

    assertThat(readEnvelope().getAuthResult().getSuccess()).isFalse();
    assertThat(presence.events).isEmpty();
  }

  @Test
  void pingRenewsPresenceOfTheSameConnection() {
    authenticate();
    String connectionId = presence.events.get(0).connectionId();

    write(pingEnvelope());
    readEnvelope();

    assertThat(presence.events)
        .extracting(PresenceEvent::operation)
        .containsExactly("register", "renew");
    assertThat(presence.events.get(1).connectionId()).isEqualTo(connectionId);
  }

  @Test
  void connectionCloseRemovesPresenceOfTheSameConnection() {
    authenticate();
    String connectionId = presence.events.get(0).connectionId();

    channel.finish();

    assertThat(presence.events)
        .extracting(PresenceEvent::operation)
        .containsExactly("register", "remove");
    assertThat(presence.events.get(1).connectionId()).isEqualTo(connectionId);
  }

  @Test
  void serverOnlyCommandReturnsUnsupported() {
    authenticate();

    write(envelope(Command.KICK).build());

    WsEnvelope error = readEnvelope();
    assertThat(error.getCommand()).isEqualTo(Command.ERROR);
    assertThat(error.getError().getCode()).isEqualTo(40004);
    assertThat(channel.isActive()).isTrue();
  }

  @Test
  void textFrameIsRejectedAndClosed() {
    channel.writeInbound(new TextWebSocketFrame("plain-text"));

    WsEnvelope error = readEnvelope();
    assertThat(error.getCommand()).isEqualTo(Command.ERROR);
    assertThat(error.getError().getCode()).isEqualTo(40001);
    assertThat(channel.isActive()).isFalse();
  }

  @Test
  void handshakeWithWrongSubprotocolIsClosed() {
    EmbeddedChannel wrong = new EmbeddedChannel(handler(properties(20)));
    try {
      wrong
          .pipeline()
          .fireUserEventTriggered(
              new WebSocketServerProtocolHandler.HandshakeComplete(
                  "/ws", new DefaultHttpHeaders(), "other.protocol"));

      WsEnvelope error = readEnvelope(wrong);
      assertThat(error.getCommand()).isEqualTo(Command.ERROR);
      assertThat(error.getError().getCode()).isEqualTo(40001);
      assertThat(wrong.isActive()).isFalse();
    } finally {
      wrong.finishAndReleaseAll();
    }
  }

  @Test
  void sendMessageReturnsOkAckWithEchoedIds() {
    authenticate();
    sender.response =
        SendMessageGrpcResponse.newBuilder()
            .setStatus(AckStatus.OK)
            .setMessageId("101")
            .setConversationId("200")
            .setSeq(7L)
            .setServerTimestamp(1234L)
            .build();

    write(sendEnvelope("200", MessageType.TEXT, "hello"));

    WsEnvelope ack = readEnvelope();
    assertThat(ack.getCommand()).isEqualTo(Command.SEND_ACK);
    assertThat(ack.getRequestId()).isEqualTo("req-1");
    assertThat(ack.getClientMsgId()).isEqualTo("cmid-1");
    assertThat(ack.getSendAck().getStatus()).isEqualTo(AckStatus.OK);
    assertThat(ack.getSendAck().getMessageId()).isEqualTo("101");
    assertThat(ack.getSendAck().getSeq()).isEqualTo(7L);
    assertThat(sender.conversationIds).containsExactly("200");
  }

  @Test
  void rejectedSendResultMapsToRejectedAck() {
    authenticate();
    sender.response =
        SendMessageGrpcResponse.newBuilder()
            .setStatus(AckStatus.REJECTED)
            .setConversationId("200")
            .setError(ErrorInfo.newBuilder().setCode(40302).setMessage("不在会话成员范围"))
            .build();

    write(sendEnvelope("200", MessageType.TEXT, "hello"));

    WsEnvelope ack = readEnvelope();
    assertThat(ack.getSendAck().getStatus()).isEqualTo(AckStatus.REJECTED);
    assertThat(ack.getSendAck().getError().getCode()).isEqualTo(40302);
  }

  @Test
  void grpcFailureReturnsRetryableAck() {
    authenticate();
    sender.failure = new StatusRuntimeException(Status.UNAVAILABLE);

    write(sendEnvelope("200", MessageType.TEXT, "hello"));

    WsEnvelope ack = readEnvelope();
    assertThat(ack.getSendAck().getStatus()).isEqualTo(AckStatus.RETRYABLE);
    assertThat(ack.getSendAck().getError().getCode()).isEqualTo(50301);
    assertThat(ack.getSendAck().getError().getRetryable()).isTrue();
  }

  @Test
  void oversizedTextIsRejectedWithoutCallingMessageService() {
    authenticate();

    write(sendEnvelope("200", MessageType.TEXT, "x".repeat(16 * 1024 + 1)));

    WsEnvelope ack = readEnvelope();
    assertThat(ack.getSendAck().getStatus()).isEqualTo(AckStatus.REJECTED);
    assertThat(ack.getSendAck().getError().getCode()).isEqualTo(40002);
    assertThat(sender.conversationIds).isEmpty();
  }

  @Test
  void attachmentMessageIsForwardedWithFileId() {
    authenticate();
    sender.response =
        SendMessageGrpcResponse.newBuilder()
            .setStatus(AckStatus.OK)
            .setMessageId("101")
            .setConversationId("200")
            .setSeq(7L)
            .setServerTimestamp(1234L)
            .build();

    write(attachmentEnvelope("200", MessageType.IMAGE, "file-1"));

    WsEnvelope ack = readEnvelope();
    assertThat(ack.getSendAck().getStatus()).isEqualTo(AckStatus.OK);
    assertThat(sender.conversationIds).containsExactly("200");
    assertThat(sender.fileIds).containsExactly("file-1");
  }

  @Test
  void attachmentMessageWithoutFileIdIsRejected() {
    authenticate();

    write(sendEnvelope("200", MessageType.IMAGE, "hello"));

    WsEnvelope ack = readEnvelope();
    assertThat(ack.getSendAck().getStatus()).isEqualTo(AckStatus.REJECTED);
    assertThat(ack.getSendAck().getError().getCode()).isEqualTo(40001);
    assertThat(sender.conversationIds).isEmpty();
  }

  @Test
  void invalidConversationIdIsRejected() {
    authenticate();

    write(sendEnvelope("abc", MessageType.TEXT, "hello"));

    WsEnvelope ack = readEnvelope();
    assertThat(ack.getSendAck().getStatus()).isEqualTo(AckStatus.REJECTED);
    assertThat(ack.getSendAck().getError().getCode()).isEqualTo(40001);
    assertThat(sender.conversationIds).isEmpty();
  }

  @Test
  void rateLimitRejectsSecondSendWhenQuotaIsOne() {
    channel.finishAndReleaseAll();
    channel = newChannel(properties(1));
    authenticate();
    sender.response =
        SendMessageGrpcResponse.newBuilder()
            .setStatus(AckStatus.OK)
            .setMessageId("101")
            .setConversationId("200")
            .setSeq(1L)
            .build();

    write(sendEnvelope("200", MessageType.TEXT, "first"));
    assertThat(readEnvelope().getSendAck().getStatus()).isEqualTo(AckStatus.OK);

    write(sendEnvelope("200", MessageType.TEXT, "second"));

    WsEnvelope error = readEnvelope();
    assertThat(error.getCommand()).isEqualTo(Command.ERROR);
    assertThat(error.getError().getCode()).isEqualTo(42901);
    assertThat(error.getError().getRetryAfterMs()).isPositive();
    assertThat(sender.conversationIds).hasSize(1);
  }

  @Test
  void clientAckIsForwardedWithAuthenticatedIdentity() {
    authenticate();

    write(ackEnvelope(ackItem("200", 5L), ackItem("200", 6L), ackItem("201", 7L)));

    assertThat(ack.events).hasSize(1);
    AckEvent event = ack.events.get(0);
    assertThat(event.tenantId()).isEqualTo(1L);
    assertThat(event.memberId()).isEqualTo(11L);
    assertThat(event.deviceId()).isEqualTo("dev-1");
    assertThat(event.items()).extracting(AckItem::getSeq).containsExactly(5L, 6L, 7L);
    // 接收 ACK 不向客户端回帧。
    assertThat((Object) channel.readOutbound()).isNull();
  }

  @Test
  void clientAckSkipsItemsWithoutValidConversationOrSeq() {
    authenticate();

    write(ackEnvelope(ackItem("200", 5L), ackItem("abc", 6L), ackItem("201", 0L)));

    assertThat(ack.events).hasSize(1);
    assertThat(ack.events.get(0).items()).extracting(AckItem::getSeq).containsExactly(5L);
  }

  @Test
  void clientAckWithWantResultReturnsResultFrame() {
    authenticate();
    ack.removed = 2;

    write(ackEnvelope(true, ackItem("200", 5L), ackItem("201", 7L)));

    WsEnvelope result = readEnvelope();
    assertThat(result.getCommand()).isEqualTo(Command.CLIENT_ACK_RESULT);
    assertThat(result.getRequestId()).isEqualTo("req-1");
    assertThat(result.getClientAckResult().getAcceptedCount()).isEqualTo(2);
    assertThat(result.getClientAckResult().getRemovedCount()).isEqualTo(2);
    assertThat(result.getClientAckResult().hasError()).isFalse();
  }

  @Test
  void clientAckWithWantResultReportsDispatchFailure() {
    authenticate();
    ack.failure = new IllegalStateException("dispatch unavailable");

    write(ackEnvelope(true, ackItem("200", 5L)));

    WsEnvelope result = readEnvelope();
    assertThat(result.getCommand()).isEqualTo(Command.CLIENT_ACK_RESULT);
    assertThat(result.getClientAckResult().getAcceptedCount()).isEqualTo(1);
    assertThat(result.getClientAckResult().getRemovedCount()).isZero();
    assertThat(result.getClientAckResult().getError().getCode()).isEqualTo(50301);
    assertThat(result.getClientAckResult().getError().getRetryable()).isTrue();
    assertThat(channel.isActive()).isTrue();
  }

  @Test
  void clientAckResultCountsOnlyValidItems() {
    authenticate();
    ack.removed = 1;

    write(ackEnvelope(true, ackItem("200", 5L), ackItem("invalid", 6L), ackItem("201", 7L)));

    WsEnvelope result = readEnvelope();
    assertThat(result.getClientAckResult().getAcceptedCount()).isEqualTo(2);
    assertThat(result.getClientAckResult().getRemovedCount()).isEqualTo(1);
  }

  @Test
  void clientAckWithoutValidItemsReturnsError() {
    authenticate();

    write(ackEnvelope(ackItem("abc", 5L)));

    WsEnvelope error = readEnvelope();
    assertThat(error.getCommand()).isEqualTo(Command.ERROR);
    assertThat(error.getError().getCode()).isEqualTo(40001);
    assertThat(ack.events).isEmpty();
    assertThat(channel.isActive()).isTrue();
  }

  @Test
  void clientAckOverLimitIsRejectedWithoutForwarding() {
    authenticate();
    AckItem[] items = new AckItem[201];
    for (int i = 0; i < items.length; i++) {
      items[i] = ackItem("200", i + 1L);
    }

    write(ackEnvelope(items));

    WsEnvelope error = readEnvelope();
    assertThat(error.getCommand()).isEqualTo(Command.ERROR);
    assertThat(error.getError().getCode()).isEqualTo(40001);
    assertThat(ack.events).isEmpty();
  }

  @Test
  void readReceiptBatchPublishesValidItemsAndAcks() {
    authenticate();
    WsEnvelope batch =
        WsEnvelope.newBuilder()
            .setProtocolVersion(1)
            .setCommand(Command.READ_RECEIPT_BATCH)
            .setRequestId("rr-1")
            .setReadReceiptBatch(
                ReadReceiptBatch.newBuilder()
                    .setConversationId("200")
                    .addItems(
                        ReadReceiptItem.newBuilder()
                            .setMessageId("m-1")
                            .setSenderId(12L)
                            .setSeq(5L))
                    .addItems(
                        ReadReceiptItem.newBuilder().setMessageId("").setSenderId(12L).setSeq(6L)))
            .build();

    write(batch);

    WsEnvelope ackFrame = readEnvelope();
    assertThat(ackFrame.getCommand()).isEqualTo(Command.READ_RECEIPT_ACK);
    assertThat(ackFrame.getReadReceiptAck().getAcceptedCount()).isEqualTo(1);
    assertThat(readReceiptEvents).hasSize(1);
    assertThat(readReceiptEvents.get(0).readerId()).isEqualTo(11L);
    assertThat(readReceiptEvents.get(0).senderId()).isEqualTo(12L);
    assertThat(readReceiptEvents.get(0).conversationId()).isEqualTo(200L);
  }

  private EmbeddedChannel newChannel(ConnectProperties properties) {
    EmbeddedChannel created = new EmbeddedChannel(handler(properties));
    created
        .pipeline()
        .fireUserEventTriggered(
            new WebSocketServerProtocolHandler.HandshakeComplete(
                "/ws", new DefaultHttpHeaders(), "im.v1.protobuf"));
    return created;
  }

  private WsFrameHandler handler(ConnectProperties properties) {
    JwtVerifier verifier =
        new JwtVerifier((RSAPublicKey) keyPair.getPublic(), ISSUER, AUDIENCE, 60);
    ConnectionRegistry registry = new ConnectionRegistry();
    return new WsFrameHandler(
        properties,
        verifier,
        sender,
        new ConnectionGuard(20, 10),
        presence,
        registry,
        ack,
        events -> {
          readReceiptEvents = events;
          return CompletableFuture.completedFuture(events.size());
        },
        new DefaultChannelGroup(GlobalEventExecutor.INSTANCE),
        new ConnectMetrics(new SimpleMeterRegistry(), registry));
  }

  private void authenticate() {
    write(authEnvelope(token(Instant.now().plusSeconds(600))));
    WsEnvelope result = readEnvelope();
    assertThat(result.getAuthResult().getSuccess()).isTrue();
  }

  private void write(WsEnvelope envelope) {
    channel.writeInbound(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(envelope.toByteArray())));
  }

  private WsEnvelope readEnvelope() {
    return readEnvelope(channel);
  }

  private static WsEnvelope readEnvelope(EmbeddedChannel source) {
    BinaryWebSocketFrame frame = source.readOutbound();
    assertThat(frame).as("expected an outbound binary frame").isNotNull();
    try {
      return WsEnvelope.parseFrom(ByteBufUtil.getBytes(frame.content()));
    } catch (Exception e) {
      throw new AssertionError(e);
    } finally {
      frame.release();
    }
  }

  private static WsEnvelope authEnvelope(String token) {
    return envelope(Command.AUTH).setAuth(AuthRequest.newBuilder().setAccessToken(token)).build();
  }

  private static WsEnvelope pingEnvelope() {
    return envelope(Command.PING).setPing(Ping.getDefaultInstance()).build();
  }

  private static WsEnvelope sendEnvelope(String conversationId, MessageType type, String text) {
    return envelope(Command.SEND_MESSAGE)
        .setClientMsgId("cmid-1")
        .setSendMessage(
            SendMessageRequest.newBuilder()
                .setConversationId(conversationId)
                .setType(type)
                .setText(text))
        .build();
  }

  private static WsEnvelope attachmentEnvelope(
      String conversationId, MessageType type, String fileId) {
    return envelope(Command.SEND_MESSAGE)
        .setClientMsgId("cmid-1")
        .setSendMessage(
            SendMessageRequest.newBuilder()
                .setConversationId(conversationId)
                .setType(type)
                .setFileId(fileId))
        .build();
  }

  private static WsEnvelope ackEnvelope(AckItem... items) {
    return ackEnvelope(false, items);
  }

  private static WsEnvelope ackEnvelope(boolean wantResult, AckItem... items) {
    return envelope(Command.CLIENT_ACK)
        .setClientAck(ClientAck.newBuilder().addAllItems(List.of(items)).setWantResult(wantResult))
        .build();
  }

  private static AckItem ackItem(String conversationId, long seq) {
    return AckItem.newBuilder()
        .setMessageId("m-" + seq)
        .setConversationId(conversationId)
        .setSeq(seq)
        .build();
  }

  private static WsEnvelope.Builder envelope(Command command) {
    return WsEnvelope.newBuilder()
        .setProtocolVersion(1)
        .setCommand(command)
        .setRequestId("req-1")
        .setTimestamp(System.currentTimeMillis());
  }

  private static String token(Instant expiration) {
    try {
      JWTClaimsSet claims =
          new JWTClaimsSet.Builder()
              .issuer(ISSUER)
              .audience(AUDIENCE)
              .subject("7")
              .issueTime(new Date())
              .expirationTime(Date.from(expiration))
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
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static ConnectProperties properties(int sendRatePerSecond) {
    return new ConnectProperties(
        "connect-test",
        new ConnectProperties.Ws(0, "/ws", "im.v1.protobuf"),
        new ConnectProperties.Grpc(0),
        new ConnectProperties.Auth("unused", ISSUER, AUDIENCE, 60),
        new ConnectProperties.MessageGrpc("127.0.0.1", 9090, 3000),
        new ConnectProperties.DispatchGrpc("127.0.0.1", 9002, 2000),
        new ConnectProperties.Limits(
            65536, 16384, 30000, 90000, 10000, sendRatePerSecond, 20, 10, 86_400_000L, 1_048_576L),
        new ConnectProperties.Presence(120_000L, PresenceWriteMode.V1, 64),
        new ConnectProperties.DeviceRegistry(2_592_000_000L, 20),
        new ConnectProperties.Netty(0, 1024, 0));
  }

  private record PresenceEvent(
      String operation, long tenantId, long memberId, String deviceId, String connectionId) {}

  private record AckEvent(long tenantId, long memberId, String deviceId, List<AckItem> items) {}

  private static final class RecordingAckReporter implements AckReporter {

    private final List<AckEvent> events = new ArrayList<>();
    private Integer removed = 0;
    private RuntimeException failure;

    @Override
    public ListenableFuture<Integer> report(
        long tenantId, long memberId, String deviceId, List<AckItem> items) {
      events.add(new AckEvent(tenantId, memberId, deviceId, List.copyOf(items)));
      if (failure != null) {
        return Futures.immediateFailedFuture(failure);
      }
      return Futures.immediateFuture(removed);
    }
  }

  private static final class RecordingPresenceStore implements PresenceStore {

    private final List<PresenceEvent> events = new ArrayList<>();

    @Override
    public void register(long tenantId, long memberId, String deviceId, String connectionId) {
      events.add(new PresenceEvent("register", tenantId, memberId, deviceId, connectionId));
    }

    @Override
    public void renew(long tenantId, long memberId, String deviceId, String connectionId) {
      events.add(new PresenceEvent("renew", tenantId, memberId, deviceId, connectionId));
    }

    @Override
    public void remove(long tenantId, long memberId, String deviceId, String connectionId) {
      events.add(new PresenceEvent("remove", tenantId, memberId, deviceId, connectionId));
    }

    @Override
    public Optional<PresenceRoute> find(long tenantId, long memberId, String deviceId) {
      return Optional.empty();
    }
  }

  private static final class FakeMessageSender implements MessageSender {

    private final List<String> conversationIds = new ArrayList<>();
    private final List<String> fileIds = new ArrayList<>();
    private SendMessageGrpcResponse response =
        SendMessageGrpcResponse.newBuilder()
            .setStatus(AckStatus.OK)
            .setMessageId("101")
            .setConversationId("200")
            .setSeq(1L)
            .setServerTimestamp(1234L)
            .build();
    private RuntimeException failure;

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
      conversationIds.add(conversationId);
      fileIds.add(fileId);
      if (failure != null) {
        return Futures.immediateFailedFuture(failure);
      }
      return Futures.immediateFuture(response);
    }
  }
}
