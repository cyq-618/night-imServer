package com.nightim.connect.presence;

import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.common.presence.PresenceCodecV2;
import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.presence.PresenceValueV2;
import com.nightim.connect.metrics.PresenceMetrics;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Presence 的 Redis 实现。
 *
 * <p>V1 为单设备 Key（每台设备一个小 Hash），V2 为成员级 Hash（Field 为完整 deviceId，Value 为设备 JSON）。两种 DUAL 模式在
 * standalone 下把两个 Key 放进同一段 Lua 原子执行，并指定权威版本。注册、续期、删除都由 Lua 在同一次执行内完成「读旧值 → 校验持有者/有效期 →
 * 写入」，旧连接无法误删或续期新连接的路由。所有写操作进单线程有界队列，既避免阻塞 EventLoop，也保证同一连接 「注册 → 清理」不会乱序。
 */
public class RedisPresenceStore implements PresenceStore {

  private static final Logger log = LoggerFactory.getLogger(RedisPresenceStore.class);

  /** 写操作类型。 */
  private enum Operation {
    REGISTER,
    RENEW,
    REMOVE
  }

  private static final DefaultRedisScript<Long> V1_REGISTER =
      inline(
          """
            redis.call('HSET', KEYS[1],
                'node_id', ARGV[1],
                'connection_id', ARGV[2],
                'expire_at', ARGV[3])
            redis.call('PEXPIRE', KEYS[1], ARGV[4])
            return 1
            """);

  private static final DefaultRedisScript<Long> V1_RENEW =
      inline(
          """
            if redis.call('HGET', KEYS[1], 'connection_id') ~= ARGV[1] then
                return 0
            end
            redis.call('HSET', KEYS[1], 'expire_at', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], ARGV[3])
            return 1
            """);

  private static final DefaultRedisScript<Long> V1_REMOVE =
      inline(
          """
            if redis.call('HGET', KEYS[1], 'connection_id') ~= ARGV[1] then
                return 0
            end
            return redis.call('DEL', KEYS[1])
            """);

  private static final DefaultRedisScript<Long> V2_REGISTER =
      resource("redis/presence_v2_register.lua");
  private static final DefaultRedisScript<Long> V2_RENEW = resource("redis/presence_v2_renew.lua");
  private static final DefaultRedisScript<Long> V2_REMOVE =
      resource("redis/presence_v2_remove.lua");
  private static final DefaultRedisScript<Long> DUAL_V1_REGISTER =
      resource("redis/presence_dual_v1_register.lua");
  private static final DefaultRedisScript<Long> DUAL_V1_RENEW =
      resource("redis/presence_dual_v1_renew.lua");
  private static final DefaultRedisScript<Long> DUAL_V1_REMOVE =
      resource("redis/presence_dual_v1_remove.lua");
  private static final DefaultRedisScript<Long> DUAL_V2_REGISTER =
      resource("redis/presence_dual_v2_register.lua");
  private static final DefaultRedisScript<Long> DUAL_V2_RENEW =
      resource("redis/presence_dual_v2_renew.lua");
  private static final DefaultRedisScript<Long> DUAL_V2_REMOVE =
      resource("redis/presence_dual_v2_remove.lua");

  private final StringRedisTemplate redis;
  private final String nodeId;
  private final long ttlMs;
  private final long deviceTtlMs;
  private final int maxDevices;
  private final PresenceWriteMode writeMode;
  private final int fieldHardLimit;
  private final Executor executor;
  private final PresenceMetrics metrics;

  /** 创建默认 V1 模式、物理上限 64 的 Presence 存储；写任务交给外部受管单线程池，存储本身不负责关闭线程池。 */
  public RedisPresenceStore(
      StringRedisTemplate redis,
      String nodeId,
      long ttlMs,
      long deviceTtlMs,
      int maxDevices,
      Executor executor) {
    this(
        redis,
        nodeId,
        ttlMs,
        deviceTtlMs,
        maxDevices,
        PresenceWriteMode.V1,
        64,
        executor,
        PresenceMetrics.noop());
  }

  /** 创建带写入模式、物理保护上限与指标记录的 Presence 存储。 */
  public RedisPresenceStore(
      StringRedisTemplate redis,
      String nodeId,
      long ttlMs,
      long deviceTtlMs,
      int maxDevices,
      PresenceWriteMode writeMode,
      int fieldHardLimit,
      Executor executor,
      PresenceMetrics metrics) {
    if (nodeId == null || nodeId.isBlank()) {
      throw new IllegalArgumentException("nightim.connect.node-id must not be blank");
    }
    if (ttlMs <= 0) {
      throw new IllegalArgumentException("nightim.connect.presence.ttl-ms must be positive");
    }
    if (executor == null) {
      throw new IllegalArgumentException("presence executor must not be null");
    }
    this.redis = redis;
    this.nodeId = nodeId;
    this.ttlMs = ttlMs;
    this.deviceTtlMs = deviceTtlMs;
    this.maxDevices = maxDevices;
    this.writeMode = writeMode == null ? PresenceWriteMode.V1 : writeMode;
    this.fieldHardLimit = fieldHardLimit > 0 ? fieldHardLimit : 64;
    this.executor = executor;
    this.metrics = metrics == null ? PresenceMetrics.noop() : metrics;
  }

  /** 异步写入 Presence 路由并更新设备注册表；Redis 异常只告警，不阻断连接。 */
  @Override
  public void register(long tenantId, long memberId, String deviceId, String connectionId) {
    long eventMs = System.currentTimeMillis();
    submit(
        "register",
        tenantId,
        memberId,
        deviceId,
        connectionId,
        () -> {
          PresenceWriteResult result =
              runWrite(
                  Operation.REGISTER,
                  tenantId,
                  memberId,
                  deviceId,
                  connectionId,
                  eventMs,
                  System.currentTimeMillis());
          recordResult("register", result, tenantId, memberId, deviceId, connectionId);
          if (authorityApplied(result)) {
            touchDeviceRegistrySafely(tenantId, memberId, deviceId);
          }
        });
  }

  /** 仅当连接仍是当前持有者时续期路由；V2 额外校验旧值有效期与单调性，旧连接无法续期新连接的路由。 */
  @Override
  public void renew(long tenantId, long memberId, String deviceId, String connectionId) {
    long eventMs = System.currentTimeMillis();
    submit(
        "renew",
        tenantId,
        memberId,
        deviceId,
        connectionId,
        () -> {
          PresenceWriteResult result =
              runWrite(
                  Operation.RENEW,
                  tenantId,
                  memberId,
                  deviceId,
                  connectionId,
                  eventMs,
                  System.currentTimeMillis());
          recordResult("renew", result, tenantId, memberId, deviceId, connectionId);
        });
  }

  /** 仅当连接仍是当前持有者时删除路由，避免旧连接误删新连接。 */
  @Override
  public void remove(long tenantId, long memberId, String deviceId, String connectionId) {
    long eventMs = System.currentTimeMillis();
    submit(
        "remove",
        tenantId,
        memberId,
        deviceId,
        connectionId,
        () -> {
          PresenceWriteResult result =
              runWrite(
                  Operation.REMOVE,
                  tenantId,
                  memberId,
                  deviceId,
                  connectionId,
                  eventMs,
                  System.currentTimeMillis());
          recordResult("remove", result, tenantId, memberId, deviceId, connectionId);
        });
  }

  /** 同步读取设备在线路由；供 Dispatch/运维查询，禁止在 EventLoop 调用。 */
  @Override
  public Optional<PresenceRoute> find(long tenantId, long memberId, String deviceId) {
    if (writeMode == PresenceWriteMode.V2 || writeMode == PresenceWriteMode.DUAL_V2) {
      return findV2(tenantId, memberId, deviceId);
    }
    return findV1(tenantId, memberId, deviceId);
  }

  /** V2 同步读取：HGET 指定设备 Field，解码后按 expire_at 判断是否在线。 */
  private Optional<PresenceRoute> findV2(long tenantId, long memberId, String deviceId) {
    long nowMs = System.currentTimeMillis();
    Object raw = redis.opsForHash().get(PresenceKey.memberKeyV2(tenantId, memberId), deviceId);
    if (raw == null) {
      metrics.result("find", "missing");
      return Optional.empty();
    }
    Optional<PresenceValueV2> decoded = PresenceCodecV2.decode(raw.toString());
    if (decoded.isEmpty()) {
      metrics.result("find", "corrupt");
      return Optional.empty();
    }
    PresenceValueV2 value = decoded.get();
    if (value.expireAt() <= nowMs) {
      metrics.result("find", "expired");
      return Optional.empty();
    }
    metrics.result("find", "found");
    return Optional.of(
        new PresenceRoute(
            tenantId, memberId, deviceId, value.nodeId(), value.connectionId(), value.expireAt()));
  }

  /** V1 同步读取：沿用旧单设备 Hash 契约，过期由 Key TTL 兜底。 */
  private Optional<PresenceRoute> findV1(long tenantId, long memberId, String deviceId) {
    Map<Object, Object> values =
        redis.opsForHash().entries(PresenceKey.of(tenantId, memberId, deviceId));
    if (values.isEmpty()) {
      metrics.result("find", "missing");
      return Optional.empty();
    }
    Object node = values.get(PresenceKey.FIELD_NODE_ID);
    Object connection = values.get(PresenceKey.FIELD_CONNECTION_ID);
    if (node == null || connection == null) {
      metrics.result("find", "corrupt");
      return Optional.empty();
    }
    metrics.result("find", "found");
    return Optional.of(
        new PresenceRoute(
            tenantId,
            memberId,
            deviceId,
            node.toString(),
            connection.toString(),
            parseLong(values.get(PresenceKey.FIELD_EXPIRE_AT))));
  }

  /** 按写入模式执行一次 Lua 写操作并映射结果码。 */
  private PresenceWriteResult runWrite(
      Operation operation,
      long tenantId,
      long memberId,
      String deviceId,
      String connectionId,
      long eventMs,
      long nowMs) {
    if (writeMode == PresenceWriteMode.V1) {
      return runV1(operation, tenantId, memberId, deviceId, connectionId, eventMs);
    }
    DefaultRedisScript<Long> script = scriptFor(writeMode, operation);
    List<String> keys = keysFor(writeMode, tenantId, memberId, deviceId);
    Long code;
    if (operation == Operation.REMOVE) {
      code = redis.execute(script, keys, deviceId, nodeId, connectionId);
    } else {
      code =
          redis.execute(
              script,
              keys,
              deviceId,
              nodeId,
              connectionId,
              Long.toString(eventMs),
              Long.toString(nowMs),
              Long.toString(ttlMs),
              Integer.toString(fieldHardLimit));
    }
    if (code == null) {
      throw new IllegalStateException("Presence " + operation + " script returned null");
    }
    return PresenceWriteResult.fromCode(code);
  }

  /** 执行 V1 旧脚本，保持迁移前的读写格式与参数。 */
  private PresenceWriteResult runV1(
      Operation operation,
      long tenantId,
      long memberId,
      String deviceId,
      String connectionId,
      long eventMs) {
    long expireAt = eventMs + ttlMs;
    String key = PresenceKey.of(tenantId, memberId, deviceId);
    Long code =
        switch (operation) {
          case REGISTER ->
              redis.execute(
                  V1_REGISTER,
                  List.of(key),
                  nodeId,
                  connectionId,
                  Long.toString(expireAt),
                  Long.toString(ttlMs));
          case RENEW ->
              redis.execute(
                  V1_RENEW,
                  List.of(key),
                  connectionId,
                  Long.toString(expireAt),
                  Long.toString(ttlMs));
          case REMOVE -> redis.execute(V1_REMOVE, List.of(key), connectionId);
        };
    if (operation == Operation.REGISTER) {
      return PresenceWriteResult.APPLIED;
    }
    return code != null && code == 1L
        ? PresenceWriteResult.APPLIED
        : PresenceWriteResult.OWNER_MISMATCH;
  }

  /** 按模式与操作取脚本；V1 不走此方法。 */
  private static DefaultRedisScript<Long> scriptFor(PresenceWriteMode mode, Operation operation) {
    return switch (mode) {
      case V1 -> throw new IllegalArgumentException("V1 uses inline scripts");
      case V2 ->
          switch (operation) {
            case REGISTER -> V2_REGISTER;
            case RENEW -> V2_RENEW;
            case REMOVE -> V2_REMOVE;
          };
      case DUAL_V1 ->
          switch (operation) {
            case REGISTER -> DUAL_V1_REGISTER;
            case RENEW -> DUAL_V1_RENEW;
            case REMOVE -> DUAL_V1_REMOVE;
          };
      case DUAL_V2 ->
          switch (operation) {
            case REGISTER -> DUAL_V2_REGISTER;
            case RENEW -> DUAL_V2_RENEW;
            case REMOVE -> DUAL_V2_REMOVE;
          };
    };
  }

  /** 按模式组装 Lua KEYS：DUAL 模式下 [权威 Key, 镜像 Key]。 */
  private static List<String> keysFor(
      PresenceWriteMode mode, long tenantId, long memberId, String deviceId) {
    String v1 = PresenceKey.of(tenantId, memberId, deviceId);
    String v2 = PresenceKey.memberKeyV2(tenantId, memberId);
    return switch (mode) {
      case V1 -> List.of(v1);
      case V2 -> List.of(v2);
      case DUAL_V1 -> List.of(v1, v2);
      case DUAL_V2 -> List.of(v2, v1);
    };
  }

  /** 判断权威路径是否已成功应用；用于决定是否更新历史设备注册表。 */
  private static boolean authorityApplied(PresenceWriteResult result) {
    return result == PresenceWriteResult.APPLIED
        || result == PresenceWriteResult.BACKFILLED
        || result == PresenceWriteResult.MIRROR_FAILED;
  }

  /** 按结果记录指标并对异常结果输出告警；不改变任何执行语义。 */
  private void recordResult(
      String operation,
      PresenceWriteResult result,
      long tenantId,
      long memberId,
      String deviceId,
      String connectionId) {
    metrics.result(operation, result.tag());
    switch (result) {
      case APPLIED, BACKFILLED ->
          log.debug(
              "Presence {} result: tenantId={}, memberId={}, deviceId={}, connectionId={}, result={}",
              operation,
              tenantId,
              memberId,
              deviceId,
              connectionId,
              result.tag());
      case OWNER_MISMATCH, EXPIRED, MISSING, NOT_NEWER, STALE_TASK ->
          log.debug(
              "Presence {} skipped: tenantId={}, memberId={}, deviceId={}, connectionId={}, result={}",
              operation,
              tenantId,
              memberId,
              deviceId,
              connectionId,
              result.tag());
      case AT_CAPACITY ->
          log.warn(
              "Presence V2 field hard limit reached, new device rejected: tenantId={}, memberId={}, deviceId={}, hardLimit={}, mode={}",
              tenantId,
              memberId,
              deviceId,
              fieldHardLimit,
              writeMode);
      case MIRROR_FAILED ->
          log.warn(
              "Presence dual-write mirror failed: tenantId={}, memberId={}, deviceId={}, connectionId={}, op={}, mode={}",
              tenantId,
              memberId,
              deviceId,
              connectionId,
              operation,
              writeMode);
      case CORRUPT, WRONG_TYPE, INVALID_ARGUMENT ->
          log.warn(
              "Presence {} abnormal result: tenantId={}, memberId={}, deviceId={}, connectionId={}, result={}",
              operation,
              tenantId,
              memberId,
              deviceId,
              connectionId,
              result.tag());
    }
  }

  /** 更新历史设备注册表；失败只告警，不影响在线路由。 */
  private void touchDeviceRegistrySafely(long tenantId, long memberId, String deviceId) {
    try {
      String key = DeviceRegistryKey.of(tenantId, memberId);
      redis.opsForZSet().add(key, deviceId, System.currentTimeMillis());
      redis.opsForZSet().removeRange(key, 0, -(maxDevices + 1));
      redis.expire(key, deviceTtlMs, TimeUnit.MILLISECONDS);
    } catch (RuntimeException e) {
      log.warn(
          "Device registry update failed: tenantId={}, memberId={}, deviceId={}, error={}",
          tenantId,
          memberId,
          deviceId,
          e.toString());
    }
  }

  /** 等待此前提交的 Presence 写操作全部执行完；仅供集成测试与优雅停机校验使用。 */
  boolean awaitIdle(long timeoutMs) throws InterruptedException {
    CountDownLatch latch = new CountDownLatch(1);
    executor.execute(latch::countDown);
    return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
  }

  /** 把写任务丢进外部受管单线程池；队列满或停机后拒绝，只记日志与指标不抛出。 */
  private void submit(
      String operation,
      long tenantId,
      long memberId,
      String deviceId,
      String connectionId,
      Runnable task) {
    long enqueuedAt = System.nanoTime();
    try {
      executor.execute(
          () -> {
            metrics.queueWait(System.nanoTime() - enqueuedAt);
            long startedAt = System.nanoTime();
            try {
              task.run();
            } catch (RuntimeException e) {
              metrics.result(operation, "error");
              // Redis 故障只影响在线路由；连接与消息持久化链路不应因此中断。
              log.warn(
                  "Presence {} failed: tenantId={}, memberId={}, deviceId={}, connectionId={}, error={}",
                  operation,
                  tenantId,
                  memberId,
                  deviceId,
                  connectionId,
                  e.toString());
            } finally {
              metrics.operation(operation, System.nanoTime() - startedAt);
            }
          });
    } catch (RejectedExecutionException e) {
      metrics.result(operation, "queue_rejected");
      log.warn(
          "Presence {} rejected, queue full or executor stopped: tenantId={}, memberId={}, deviceId={}, connectionId={}",
          operation,
          tenantId,
          memberId,
          deviceId,
          connectionId);
    }
  }

  /** 把字符串解析为 long，缺失或非法时返回 0。 */
  private static long parseLong(Object value) {
    if (value == null) {
      return 0L;
    }
    try {
      return Long.parseLong(value.toString());
    } catch (NumberFormatException e) {
      return 0L;
    }
  }

  /** 构建返回 Long 的内联 Redis Lua 脚本对象。 */
  private static DefaultRedisScript<Long> inline(String source) {
    DefaultRedisScript<Long> script = new DefaultRedisScript<>();
    script.setScriptText(source);
    script.setResultType(Long.class);
    return script;
  }

  /** 从类路径加载返回 Long 的 Redis Lua 脚本对象。 */
  private static DefaultRedisScript<Long> resource(String path) {
    DefaultRedisScript<Long> script = new DefaultRedisScript<>();
    script.setLocation(new ClassPathResource(path));
    script.setResultType(Long.class);
    return script;
  }
}
