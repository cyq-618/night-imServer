package com.nightim.dispatch.offline;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.offline.OfflineMessageKey;
import com.nightim.dispatch.config.DispatchProperties;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 真实 Redis 的设备维度离线缓存用例。默认不执行；设置 NIGHT_IM_REDIS_HOST 后手动跑： NIGHT_IM_REDIS_HOST=... .\mvnw.cmd -pl
 * dispatch -am test "-Dtest=RedisOfflineMessageStoreIT" "-Dsurefire.failIfNoSpecifiedTests=false"
 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class RedisOfflineMessageStoreIT {

  private static final long CONVERSATION_ID = 300L;
  private static final long TTL_MS = 60_000L;
  private static final int MAX_PER_CONVERSATION = 3;

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redis;
  private RedisOfflineMessageStore store;
  private ObjectMapper objectMapper;
  private long tenantId;
  private long memberId;
  private String deviceId;

  @BeforeEach
  void setUp() {
    RedisStandaloneConfiguration configuration =
        new RedisStandaloneConfiguration(
            System.getenv("NIGHT_IM_REDIS_HOST"),
            Integer.parseInt(System.getenv().getOrDefault("NIGHT_IM_REDIS_PORT", "6379")));
    String password = System.getenv("NIGHT_IM_REDIS_PASSWORD");
    if (password != null && !password.isBlank()) {
      configuration.setPassword(RedisPassword.of(password));
    }
    factory = new LettuceConnectionFactory(configuration);
    factory.afterPropertiesSet();
    redis = new StringRedisTemplate(factory);
    redis.afterPropertiesSet();
    objectMapper = new ObjectMapper();
    store =
        new RedisOfflineMessageStore(
            redis,
            objectMapper,
            new DispatchProperties.Offline(true, TTL_MS, MAX_PER_CONVERSATION, 20));
    tenantId = 900_000L + (System.nanoTime() % 100_000L);
    memberId = 51L;
    deviceId = "it-device-" + System.nanoTime();
  }

  @AfterEach
  void tearDown() {
    if (redis != null) {
      redis.delete(
          List.of(
              OfflineMessageKey.of(tenantId, memberId, deviceId, CONVERSATION_ID),
              OfflineMessageKey.of(tenantId, memberId, deviceId, CONVERSATION_ID + 1)));
    }
    if (factory != null) {
      factory.destroy();
    }
  }

  @Test
  void appendStoresMessagesOrderedBySeqWithTtl() throws Exception {
    store.append(tenantId, memberId, deviceId, message(CONVERSATION_ID, 3L, "third"));
    store.append(tenantId, memberId, deviceId, message(CONVERSATION_ID, 1L, "first"));
    store.append(tenantId, memberId, deviceId, message(CONVERSATION_ID, 2L, "second"));

    List<OfflineMessage> saved = saved(CONVERSATION_ID);
    assertThat(saved).extracting(OfflineMessage::seq).containsExactly(1L, 2L, 3L);
    assertThat(saved).extracting(OfflineMessage::text).containsExactly("first", "second", "third");
    Long ttl =
        redis.getExpire(
            OfflineMessageKey.of(tenantId, memberId, deviceId, CONVERSATION_ID),
            TimeUnit.MILLISECONDS);
    assertThat(ttl).isNotNull().isPositive().isLessThanOrEqualTo(TTL_MS);
  }

  @Test
  void sameSeqOverwritesInsteadOfDuplicating() throws Exception {
    store.append(tenantId, memberId, deviceId, message(CONVERSATION_ID, 5L, "first"));
    store.append(tenantId, memberId, deviceId, message(CONVERSATION_ID, 5L, "second"));

    List<OfflineMessage> saved = saved(CONVERSATION_ID);
    assertThat(saved).hasSize(1);
    assertThat(saved.get(0).text()).isEqualTo("second");
  }

  @Test
  void trimsToNewestMessagesPerConversation() throws Exception {
    for (long seq = 1; seq <= 5; seq++) {
      store.append(tenantId, memberId, deviceId, message(CONVERSATION_ID, seq, "m-" + seq));
    }

    assertThat(saved(CONVERSATION_ID)).extracting(OfflineMessage::seq).containsExactly(3L, 4L, 5L);
  }

  @Test
  void deleteRemovesOnlyAckedSeqsAndDropsEmptyKey() throws Exception {
    for (long seq = 1; seq <= 3; seq++) {
      store.append(tenantId, memberId, deviceId, message(CONVERSATION_ID, seq, "m-" + seq));
    }

    assertThat(store.delete(tenantId, memberId, deviceId, CONVERSATION_ID, List.of(2L)))
        .isEqualTo(1L);
    assertThat(saved(CONVERSATION_ID)).extracting(OfflineMessage::seq).containsExactly(1L, 3L);

    assertThat(store.delete(tenantId, memberId, deviceId, CONVERSATION_ID, List.of(1L, 3L)))
        .isEqualTo(2L);
    assertThat(redis.hasKey(OfflineMessageKey.of(tenantId, memberId, deviceId, CONVERSATION_ID)))
        .isFalse();
  }

  @Test
  void deleteWithoutSeqsIsNoop() {
    assertThat(store.delete(tenantId, memberId, deviceId, CONVERSATION_ID, List.of())).isZero();
  }

  private List<OfflineMessage> saved(long conversationId) throws Exception {
    Set<String> payloads =
        redis
            .opsForZSet()
            .range(OfflineMessageKey.of(tenantId, memberId, deviceId, conversationId), 0, -1);
    assertThat(payloads).isNotNull();
    List<OfflineMessage> messages = new java.util.ArrayList<>(payloads.size());
    for (String payload : payloads) {
      messages.add(objectMapper.readValue(payload, OfflineMessage.class));
    }
    return messages;
  }

  private static OfflineMessage message(long conversationId, long seq, String text) {
    return new OfflineMessage(
        "uuid-1|G|51",
        "uuid-1",
        Long.toString(conversationId),
        "GROUP",
        seq,
        10L,
        "cmid-" + seq,
        "TEXT",
        text,
        "",
        "",
        0L,
        "",
        "",
        100L,
        200L);
  }

  private RedisOfflineMessageStore batchStore() {
    return new RedisOfflineMessageStore(
        redis,
        objectMapper,
        new DispatchProperties.Offline(true, TTL_MS, MAX_PER_CONVERSATION, 20),
        32);
  }

  @Test
  void deviceFailureDoesNotAbortFollowingDevicesOrNextBatch() {
    var batch = batchStore();
    var keys = new java.util.ArrayList<String>();
    var copies = new java.util.ArrayList<OfflineCopy>();
    OfflineMessage body = message(CONVERSATION_ID, 7, "seven");
    for (int i = 0; i < 35; i++) {
      keys.add(OfflineMessageKey.of(tenantId, memberId + i, deviceId, CONVERSATION_ID));
      copies.add(new OfflineCopy(tenantId, memberId + i, deviceId, body));
    }
    try {
      redis.opsForValue().set(keys.get(1), "bad");
      var results = batch.appendBatch(copies);
      assertThat(results).hasSize(35);
      for (int i = 0; i < 35; i++) {
        assertThat(results.get(i))
            .isEqualTo(i == 1 ? OfflineCopy.Result.FAILED : OfflineCopy.Result.SAVED);
        if (i != 1) {
          assertThat(redis.opsForZSet().zCard(keys.get(i))).isEqualTo(1);
          assertThat(redis.getExpire(keys.get(i), TimeUnit.MILLISECONDS))
              .isPositive()
              .isLessThanOrEqualTo(TTL_MS);
        }
      }
      assertThat(batch.delete(tenantId, memberId, deviceId, CONVERSATION_ID, List.of(7L))).isOne();
      assertThat(redis.hasKey(keys.get(0))).isFalse();
      assertThat(redis.opsForZSet().zCard(keys.get(keys.size() - 1))).isOne();
      assertThat(redis.opsForValue().get(keys.get(1))).isEqualTo("bad");
    } finally {
      redis.delete(keys);
    }
  }

  @Test
  void batchedWritesPreserveNewestSeqOverwriteAndTenantIsolation() throws Exception {
    var batch = batchStore();
    String otherKey = OfflineMessageKey.of(tenantId + 1, memberId, deviceId, CONVERSATION_ID);
    try {
      for (long n : List.of(4L, 1L, 2L, 3L, 3L)) {
        var a = message(CONVERSATION_ID, n, n == 3 ? "new" : "original");
        var b = message(CONVERSATION_ID, 9L, "different");
        assertThat(
                batch.appendBatch(
                    List.of(
                        new OfflineCopy(tenantId, memberId, deviceId, a),
                        new OfflineCopy(tenantId + 1, memberId, deviceId, b))))
            .containsExactly(OfflineCopy.Result.SAVED, OfflineCopy.Result.SAVED);
      }
      var replacement = message(CONVERSATION_ID, 3L, "replaced");
      batch.appendBatch(List.of(new OfflineCopy(tenantId, memberId, deviceId, replacement)));
      assertThat(saved(CONVERSATION_ID))
          .extracting(OfflineMessage::seq)
          .containsExactly(2L, 3L, 4L);
      assertThat(saved(CONVERSATION_ID).get(1).text()).isEqualTo("replaced");
      assertThat(redis.opsForZSet().range(otherKey, 0, -1))
          .hasSize(1)
          .first()
          .asString()
          .contains("different");
    } finally {
      redis.delete(otherKey);
    }
  }
}
