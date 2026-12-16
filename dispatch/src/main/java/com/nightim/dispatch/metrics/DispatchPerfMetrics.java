package com.nightim.dispatch.metrics;

import com.nightim.common.metrics.PerfTrace;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dispatch 消费、分片、离线写与推送指标（D02-D01 专项观测）。
 *
 * <p>标签只使用有限枚举（consumer/op/status），不把租户、成员、设备、消息或分片 ID 作为 Prometheus 标签；Timer 全部开启直方图以支持
 * histogram_quantile 计算 P50/P95/P99。metricsEnabled=false 时不注册/不记录新指标，保留既有基础指标作为回退。
 */
public class DispatchPerfMetrics {

  /** MQ 消费回调消费者维度。 */
  public enum Consumer {
    MESSAGE("message"),
    RECALL("recall");

    private final String tag;

    Consumer(String tag) {
      this.tag = tag;
    }

    /** 返回指标标签值。 */
    public String tag() {
      return tag;
    }
  }

  private static final DispatchPerfMetrics NOOP = new DispatchPerfMetrics(null, false, 0);
  private static final List<String> PUSH_STATUSES =
      List.of("delivered", "not_connected", "misrouted", "failed");
  private static final List<String> OPS = List.of("message", "recall");

  private final boolean enabled;
  private final Map<String, AtomicInteger> activeCallbacks = new HashMap<>();
  private final Map<Consumer, Timer> callbackTimers = new EnumMap<>(Consumer.class);
  private final Map<Consumer, Counter> callbackEvents = new EnumMap<>(Consumer.class);
  private final Map<Consumer, DistributionSummary> callbackBatchSizes =
      new EnumMap<>(Consumer.class);
  private final Map<String, Timer> shardTimers = new HashMap<>();
  private final Map<String, DistributionSummary> shardOnline = new HashMap<>();
  private final Map<String, DistributionSummary> shardRegistry = new HashMap<>();
  private final Map<String, DistributionSummary> shardOffline = new HashMap<>();
  private final Map<String, DistributionSummary> shardTargets = new HashMap<>();
  private final Map<String, Counter> pushTargets = new HashMap<>();
  private final Timer offlineWriteTimer;
  private final Timer offlineBatchTimer;
  private final Counter unknownWrites;
  private final PerfTrace trace;

  /** 创建指标记录器；metricsEnabled=false 或 registry 为空时指标记录为空操作，trace 仍按抽样配置工作。 */
  public DispatchPerfMetrics(
      MeterRegistry registry, boolean metricsEnabled, int traceSamplePermille) {
    this.enabled = metricsEnabled && registry != null;
    this.trace = new PerfTrace(traceSamplePermille);
    if (!enabled) {
      this.offlineWriteTimer = null;
      this.offlineBatchTimer = null;
      this.unknownWrites = null;
      return;
    }
    for (Consumer consumer : Consumer.values()) {
      String tag = consumer.tag();
      activeCallbacks.put(tag, new AtomicInteger());
      Gauge.builder("nightim.dispatch.mq.callback.active", this, metrics -> metrics.active(tag))
          .tag("consumer", tag)
          .description("MQ 消费回调当前并发数")
          .register(registry);
      callbackTimers.put(
          consumer,
          Timer.builder("nightim.dispatch.mq.consume.callback.duration")
              .tag("consumer", tag)
              .description("MQ 消费回调耗时")
              .publishPercentileHistogram()
              .minimumExpectedValue(Duration.ofMillis(1))
              .maximumExpectedValue(Duration.ofSeconds(30))
              .register(registry));
      callbackEvents.put(
          consumer,
          Counter.builder("nightim.dispatch.mq.consume.events")
              .tag("consumer", tag)
              .description("消费回调处理的有效事件数")
              .register(registry));
      callbackBatchSizes.put(
          consumer,
          DistributionSummary.builder("nightim.dispatch.mq.consume.batch.events")
              .tag("consumer", tag)
              .description("每个消费回调批次的有效事件数")
              .register(registry));
    }
    for (String op : OPS) {
      shardTimers.put(
          op,
          Timer.builder("nightim.dispatch.shard.duration")
              .tag("op", op)
              .description("单个分片事件处理耗时")
              .publishPercentileHistogram()
              .minimumExpectedValue(Duration.ofMillis(1))
              .maximumExpectedValue(Duration.ofSeconds(30))
              .register(registry));
      shardOnline.put(
          op,
          DistributionSummary.builder("nightim.dispatch.shard.online.devices")
              .tag("op", op)
              .description("单分片在线设备数")
              .register(registry));
      shardTargets.put(
          op,
          DistributionSummary.builder("nightim.dispatch.shard.push.targets")
              .tag("op", op)
              .description("单分片生成的推送目标数")
              .register(registry));
      for (String status : PUSH_STATUSES) {
        pushTargets.put(
            op + '|' + status,
            Counter.builder("nightim.dispatch.grpc.push.targets")
                .tag("op", op)
                .tag("status", status)
                .description("gRPC 推送目标结果计数")
                .register(registry));
      }
    }
    shardRegistry.put(
        "message",
        DistributionSummary.builder("nightim.dispatch.shard.registry.devices")
            .tag("op", "message")
            .description("单分片历史设备注册表返回设备数")
            .register(registry));
    shardOffline.put(
        "message",
        DistributionSummary.builder("nightim.dispatch.shard.offline.devices")
            .tag("op", "message")
            .description("单分片离线设备写入数")
            .register(registry));
    this.offlineBatchTimer =
        Timer.builder("nightim.dispatch.offline.batch.duration")
            .description("批写调用总耗时，含所有子批次")
            .publishPercentileHistogram()
            .register(registry);
    this.unknownWrites = registry.counter("nightim.dispatch.offline.write.unknown");
    this.offlineWriteTimer =
        Timer.builder("nightim.dispatch.offline.write.duration")
            .description("单次离线副本写入耗时")
            .publishPercentileHistogram()
            .minimumExpectedValue(Duration.ofMillis(1))
            .maximumExpectedValue(Duration.ofSeconds(30))
            .register(registry);
  }

  public void offlineBatch(long nanos, int unknown) {
    if (enabled) {
      offlineBatchTimer.record(nanos, TimeUnit.NANOSECONDS);
      if (unknown > 0) unknownWrites.increment(unknown);
    }
  }

  /** 返回空操作实例。 */
  public static DispatchPerfMetrics noop() {
    return NOOP;
  }

  /** 当前活跃回调读数，供 Gauge 读取。 */
  private double active(String consumer) {
    AtomicInteger counter = activeCallbacks.get(consumer);
    return counter == null ? 0d : counter.get();
  }

  /** 消费回调开始：并发计数加一。 */
  public void callbackStart(Consumer consumer) {
    if (!enabled) {
      return;
    }
    activeCallbacks.get(consumer.tag()).incrementAndGet();
  }

  /** 消费回调结束：并发计数减一，记录批次事件数与回调耗时。 */
  public void callbackEnd(Consumer consumer, long durationNanos, int validEvents) {
    if (!enabled) {
      return;
    }
    activeCallbacks.get(consumer.tag()).decrementAndGet();
    callbackTimers.get(consumer).record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    callbackBatchSizes.get(consumer).record(validEvents);
    if (validEvents > 0) {
      callbackEvents.get(consumer).increment(validEvents);
    }
  }

  /** 记录单分片处理耗时与数量分布。 */
  public void shard(
      String op,
      long durationNanos,
      int onlineDevices,
      int registryDevices,
      int offlineDevices,
      int pushTargetsCount) {
    if (!enabled) {
      return;
    }
    Timer timer = shardTimers.get(op);
    if (timer != null) {
      timer.record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }
    recordSummary(shardOnline.get(op), onlineDevices);
    recordSummary(shardTargets.get(op), pushTargetsCount);
    if (shardRegistry.containsKey(op)) {
      recordSummary(shardRegistry.get(op), registryDevices);
    }
    if (shardOffline.containsKey(op)) {
      recordSummary(shardOffline.get(op), offlineDevices);
    }
  }

  /** 记录一次离线副本写入耗时。 */
  public void offlineWrite(long durationNanos) {
    if (enabled) {
      offlineWriteTimer.record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }
  }

  /** 记录 gRPC 推送目标结果计数。 */
  public void pushTarget(String op, String status, int count) {
    if (!enabled || count <= 0) {
      return;
    }
    Counter counter = pushTargets.get(op + '|' + status);
    if (counter != null) {
      counter.increment(count);
    }
  }

  /** 返回抽样追踪器。 */
  public PerfTrace trace() {
    return trace;
  }

  /** 返回指标是否启用。 */
  public boolean enabled() {
    return enabled;
  }

  /** 仅在值非负时记录，避免空值噪声。 */
  private static void recordSummary(DistributionSummary summary, int value) {
    if (summary != null && value >= 0) {
      summary.record(value);
    }
  }
}
