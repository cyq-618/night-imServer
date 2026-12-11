package com.nightim.connect.presence;

import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Presence 的 Redis 实现。
 *
 * <p>单设备 Key 保存当前 owner 的 node/connection/expire_at；注册是新 owner 覆盖旧 owner， 续期与删除都用 Lua 先比较
 * connection_id，旧连接无法误删或续期新连接的路由。 所有写操作进单线程有界队列，既避免阻塞 EventLoop，也保证同一连接"注册→清理"不会乱序。
 */
public class RedisPresenceStore implements PresenceStore {

  private static final Logger log = LoggerFactory.getLogger(RedisPresenceStore.class);

  private static final DefaultRedisScript<Long> REGISTER =
      script(
          """
            redis.call('HSET', KEYS[1],
                'node_id', ARGV[1],
                'connection_id', ARGV[2],
                'expire_at', ARGV[3])
            redis.call('PEXPIRE', KEYS[1], ARGV[4])
            return 1
            """);

  private static final DefaultRedisScript<Long> RENEW =
      script(
          """
            if redis.call('HGET', KEYS[1], 'connection_id') ~= ARGV[1] then
                return 0
            end
            redis.call('HSET', KEYS[1], 'expire_at', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], ARGV[3])
            return 1
            """);

  private static final DefaultRedisScript<Long> REMOVE =
      script(
          """
            if redis.call('HGET', KEYS[1], 'connection_id') ~= ARGV[1] then
                return 0
            end
            return redis.call('DEL', KEYS[1])
            """);

  private final StringRedisTemplate redis;
  private final String nodeId;
  private final long ttlMs;
  private final long deviceTtlMs;
  private final int maxDevices;
  private final Executor executor;

  /** 创建 Presence 存储；写任务交给外部受管单线程池，存储本身不负责关闭线程池。 */
  public RedisPresenceStore(
      StringRedisTemplate redis,
      String nodeId,
      long ttlMs,
      long deviceTtlMs,
      int maxDevices,
      Executor executor) {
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
    this.executor = executor;
  }

  /** 异步写入 Presence 路由并更新设备注册表；Redis 异常只告警，不阻断连接。 */
  @Override
  public void register(long tenantId, long memberId, String deviceId, String connectionId) {
    long expireAt = System.currentTimeMillis() + ttlMs;
    submit(
        "register",
        tenantId,
        memberId,
        deviceId,
        connectionId,
        () -> {
          redis.execute(
              REGISTER,
              List.of(PresenceKey.of(tenantId, memberId, deviceId)),
              nodeId,
              connectionId,
              Long.toString(expireAt),
              Long.toString(ttlMs));
          // 设备注册表与 Presence 跨 slot，不能合并成一个 Lua；失败不影响在线路由。
          try {
            touchDeviceRegistry(tenantId, memberId, deviceId);
          } catch (RuntimeException e) {
            log.warn(
                "Device registry update failed: tenantId={}, memberId={}, deviceId={}, error={}",
                tenantId,
                memberId,
                deviceId,
                e.toString());
          }
        });
  }

  /** 仅当 connection_id 匹配时续期 TTL，旧连接无法续期新连接的路由。 */
  @Override
  public void renew(long tenantId, long memberId, String deviceId, String connectionId) {
    long expireAt = System.currentTimeMillis() + ttlMs;
    submit(
        "renew",
        tenantId,
        memberId,
        deviceId,
        connectionId,
        () ->
            redis.execute(
                RENEW,
                List.of(PresenceKey.of(tenantId, memberId, deviceId)),
                connectionId,
                Long.toString(expireAt),
                Long.toString(ttlMs)));
  }

  /** 记录成员最近认证过的设备，供 Dispatch 为离线设备补建离线副本。 只保留最近 {@code maxDevices} 台，避免设备表随换机无限增长。 */
  private void touchDeviceRegistry(long tenantId, long memberId, String deviceId) {
    String key = DeviceRegistryKey.of(tenantId, memberId);
    redis.opsForZSet().add(key, deviceId, System.currentTimeMillis());
    redis.opsForZSet().removeRange(key, 0, -(maxDevices + 1));
    redis.expire(key, deviceTtlMs, TimeUnit.MILLISECONDS);
  }

  /** 仅当连接仍是当前 owner 时删除路由，避免旧连接误删新连接。 */
  @Override
  public void remove(long tenantId, long memberId, String deviceId, String connectionId) {
    submit(
        "remove",
        tenantId,
        memberId,
        deviceId,
        connectionId,
        () ->
            redis.execute(
                REMOVE, List.of(PresenceKey.of(tenantId, memberId, deviceId)), connectionId));
  }

  /** 同步读取设备在线路由；供 Dispatch/运维查询，禁止在 EventLoop 调用。 */
  @Override
  public Optional<PresenceRoute> find(long tenantId, long memberId, String deviceId) {
    Map<Object, Object> values =
        redis.opsForHash().entries(PresenceKey.of(tenantId, memberId, deviceId));
    if (values.isEmpty()) {
      return Optional.empty();
    }
    Object node = values.get(PresenceKey.FIELD_NODE_ID);
    Object connection = values.get(PresenceKey.FIELD_CONNECTION_ID);
    if (node == null || connection == null) {
      return Optional.empty();
    }
    return Optional.of(
        new PresenceRoute(
            tenantId,
            memberId,
            deviceId,
            node.toString(),
            connection.toString(),
            parseLong(values.get(PresenceKey.FIELD_EXPIRE_AT))));
  }

  /** 等待此前提交的 Presence 写操作全部执行完；仅供集成测试与优雅停机校验使用。 */
  boolean awaitIdle(long timeoutMs) throws InterruptedException {
    CountDownLatch latch = new CountDownLatch(1);
    executor.execute(latch::countDown);
    return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
  }

  /** 把写任务丢进外部受管单线程池；队列满或停机后拒绝，只记日志不抛出。 */
  private void submit(
      String operation,
      long tenantId,
      long memberId,
      String deviceId,
      String connectionId,
      Runnable task) {
    try {
      executor.execute(
          () -> {
            try {
              task.run();
            } catch (RuntimeException e) {
              // Redis 故障只影响在线路由；连接与消息持久化链路不应因此中断。
              log.warn(
                  "Presence {} failed: tenantId={}, memberId={}, deviceId={}, connectionId={}, error={}",
                  operation,
                  tenantId,
                  memberId,
                  deviceId,
                  connectionId,
                  e.toString());
            }
          });
    } catch (RejectedExecutionException e) {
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

  /** 构建返回 Long 的 Redis Lua 脚本对象。 */
  private static DefaultRedisScript<Long> script(String source) {
    DefaultRedisScript<Long> script = new DefaultRedisScript<>();
    script.setScriptText(source);
    script.setResultType(Long.class);
    return script;
  }
}
