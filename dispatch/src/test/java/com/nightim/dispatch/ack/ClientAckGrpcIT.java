package com.nightim.dispatch.ack;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.grpc.GracefulGrpcServer;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.offline.OfflineMessageKey;
import com.nightim.common.proto.push.v1.ClientAckItem;
import com.nightim.common.proto.push.v1.ClientAckReport;
import com.nightim.common.proto.push.v1.ClientAckResponse;
import com.nightim.common.proto.push.v1.ClientAckServiceGrpc;
import com.nightim.dispatch.offline.OfflineMessageStore;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 真实 Redis + 真实 gRPC Server 的 ACK 删除链路：Connect 侧上报的 ReportClientAck 能在 Dispatch 删除该设备对应会话的离线副本。
 * 默认不执行；设置 NIGHT_IM_REDIS_HOST 后手动跑。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "nightim.dispatch.grpc.port=0",
      "nightim.dispatch.metrics.port=19103",
      "nightim.dispatch.mq.enabled=false",
      "spring.data.redis.host=${NIGHT_IM_REDIS_HOST}",
      "spring.data.redis.port=${NIGHT_IM_REDIS_PORT:6379}"
    })
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class ClientAckGrpcIT {

  @Autowired private GracefulGrpcServer dispatchGrpcServer;

  @Autowired private OfflineMessageStore offlineStore;

  @Autowired private StringRedisTemplate redis;

  private long tenantId;
  private long memberId;
  private String deviceId;
  private String otherDeviceId;
  private long conversationId;

  @AfterEach
  void tearDown() {
    if (redis != null && deviceId != null) {
      redis.delete(
          List.of(
              OfflineMessageKey.of(tenantId, memberId, deviceId, conversationId),
              OfflineMessageKey.of(tenantId, memberId, otherDeviceId, conversationId)));
    }
  }

  @Test
  void reportClientAckRemovesOfflineCopiesOverRealGrpc() {
    tenantId = 900_000L + (System.nanoTime() % 100_000L);
    memberId = 61L;
    deviceId = "it-ack-device-" + System.nanoTime();
    otherDeviceId = "it-other-device-" + System.nanoTime();
    conversationId = 400_000L + (System.nanoTime() % 100_000L);
    offlineStore.append(tenantId, memberId, deviceId, message(5L));
    offlineStore.append(tenantId, memberId, deviceId, message(6L));
    // 同一成员另一台设备的离线副本：ACK 只允许清除上报设备，不能误删其他设备。
    offlineStore.append(tenantId, memberId, otherDeviceId, message(5L));
    offlineStore.append(tenantId, memberId, otherDeviceId, message(6L));

    ManagedChannel channel =
        NettyChannelBuilder.forAddress("127.0.0.1", dispatchGrpcServer.port())
            .usePlaintext()
            .build();
    try {
      ClientAckResponse response =
          ClientAckServiceGrpc.newBlockingStub(channel)
              .withDeadlineAfter(3, TimeUnit.SECONDS)
              .reportClientAck(
                  ClientAckReport.newBuilder()
                      .setTenantId(tenantId)
                      .setMemberId(memberId)
                      .setDeviceId(deviceId)
                      .addItems(item(5L))
                      .addItems(item(6L))
                      .build());

      assertThat(response.getRemoved()).isEqualTo(2);
      assertThat(redis.hasKey(OfflineMessageKey.of(tenantId, memberId, deviceId, conversationId)))
          .isFalse();
      assertThat(
              redis
                  .opsForZSet()
                  .zCard(OfflineMessageKey.of(tenantId, memberId, otherDeviceId, conversationId)))
          .isEqualTo(2L);
    } finally {
      channel.shutdownNow();
    }
  }

  private OfflineMessage message(long seq) {
    return new OfflineMessage(
        "uuid-1|G|61",
        "uuid-1",
        Long.toString(conversationId),
        "GROUP",
        seq,
        10L,
        "cmid-" + seq,
        "TEXT",
        "hello",
        "",
        "",
        0L,
        "",
        "",
        100L,
        200L);
  }

  private ClientAckItem item(long seq) {
    return ClientAckItem.newBuilder()
        .setMessageId("uuid-1")
        .setConversationId(Long.toString(conversationId))
        .setSeq(seq)
        .build();
  }
}
