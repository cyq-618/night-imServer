package com.nightim.connect.presence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.nightim.common.presence.PresenceKey;
import com.nightim.connect.metrics.PresenceMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;

/** Presence 写入模式、Lua 返回码映射与指标记录的单元测试；不依赖真实 Redis。 */
class RedisPresenceStoreTest {

  private static final long TENANT_ID = 1L;
  private static final long MEMBER_ID = 2L;
  private static final String DEVICE_ID = "phone";
  private static final String CONNECTION_ID = "conn-a";

  @Test
  void v1RegisterKeepsLegacyKeyAndArgs() {
    RecordingTemplate redis = new RecordingTemplate();
    redis.result = 1L;
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    RedisPresenceStore store = store(redis, PresenceWriteMode.V1, 64, registry, Runnable::run);

    store.register(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(redis.lastKeys).containsExactly(PresenceKey.of(TENANT_ID, MEMBER_ID, DEVICE_ID));
    assertThat(redis.lastScript.getScriptAsString()).contains("PEXPIRE");
    assertThat(counter(registry, "register", "applied")).isEqualTo(1.0);
  }

  @Test
  void v2RegisterUsesMemberKeyAndPassesHardLimit() {
    RecordingTemplate redis = new RecordingTemplate();
    redis.result = 0L;
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    RedisPresenceStore store = store(redis, PresenceWriteMode.V2, 64, registry, Runnable::run);

    store.register(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(redis.lastKeys).containsExactly(PresenceKey.memberKeyV2(TENANT_ID, MEMBER_ID));
    assertThat(redis.lastArgs)
        .containsExactly(
            DEVICE_ID,
            "connect-test",
            CONNECTION_ID,
            redis.lastArgs[3],
            redis.lastArgs[4],
            "5000",
            "64");
    assertThat(redis.lastScript.getScriptAsString()).contains("cjson");
    assertThat(counter(registry, "register", "applied")).isEqualTo(1.0);
  }

  @Test
  void dualV1UsesV1AsAuthorityThenV2MirrorKeys() {
    RecordingTemplate redis = new RecordingTemplate();
    redis.result = 0L;
    RedisPresenceStore store =
        store(redis, PresenceWriteMode.DUAL_V1, 64, new SimpleMeterRegistry(), Runnable::run);

    store.register(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(redis.lastKeys)
        .containsExactly(
            PresenceKey.of(TENANT_ID, MEMBER_ID, DEVICE_ID),
            PresenceKey.memberKeyV2(TENANT_ID, MEMBER_ID));
  }

  @Test
  void dualV2UsesV2AsAuthorityThenV1MirrorKeys() {
    RecordingTemplate redis = new RecordingTemplate();
    redis.result = 0L;
    RedisPresenceStore store =
        store(redis, PresenceWriteMode.DUAL_V2, 64, new SimpleMeterRegistry(), Runnable::run);

    store.renew(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(redis.lastKeys)
        .containsExactly(
            PresenceKey.memberKeyV2(TENANT_ID, MEMBER_ID),
            PresenceKey.of(TENANT_ID, MEMBER_ID, DEVICE_ID));
    assertThat(redis.lastArgs).hasSize(7);
  }

  @Test
  void mapsScriptResultCodesToMetricsAndLogs() {
    RecordingTemplate redis = new RecordingTemplate();
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    RedisPresenceStore store = store(redis, PresenceWriteMode.V2, 64, registry, Runnable::run);

    redis.result = 1L;
    store.renew(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);
    redis.result = 2L;
    store.register(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);
    redis.result = 5L;
    store.remove(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);
    redis.result = 9L;
    store.register(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);
    redis.result = 10L;
    store.renew(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(counter(registry, "renew", "stale_task")).isEqualTo(1.0);
    assertThat(counter(registry, "register", "at_capacity")).isEqualTo(1.0);
    assertThat(counter(registry, "remove", "owner_mismatch")).isEqualTo(1.0);
    assertThat(counter(registry, "register", "mirror_failed")).isEqualTo(1.0);
    assertThat(counter(registry, "renew", "backfilled")).isEqualTo(1.0);
  }

  @Test
  void registerTouchesRegistryOnlyWhenAuthorityApplied() {
    RecordingTemplate rejected = new RecordingTemplate();
    rejected.result = 2L;
    RedisPresenceStore rejectedStore =
        store(rejected, PresenceWriteMode.V2, 64, new SimpleMeterRegistry(), Runnable::run);

    rejectedStore.register(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(rejected.zSetTouched).isFalse();

    RecordingTemplate applied = new RecordingTemplate();
    applied.result = 0L;
    RedisPresenceStore appliedStore =
        store(applied, PresenceWriteMode.V2, 64, new SimpleMeterRegistry(), Runnable::run);

    appliedStore.register(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(applied.zSetTouched).isTrue();
    verify(applied.zSetOperations)
        .add(
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.eq(DEVICE_ID),
            org.mockito.ArgumentMatchers.anyDouble());
  }

  @Test
  void rejectedQueueAndRedisExceptionsAreCountedWithoutThrowing() {
    RecordingTemplate failing = new RecordingTemplate();
    failing.failure = new IllegalStateException("redis down");
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    RedisPresenceStore store = store(failing, PresenceWriteMode.V2, 64, registry, Runnable::run);

    store.renew(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(counter(registry, "renew", "error")).isEqualTo(1.0);

    SimpleMeterRegistry rejectingRegistry = new SimpleMeterRegistry();
    Executor rejecting =
        command -> {
          throw new RejectedExecutionException("queue full");
        };
    RedisPresenceStore rejectingStore =
        store(failing, PresenceWriteMode.V2, 64, rejectingRegistry, rejecting);

    rejectingStore.remove(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(counter(rejectingRegistry, "remove", "queue_rejected")).isEqualTo(1.0);
  }

  @Test
  void unknownResultCodeIsCountedAsError() {
    RecordingTemplate redis = new RecordingTemplate();
    redis.result = 999L;
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    RedisPresenceStore store = store(redis, PresenceWriteMode.V2, 64, registry, Runnable::run);

    store.register(TENANT_ID, MEMBER_ID, DEVICE_ID, CONNECTION_ID);

    assertThat(counter(registry, "register", "error")).isEqualTo(1.0);
  }

  private static RedisPresenceStore store(
      StringRedisTemplate redis,
      PresenceWriteMode mode,
      int hardLimit,
      SimpleMeterRegistry registry,
      Executor executor) {
    return new RedisPresenceStore(
        redis,
        "connect-test",
        5_000L,
        60_000L,
        2,
        mode,
        hardLimit,
        executor,
        new PresenceMetrics(registry));
  }

  private static double counter(SimpleMeterRegistry registry, String op, String result) {
    var counter =
        registry
            .find("nightim.connect.presence.results")
            .tags("op", op, "result", result)
            .counter();
    return counter == null ? 0.0 : counter.count();
  }

  /** 记录最后一次脚本调用并返回预设结果的模板替身。 */
  private static final class RecordingTemplate extends StringRedisTemplate {

    private Long result = 0L;
    private RuntimeException failure;
    private RedisScript<?> lastScript;
    private List<String> lastKeys;
    private Object[] lastArgs;
    private boolean zSetTouched;

    @SuppressWarnings("unchecked")
    private final ZSetOperations<String, String> zSetOperations = mock(ZSetOperations.class);

    @Override
    @SuppressWarnings("unchecked")
    public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
      this.lastScript = script;
      this.lastKeys = List.copyOf(keys);
      this.lastArgs = args == null ? new Object[0] : args.clone();
      if (failure != null) {
        throw failure;
      }
      return (T) result;
    }

    @Override
    public ZSetOperations<String, String> opsForZSet() {
      zSetTouched = true;
      return zSetOperations;
    }
  }
}
