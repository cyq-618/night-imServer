package com.nightim.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.offline.OfflineMessageKey;
import com.nightim.common.presence.PresenceKey;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.dispatch.push.PushClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.message.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 真实 RocketMQ + Redis 的消费链路用例：发布副本事件 -> Dispatch 消费 -> 查 Presence -> 按节点聚合 -> PushClient
 * 收到目标设备；无在线路由时写设备维度离线缓存。 PushClient 用 mock 替代真实 Connect。默认不执行；设置 NIGHT_IM_MQ_NAMESRV 与
 * NIGHT_IM_REDIS_HOST 后手动跑。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "nightim.dispatch.mq.enabled=true",
      "nightim.dispatch.presence.read-mode=CANARY",
      "nightim.dispatch.presence.v2-tenant-ids[0]=2",
      "nightim.dispatch.presence.batch-enabled=true",
      "nightim.dispatch.presence.joint-read=true",
      "nightim.dispatch.offline.write-batch-size=32",
      "nightim.dispatch.mq.namesrv-addr=${NIGHT_IM_MQ_NAMESRV}",
      "nightim.dispatch.mq.topic=${NIGHT_IM_MQ_TOPIC:im-message-created}",
      "nightim.dispatch.mq.consumer-group=night-im-dispatch-it-${random.uuid}",
      "nightim.dispatch.mq.recall-consumer-group=night-im-dispatch-recall-it-${random.uuid}",
      "nightim.dispatch.connect-nodes.node-it=127.0.0.1:1",
      "nightim.dispatch.grpc.port=0",
      "spring.data.redis.host=${NIGHT_IM_REDIS_HOST}",
      "spring.data.redis.port=${NIGHT_IM_REDIS_PORT:6379}"
    })
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_MQ_NAMESRV", matches = ".+")
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class DispatchMqConsumeIT {

  private static final long TENANT_ID = 1L;

  @Autowired private StringRedisTemplate redis;

  @MockBean private PushClient pushClient;
  @Autowired private io.micrometer.core.instrument.MeterRegistry meters;

  private long memberId;
  private String deviceId;
  private long conversationId;

  @AfterEach
  void tearDown() {
    if (redis != null && deviceId != null) {
      redis.delete(PresenceKey.of(TENANT_ID, memberId, deviceId));
      redis.delete(DeviceRegistryKey.of(TENANT_ID, memberId));
      if (conversationId > 0) {
        redis.delete(OfflineMessageKey.of(TENANT_ID, memberId, deviceId, conversationId));
      }
    }
  }

  @Test
  void consumesEventRoutesToOnlineDeviceAndCallsPushBatch() throws Exception {
    memberId = 880_000L + (System.nanoTime() % 100_000L);
    deviceId = "it-device";
    writePresence(memberId, deviceId, "node-it", "conn-it");

    List<PushTarget> received = new CopyOnWriteArrayList<>();
    Mockito.when(pushClient.isConfigured("node-it")).thenReturn(true);
    Mockito.when(pushClient.pushBatch(eq("node-it"), anyList()))
        .thenAnswer(
            invocation -> {
              List<PushTarget> targets = invocation.getArgument(1);
              received.addAll(targets);
              PushBatchResponse.Builder response =
                  PushBatchResponse.newBuilder().setNodeId("node-it");
              for (PushTarget target : targets) {
                response.addResults(
                    PushResult.newBuilder()
                        .setDeviceId(target.getDeviceId())
                        .setConnectionId(target.getConnectionId())
                        .setStatus(PushStatus.DELIVERED));
              }
              return response.build();
            });

    publishUntil(event("it-copy-" + UUID.randomUUID()), () -> !received.isEmpty());

    assertThat(received)
        .anySatisfy(
            target -> {
              assertThat(target.getTargetMemberId()).isEqualTo(memberId);
              assertThat(target.getDeviceId()).isEqualTo(deviceId);
              assertThat(target.getConnectionId()).isEqualTo("conn-it");
              assertThat(target.getMessage().getText()).isEqualTo("hello-dispatch");
            });
  }

  @Test
  void savesOfflineCopyForRegisteredDeviceWithoutPresence() throws Exception {
    memberId = 890_000L + (System.nanoTime() % 100_000L);
    deviceId = "it-offline-device";
    conversationId = 300_000L + (System.nanoTime() % 100_000L);
    writeDeviceRegistry(memberId, deviceId);

    String offlineKey = OfflineMessageKey.of(TENANT_ID, memberId, deviceId, conversationId);
    publishUntil(
        event("it-offline-copy-" + UUID.randomUUID()),
        () -> {
          Long size = redis.opsForZSet().size(offlineKey);
          return size != null && size > 0;
        });

    Set<String> payloads = redis.opsForZSet().range(offlineKey, 0, -1);
    assertThat(payloads).hasSize(1);
    OfflineMessage saved =
        new ObjectMapper().readValue(payloads.iterator().next(), OfflineMessage.class);
    assertThat(saved.conversationId()).isEqualTo(Long.toString(conversationId));
    assertThat(saved.seq()).isEqualTo(7L);
    assertThat(saved.text()).isEqualTo("hello-dispatch");
    assertThat(saved.msgType()).isEqualTo("TEXT");
    Long ttl = redis.getExpire(offlineKey, TimeUnit.MILLISECONDS);
    assertThat(ttl).isNotNull().isPositive();
    assertThat(redis.hasKey(PresenceKey.of(TENANT_ID, memberId, deviceId))).isFalse();
  }

  @Test
  void consumesHundredMemberV2ShardWithoutWritingLiveDevice() throws Exception {
    long tenant = 2L;
    long first = 1_000_000_000L + Math.floorMod(System.nanoTime(), 100_000_000L);
    long last = first + 99;
    long conversation = first + 100;
    var members = java.util.stream.LongStream.rangeClosed(first, last).boxed().toList();
    String hash = PresenceKey.memberKeyV2(tenant, last);
    String registry = DeviceRegistryKey.of(tenant, last);
    String live = OfflineMessageKey.of(tenant, last, "phone", conversation);
    String other = OfflineMessageKey.of(tenant, last, "tablet", conversation);
    String registered = DeviceRegistryKey.of(tenant, first);
    String firstBox = OfflineMessageKey.of(tenant, first, "phone", conversation);
    try {
      redis
          .opsForHash()
          .put(
              hash,
              "phone",
              com.nightim.common.presence.PresenceCodecV2.encode(
                  new com.nightim.common.presence.PresenceValueV2(
                      "node-it", "v2-last", System.currentTimeMillis() + 60000)));
      redis.opsForZSet().add(registry, "phone", 3);
      redis.opsForZSet().add(registry, "tablet", 2);
      redis.opsForZSet().add(registered, "phone", 1);
      List<PushTarget> received = new CopyOnWriteArrayList<>();
      Mockito.when(pushClient.isConfigured("node-it")).thenReturn(true);
      Mockito.when(pushClient.pushBatch(eq("node-it"), anyList()))
          .thenAnswer(
              call -> {
                List<PushTarget> targets = call.getArgument(1);
                received.addAll(targets);
                return PushBatchResponse.newBuilder()
                    .setNodeId("node-it")
                    .addResults(
                        PushResult.newBuilder()
                            .setDeviceId("phone")
                            .setConnectionId("v2-last")
                            .setStatus(PushStatus.DELIVERED))
                    .build();
              });
      var msg =
          new MessageCreatedEvent(
              "it-v2-" + UUID.randomUUID(),
              1L,
              "it-v2",
              tenant,
              conversation,
              "GROUP",
              7L,
              10L,
              "dev-sender",
              "cmid-it",
              "TEXT",
              "mixed",
              null,
              null,
              0L,
              null,
              null,
              100L,
              200L,
              first,
              members,
              0,
              1);
      publishUntil(msg, () -> !received.isEmpty());
      assertThat(received).hasSize(1);
      assertThat(received.get(0).getTargetMemberId()).isEqualTo(last);
      assertThat(received.get(0).getDeviceId()).isEqualTo("phone");
      assertThat(redis.hasKey(live)).isFalse();
      assertThat(redis.opsForZSet().zCard(firstBox)).isOne();
      assertThat(redis.opsForZSet().zCard(other)).isOne();
      assertThat(
              meters
                  .get("nightim.dispatch.presence.route.lookups")
                  .tag("path", "v2_joint")
                  .counter()
                  .count())
          .isPositive();
      assertThat(meters.get("nightim.dispatch.offline.batch.duration").timer().count())
          .isPositive();
    } finally {
      redis.delete(List.of(hash, registry, registered, live, other, firstBox));
    }
  }

  private MessageCreatedEvent event(String copyId) {
    return new MessageCreatedEvent(
        copyId,
        1L,
        "it-uuid",
        TENANT_ID,
        conversationId > 0 ? conversationId : 200L,
        "GROUP",
        7L,
        10L,
        "dev-sender",
        "cmid-it",
        "TEXT",
        "hello-dispatch",
        null,
        null,
        0L,
        null,
        null,
        100L,
        200L,
        memberId,
        java.util.List.of(memberId),
        0,
        1);
  }

  private void publishUntil(MessageCreatedEvent event, BooleanSupplier done) throws Exception {
    String namesrv = System.getenv("NIGHT_IM_MQ_NAMESRV");
    String topic = System.getenv().getOrDefault("NIGHT_IM_MQ_TOPIC", "im-message-created");
    byte[] body = new ObjectMapper().writeValueAsString(event).getBytes(StandardCharsets.UTF_8);
    DefaultMQProducer producer =
        new DefaultMQProducer("night-im-dispatch-it-producer-" + UUID.randomUUID());
    producer.setNamesrvAddr(namesrv);
    producer.start();
    try {
      // 新消费组完成 rebalance 前可能把首条消息当作"启动前的旧消息"跳过；
      // 同一 copyId 重复发布，进程内去重会保证只推送/落离线一次。
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      while (System.nanoTime() < deadline && !done.getAsBoolean()) {
        producer.send(new Message(topic, "", body));
        long untilNextSend = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (System.nanoTime() < untilNextSend && !done.getAsBoolean()) {
          Thread.sleep(100L);
        }
      }
    } finally {
      producer.shutdown();
    }
  }

  private void writePresence(long member, String device, String nodeId, String connectionId) {
    String key = PresenceKey.of(TENANT_ID, member, device);
    redis
        .opsForHash()
        .putAll(
            key,
            Map.of(
                PresenceKey.FIELD_NODE_ID, nodeId,
                PresenceKey.FIELD_CONNECTION_ID, connectionId,
                PresenceKey.FIELD_EXPIRE_AT, Long.toString(System.currentTimeMillis() + 60_000L)));
    redis.expire(key, 60, TimeUnit.SECONDS);
  }

  private void writeDeviceRegistry(long member, String device) {
    String key = DeviceRegistryKey.of(TENANT_ID, member);
    redis.opsForZSet().add(key, device, System.currentTimeMillis());
    redis.expire(key, 60, TimeUnit.SECONDS);
  }
}
