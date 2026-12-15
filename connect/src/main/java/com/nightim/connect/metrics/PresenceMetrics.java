package com.nightim.connect.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Connect Presence 写入指标。
 *
 * <p>记录异步队列等待、各操作耗时与结果分布；标签仅使用有限枚举（op / result），不包含租户、成员、设备或连接 ID。 {@link #noop()}
 * 用于不持有指标注册表的单元测试场景。
 */
public class PresenceMetrics {

  private static final PresenceMetrics NOOP = new PresenceMetrics(null);

  private final MeterRegistry registry;
  private final Timer queueWait;
  private final Map<String, Counter> counters = new ConcurrentHashMap<>();
  private final Map<String, Timer> operationTimers = new ConcurrentHashMap<>();

  /** 创建指标记录器；registry 为 null 时所有方法为空操作。 */
  public PresenceMetrics(MeterRegistry registry) {
    this.registry = registry;
    this.queueWait =
        registry == null
            ? null
            : Timer.builder("nightim.connect.presence.queue.wait")
                .description("Presence 写任务从提交到开始执行的等待耗时")
                .register(registry);
  }

  /** 返回空操作实例。 */
  public static PresenceMetrics noop() {
    return NOOP;
  }

  /** 记录一次写任务的队列等待耗时（纳秒）。 */
  public void queueWait(long durationNanos) {
    if (registry == null) {
      return;
    }
    queueWait.record(durationNanos, TimeUnit.NANOSECONDS);
  }

  /** 记录一次写任务从开始到结束的执行耗时（纳秒）。 */
  public void operation(String op, long durationNanos) {
    if (registry == null) {
      return;
    }
    operationTimers
        .computeIfAbsent(
            op,
            key ->
                Timer.builder("nightim.connect.presence.operation")
                    .tag("op", key)
                    .description("Presence 写操作执行耗时")
                    .register(registry))
        .record(durationNanos, TimeUnit.NANOSECONDS);
  }

  /** 记录某操作的结果次数；result 必须是 PresenceWriteResult.tag() 或 find 的固定结果名。 */
  public void result(String op, String result) {
    if (registry == null) {
      return;
    }
    counters
        .computeIfAbsent(
            op + '|' + result,
            key ->
                Counter.builder("nightim.connect.presence.results")
                    .tag("op", op)
                    .tag("result", result)
                    .description("Presence 操作结果计数")
                    .register(registry))
        .increment();
  }
}
