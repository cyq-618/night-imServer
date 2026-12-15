package com.nightim.message.metrics;

import com.nightim.common.metrics.PerfTrace;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Message 发送链路阶段耗时与 MQ 发布结果指标。
 *
 * <p>所有 Timer 开启直方图以支持 Prometheus histogram_quantile 计算 P50/P95/P99；标签只使用有限枚举，不包含租户、成员、设备、消息 ID，
 * 也不记录正文与 Token。metricsEnabled=false 时不注册/不记录，用于高开销或故障时回退。
 */
public class MessagePerfMetrics {

  /** 发送链路阶段枚举，值作为 stage 标签。 */
  public enum Stage {
    /** 事务内 SELECT ... FOR UPDATE 锁会话行耗时。 */
    SELECT_FOR_UPDATE("select_for_update"),
    /** 消息正文序列化与插入耗时。 */
    MESSAGE_INSERT("message_insert"),
    /** 发送者已读水位更新耗时。 */
    READ_CURSOR_UPDATE("read_cursor_update"),
    /** 数据库事务提交耗时。 */
    TX_COMMIT("tx_commit"),
    /** 提交后异步发布任务在线程池队列中的等待耗时。 */
    ASYNC_QUEUE_WAIT("async_queue_wait"),
    /** 群成员/单聊接收人展开耗时。 */
    MEMBER_EXPANSION("member_expansion"),
    /** 单个分片事件 MQ 发布时间。 */
    MQ_PUBLISH("mq_publish"),
    /** 一次 SendMessage 处理端到端耗时（gRPC 服务内）。 */
    SEND_TOTAL("send_total");

    private final String tag;

    Stage(String tag) {
      this.tag = tag;
    }

    /** 返回指标标签值。 */
    public String tag() {
      return tag;
    }
  }

  private static final MessagePerfMetrics NOOP = new MessagePerfMetrics(null, false, 0);
  private static final List<String> MQ_RESULTS =
      List.of("success", "failure", "timeout", "circuit_open", "skipped");
  private static final List<String> TX_RESULTS = List.of("committed", "rolled_back");

  private final boolean enabled;
  private final Map<Stage, Timer> stageTimers = new EnumMap<>(Stage.class);
  private final Map<String, Counter> mqCounters = new HashMap<>();
  private final Map<String, Counter> txCounters = new HashMap<>();
  private final Counter asyncRejected;
  private final PerfTrace trace;

  /** 创建指标记录器；metricsEnabled=false 或 registry 为空时所有指标记录为空操作，trace 仍按抽样配置工作。 */
  public MessagePerfMetrics(
      MeterRegistry registry, boolean metricsEnabled, int traceSamplePermille) {
    this.enabled = metricsEnabled && registry != null;
    this.trace = new PerfTrace(traceSamplePermille);
    if (!enabled) {
      this.asyncRejected = null;
      return;
    }
    for (Stage stage : Stage.values()) {
      stageTimers.put(
          stage,
          Timer.builder("nightim.message.send.stage")
              .tag("stage", stage.tag())
              .description("消息发送链路阶段耗时")
              .publishPercentileHistogram()
              .minimumExpectedValue(Duration.ofMillis(1))
              .maximumExpectedValue(Duration.ofSeconds(30))
              .register(registry));
    }
    for (String result : MQ_RESULTS) {
      mqCounters.put(
          result,
          Counter.builder("nightim.message.mq.publish")
              .tag("result", result)
              .description("MQ 事件发布结果次数")
              .register(registry));
    }
    for (String result : TX_RESULTS) {
      txCounters.put(
          result,
          Counter.builder("nightim.message.tx.result")
              .tag("result", result)
              .description("消息发送事务提交结果次数")
              .register(registry));
    }
    this.asyncRejected =
        Counter.builder("nightim.message.async.rejected")
            .description("提交后异步发布任务被线程池拒绝次数")
            .register(registry);
  }

  /** 返回空操作实例。 */
  public static MessagePerfMetrics noop() {
    return NOOP;
  }

  /** 记录阶段耗时（纳秒）。 */
  public void recordStage(Stage stage, long durationNanos) {
    if (!enabled) {
      return;
    }
    stageTimers.get(stage).record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
  }

  /** 记录一次 MQ 发布结果：success / failure / timeout / circuit_open / skipped。 */
  public void mqOutcome(String result) {
    if (!enabled) {
      return;
    }
    Counter counter = mqCounters.get(result);
    if (counter != null) {
      counter.increment();
    }
  }

  /** 记录一次事务结果：committed / rolled_back。 */
  public void txResult(String result) {
    if (!enabled) {
      return;
    }
    Counter counter = txCounters.get(result);
    if (counter != null) {
      counter.increment();
    }
  }

  /** 记录一次提交后异步发布任务被线程池拒绝。 */
  public void asyncRejected() {
    if (enabled) {
      asyncRejected.increment();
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
}
