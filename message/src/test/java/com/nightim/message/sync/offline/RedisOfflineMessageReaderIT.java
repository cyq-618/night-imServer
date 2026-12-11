package com.nightim.message.sync.offline;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.offline.OfflineMessageKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 真实 Redis 的离线缓存读取用例。默认不执行；设置 NIGHT_IM_REDIS_HOST 后手动跑： NIGHT_IM_REDIS_HOST=... .\mvnw.cmd -pl
 * message -am test "-Dtest=RedisOfflineMessageReaderIT" "-Dsurefire.failIfNoSpecifiedTests=false"
 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class RedisOfflineMessageReaderIT {

  private final ObjectMapper objectMapper = new ObjectMapper();

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redisTemplate;
  private RedisOfflineMessageReader reader;

  private long tenantId;
  private long memberId;
  private String deviceId;
  private long conversationId;
  private String key;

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
    redisTemplate = new StringRedisTemplate(factory);
    redisTemplate.afterPropertiesSet();
    reader = new RedisOfflineMessageReader(redisTemplate, objectMapper);

    tenantId = 950_000L + (System.nanoTime() % 100_000L);
    memberId = 940_000L + (System.nanoTime() % 100_000L);
    deviceId = "it-device-" + System.nanoTime();
    conversationId = 930_000L + (System.nanoTime() % 100_000L);
    key = OfflineMessageKey.of(tenantId, memberId, deviceId, conversationId);
  }

  @AfterEach
  void tearDown() {
    if (redisTemplate != null) {
      redisTemplate.delete(key);
    }
    if (factory != null) {
      factory.destroy();
    }
  }

  @Test
  void readsAfterCursorInSeqOrderWithLimit() throws Exception {
    add(1L, "m-1");
    add(2L, "m-2");
    add(3L, "m-3");

    assertThat(reader.read(tenantId, memberId, deviceId, conversationId, 1L, 2))
        .extracting(OfflineMessage::seq)
        .containsExactly(2L, 3L);
    assertThat(reader.read(tenantId, memberId, deviceId, conversationId, 3L, 10)).isEmpty();
  }

  @Test
  void skipsMalformedEntriesAndKeepsReading() throws Exception {
    add(2L, "m-2");
    redisTemplate.opsForZSet().add(key, "not-json", 3D);
    add(4L, "m-4");

    assertThat(reader.read(tenantId, memberId, deviceId, conversationId, 0L, 10))
        .extracting(OfflineMessage::messageId)
        .containsExactly("m-2", "m-4");
  }

  @Test
  void returnsEmptyWhenDeviceHasNoCachedMessages() {
    assertThat(reader.read(tenantId, memberId, deviceId, conversationId, 0L, 10)).isEmpty();
  }

  private void add(long seq, String messageId) throws JsonProcessingException {
    OfflineMessage message =
        new OfflineMessage(
            "copy-" + seq,
            messageId,
            String.valueOf(conversationId),
            "SINGLE",
            seq,
            memberId,
            "cmid-" + seq,
            "TEXT",
            "offline-" + seq,
            "",
            "",
            0L,
            "",
            "",
            1000L,
            2000L);
    redisTemplate.opsForZSet().add(key, objectMapper.writeValueAsString(message), seq);
  }
}
