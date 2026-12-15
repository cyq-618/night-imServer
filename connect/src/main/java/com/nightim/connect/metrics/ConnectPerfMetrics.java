package com.nightim.connect.metrics;

import com.nightim.common.metrics.PerfTrace;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Connect 发送转发、gRPC 调用、ACK/推送 WebSocket 写队列与写出耗时指标（D02-D01 专项观测）。
 *
 * <p>标签只使用有限枚举（kind/result），不包含连接、设备、消息 ID；Timer 开启直方图以支持 histogram_quantile。metricsEnabled=false
 * 时不注册/不记录新指标，原有 ConnectMetrics 计数保留。
 */
public class ConnectPerfMetrics {

  /** WebSocket 写出类别，作为 write 计时器的 kind 标签。 */
  public static final class WriteKind {
    public static final String ACK = "ack";
    public static final String PUSH = "push";
    public static final String PONG = "pong";
    public static final String AUTH = "auth";
    public static final String ERROR = "error";
    public static final String KICK = "kick";
    public static final String CLIENT_ACK = "client_ack";
    public static final String READ_RECEIPT_ACK = "read_receipt_ack";
    public static final String OTHER = "other";

    private WriteKind() {}
  }

  private static final ConnectPerfMetrics NOOP = new ConnectPerfMetrics(null, false, 0);
  private static final List<String> WRITE_KINDS =
      List.of(
          WriteKind.ACK,
          WriteKind.PUSH,
          WriteKind.PONG,
          WriteKind.AUTH,
          WriteKind.ERROR,
          WriteKind.KICK,
          WriteKind.CLIENT_ACK,
          WriteKind.READ_RECEIPT_ACK,
          WriteKind.OTHER);

  private final boolean enabled;
  private final Timer receivedToForward;
  private final Map<String, Timer> grpcTimers = new HashMap<>();
  private final Map<String, Timer> writeWaitTimers = new HashMap<>();
  private final Map<String, Timer> writeOutTimes = new HashMap<>();
  private final Map<String, Timer> pushRequestTimers = new HashMap<>();
  private final PerfTrace trace;

  /** 创建指标记录器；metricsEnabled=false 或 registry 为空时指标记录为空操作，trace 仍按抽样配置工作。 */
  public ConnectPerfMetrics(
      MeterRegistry registry, boolean metricsEnabled, int traceSamplePermille) {
    this.enabled = metricsEnabled && registry != null;
    this.trace = new PerfTrace(traceSamplePermille);
    if (!enabled) {
      this.receivedToForward = null;
      return;
    }
    this.receivedToForward =
        Timer.builder("nightim.connect.frame.received_to_forward")
            .description("客户端帧进入到开始转发 Message 的耗时")
            .publishPercentileHistogram()
            .minimumExpectedValue(Duration.ofNanos(100_000))
            .maximumExpectedValue(Duration.ofSeconds(30))
            .register(registry);
    for (String result : List.of("ok", "error")) {
      grpcTimers.put(
          result,
          Timer.builder("nightim.connect.message.grpc.duration")
              .tag("result", result)
              .description("Connect 到 Message 的 gRPC 调用耗时")
              .publishPercentileHistogram()
              .minimumExpectedValue(Duration.ofMillis(1))
              .maximumExpectedValue(Duration.ofSeconds(30))
              .register(registry));
    }
    for (String kind : WRITE_KINDS) {
      writeWaitTimers.put(
          kind,
          Timer.builder("nightim.connect.ws.write.wait")
              .tag("kind", kind)
              .description("WebSocket 写请求进入队列到实际写出的等待耗时")
              .publishPercentileHistogram()
              .minimumExpectedValue(Duration.ofNanos(100_000))
              .maximumExpectedValue(Duration.ofSeconds(30))
              .register(registry));
      for (String result : List.of("ok", "fail")) {
        writeOutTimes.put(
            kind + '|' + result,
            Timer.builder("nightim.connect.ws.write.out")
                .tag("kind", kind)
                .tag("result", result)
                .description("WebSocket 写出到写完成/失败耗时")
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofNanos(100_000))
                .maximumExpectedValue(Duration.ofSeconds(30))
                .register(registry));
      }
    }
    for (String misrouted : List.of("true", "false")) {
      pushRequestTimers.put(
          misrouted,
          Timer.builder("nightim.connect.push.request.duration")
              .tag("misrouted", misrouted)
              .description("接收并处理 Dispatch PushBatch 请求耗时")
              .publishPercentileHistogram()
              .minimumExpectedValue(Duration.ofMillis(1))
              .maximumExpectedValue(Duration.ofSeconds(30))
              .register(registry));
    }
  }

  /** 返回空操作实例。 */
  public static ConnectPerfMetrics noop() {
    return NOOP;
  }

  /** 记录从接收客户端帧到开始转发 Message 的耗时。 */
  public void receivedToForward(long durationNanos) {
    if (enabled) {
      receivedToForward.record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }
  }

  /** 记录一次 Message gRPC 调用耗时；ok=成功回调，error=失败/超时。 */
  public void grpcDuration(boolean ok, long durationNanos) {
    if (!enabled) {
      return;
    }
    Timer timer = grpcTimers.get(ok ? "ok" : "error");
    if (timer != null) {
      timer.record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }
  }

  /** 记录 WebSocket 写请求队列等待耗时。 */
  public void writeWait(String kind, long durationNanos) {
    if (!enabled) {
      return;
    }
    Timer timer = writeWaitTimers.get(kind);
    if (timer != null) {
      timer.record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }
  }

  /** 记录 WebSocket 写出完成/失败耗时。 */
  public void writeOut(String kind, boolean ok, long durationNanos) {
    if (!enabled) {
      return;
    }
    Timer timer = writeOutTimes.get(kind + '|' + (ok ? "ok" : "fail"));
    if (timer != null) {
      timer.record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }
  }

  /** 记录一次 Dispatch PushBatch 请求处理耗时。 */
  public void pushRequest(boolean misrouted, long durationNanos) {
    if (!enabled) {
      return;
    }
    Timer timer = pushRequestTimers.get(misrouted ? "true" : "false");
    if (timer != null) {
      timer.record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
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
