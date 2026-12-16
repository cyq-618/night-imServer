package com.nightim.dispatch.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Dispatch Presence 读取路径指标。
 *
 * <p>按操作维度（普通消息 message / 撤回 recall）、读取路径（v1_scan / v2_single / v2_batch /
 * shadow）记录查询批次、成员数、返回数量、耗时、异常、过期、损坏、截断、无路由、离线写与 PushBatch 耗时。标签只使用有限枚举，不包含租户、成员、设备或消息 ID。 操作维度通过
 * {@link #withOp(String)} 在当前线程作用域内设置，避免改动既有查询接口签名。
 */
public class PresenceReadMetrics {

  private static final PresenceReadMetrics NOOP = new PresenceReadMetrics(null);
  private static final String DEFAULT_OP = "unspecified";
  private static final Scope NOOP_SCOPE = new Scope(null, null, false);

  private final MeterRegistry registry;
  private final ThreadLocal<String> op = ThreadLocal.withInitial(() -> DEFAULT_OP);
  private final Map<String, Counter> counters = new ConcurrentHashMap<>();
  private final Map<String, Timer> timers = new ConcurrentHashMap<>();
  private final Map<String, DistributionSummary> summaries = new ConcurrentHashMap<>();

  /** 创建指标记录器；registry 为 null 时所有方法为空操作。 */
  public PresenceReadMetrics(MeterRegistry registry) {
    this(registry, true);
  }

  /** 创建带开关的指标记录器；metricsEnabled=false 时不注册/不记录新读取指标。 */
  public PresenceReadMetrics(MeterRegistry registry, boolean metricsEnabled) {
    this.registry = metricsEnabled ? registry : null;
  }

  /** 返回空操作实例。 */
  public static PresenceReadMetrics noop() {
    return NOOP;
  }

  /** 返回当前线程的操作维度标签。 */
  public String currentOp() {
    return registry == null ? DEFAULT_OP : op.get();
  }

  /** 在当前线程作用域内设置操作维度标签，退出时恢复原值。 */
  public Scope withOp(String value) {
    if (registry == null) {
      return NOOP_SCOPE;
    }
    String previous = op.get();
    op.set(value == null || value.isBlank() ? DEFAULT_OP : value);
    return new Scope(op, previous, true);
  }

  /** 记录一组 V2/legacy 路由查询结果。 */
  public void routeLookup(
      String path,
      int members,
      int returned,
      int expired,
      int corrupt,
      int truncated,
      int partialMembers,
      int failedMembers,
      long durationNanos) {
    if (registry == null) {
      return;
    }
    String current = currentOp();
    counter("nightim.dispatch.presence.route.lookups", current, path, null).increment();
    increment(counter("nightim.dispatch.presence.route.members", current, path, null), members);
    increment(counter("nightim.dispatch.presence.route.returned", current, path, null), returned);
    if (expired > 0) {
      increment(counter("nightim.dispatch.presence.route.expired", current, path, null), expired);
    }
    if (corrupt > 0) {
      increment(counter("nightim.dispatch.presence.route.corrupt", current, path, null), corrupt);
    }
    if (truncated > 0) {
      increment(
          counter("nightim.dispatch.presence.route.truncated", current, path, null), truncated);
    }
    if (partialMembers > 0) {
      increment(
          counter("nightim.dispatch.presence.route.partial_members", current, path, null),
          partialMembers);
    }
    if (failedMembers > 0) {
      increment(
          counter("nightim.dispatch.presence.route.failed_members", current, path, null),
          failedMembers);
    }
    timer("nightim.dispatch.presence.route.duration", current, path)
        .record(durationNanos, TimeUnit.NANOSECONDS);
  }

  /** 记录一次路由查询失败（整批异常、结果错位或超时）。 */
  public void routeLookupFailure(String path, int members, long durationNanos) {
    if (registry == null) {
      return;
    }
    String current = currentOp();
    counter("nightim.dispatch.presence.route.failed", current, path, null).increment();
    increment(
        counter("nightim.dispatch.presence.route.failed_members", current, path, null), members);
    timer("nightim.dispatch.presence.route.duration", current, path)
        .record(durationNanos, TimeUnit.NANOSECONDS);
  }

  /** 记录一次设备注册表批量/单查成功结果。 */
  public void deviceLookup(
      String path, int members, int devices, int failedMembers, long durationNanos) {
    if (registry == null) {
      return;
    }
    String current = currentOp();
    counter("nightim.dispatch.presence.device.lookups", current, path, null).increment();
    increment(counter("nightim.dispatch.presence.device.members", current, path, null), members);
    increment(counter("nightim.dispatch.presence.device.devices", current, path, null), devices);
    if (failedMembers > 0) {
      increment(
          counter("nightim.dispatch.presence.device.failed_members", current, path, null),
          failedMembers);
    }
    timer("nightim.dispatch.presence.device.duration", current, path)
        .record(durationNanos, TimeUnit.NANOSECONDS);
  }

  /** 记录一次设备注册表查询整批失败。 */
  public void deviceLookupFailure(String path, int members, long durationNanos) {
    if (registry == null) {
      return;
    }
    String current = currentOp();
    counter("nightim.dispatch.presence.device.failed", current, path, null).increment();
    increment(
        counter("nightim.dispatch.presence.device.failed_members", current, path, null), members);
    timer("nightim.dispatch.presence.device.duration", current, path)
        .record(durationNanos, TimeUnit.NANOSECONDS);
  }

  /** 记录一次路由或设备查询的分块大小与查询方式（batch / single）。 */
  public void chunk(String target, String mode, int size) {
    if (registry == null) {
      return;
    }
    String current = currentOp();
    increment(counter("nightim.dispatch.presence.chunks", current, null, target + '|' + mode), 1);
    summaries
        .computeIfAbsent(
            "chunk|" + current + '|' + target,
            key ->
                DistributionSummary.builder("nightim.dispatch.presence.chunk_size")
                    .tag("op", current)
                    .tag("target", target)
                    .description("Presence 分块成员数")
                    .register(registry))
        .record(size);
  }

  /** 联合读取的耗时仅计入 route.duration{path="v2_joint"}，设备仅累计数量。 */
  public void jointDevices(int members, int devices, int failures) {
    if (registry == null) return;
    String current = currentOp();
    String path = "v2_joint";
    counter("nightim.dispatch.presence.device.lookups", current, path, null).increment();
    increment(counter("nightim.dispatch.presence.device.members", current, path, null), members);
    increment(counter("nightim.dispatch.presence.device.devices", current, path, null), devices);
    increment(
        counter("nightim.dispatch.presence.device.failed_members", current, path, null), failures);
  }

  /** 记录一次无在线路由的成员处理。 */
  public void noRoutes() {
    noRoutes(1);
  }

  public void noRoutes(int count) {
    if (registry == null) {
      return;
    }
    counter("nightim.dispatch.presence.no_routes", currentOp(), null, null).increment(count);
  }

  /** 记录一次离线副本写入结果（saved / failed）。 */
  public void offline(String result) {
    offline(result, 1);
  }

  public void offline(String result, int count) {
    if (registry == null) {
      return;
    }
    counter("nightim.dispatch.presence.offline", currentOp(), null, result).increment(count);
  }

  /** 记录一次 PushBatch RPC 耗时。 */
  public void pushBatch(long durationNanos) {
    if (registry == null) {
      return;
    }
    timers
        .computeIfAbsent(
            "push|" + currentOp(),
            key ->
                Timer.builder("nightim.dispatch.presence.push_batch.duration")
                    .tag("op", currentOp())
                    .description("PushBatch RPC 耗时")
                    .publishPercentileHistogram()
                    .minimumExpectedValue(Duration.ofMillis(1))
                    .maximumExpectedValue(Duration.ofSeconds(30))
                    .register(registry))
        .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
  }

  /** 记录 V2 Hash 结果转换、JSON 解码、排序与截断解析耗时。 */
  public void parse(String path, long durationNanos) {
    if (registry == null) {
      return;
    }
    timer("nightim.dispatch.presence.parse.duration", currentOp(), path)
        .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
  }

  /** 记录一条影子流量采样结果（sampled / match / diff / failed）。 */
  public void shadow(String result) {
    if (registry == null) {
      return;
    }
    counter("nightim.dispatch.presence.shadow", currentOp(), null, result).increment();
  }

  /** 递增一个带枚举标签的计数器（内部 key 由固定标签拼接）。 */
  private Counter counter(String name, String op, String path, String extra) {
    String key = name + '|' + op + '|' + path + '|' + extra;
    return counters.computeIfAbsent(
        key,
        ignored -> {
          Counter.Builder builder = Counter.builder(name).tag("op", op).description(name);
          if (path != null) {
            builder = builder.tag("path", path);
          }
          if (extra != null) {
            String[] parts = extra.split("\\|", 2);
            if (parts.length == 1) {
              builder = builder.tag("result", parts[0]);
            } else {
              builder = builder.tag("target", parts[0]).tag("mode", parts[1]);
            }
          }
          return builder.register(registry);
        });
  }

  /** 取或创建带 op/path 标签的 Timer。 */
  private Timer timer(String name, String op, String path) {
    return timers.computeIfAbsent(
        name + '|' + op + '|' + path,
        key ->
            Timer.builder(name)
                .tag("op", op)
                .tag("path", path)
                .description(name)
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofMillis(1))
                .maximumExpectedValue(Duration.ofSeconds(30))
                .register(registry));
  }

  /** 仅在数量大于零时递增计数器，避免为空计数创建无意义序列。 */
  private static void increment(Counter counter, double amount) {
    if (amount > 0) {
      counter.increment(amount);
    }
  }

  /** 操作维度作用域：关闭时恢复线程原有标签。 */
  public static final class Scope implements AutoCloseable {

    private final ThreadLocal<String> holder;
    private final String previous;
    private final boolean active;

    private Scope(ThreadLocal<String> holder, String previous, boolean active) {
      this.holder = holder;
      this.previous = previous;
      this.active = active;
    }

    /** 退出作用域恢复原操作标签。 */
    @Override
    public void close() {
      if (active) {
        holder.set(previous);
      }
    }
  }
}
