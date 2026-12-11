package com.nightim.dispatch.metrics;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;

/** 把 DispatchMetrics 的累计值桥接为 Prometheus 计数器。 FunctionCounter 每次抓取读取当前累计值，不需要额外维护第二套计数。 */
public final class DispatchMetricsExporter {

  /** 创建指标桥接工具。 */
  private DispatchMetricsExporter() {}

  /** 把进程内累计指标注册为 FunctionCounter，每次抓取直接读取当前累计值。 */
  public static void bind(MeterRegistry registry, DispatchMetrics metrics) {
    FunctionCounter.builder(
            "nightim.dispatch.offline.write", metrics, m -> m.snapshot().offlineWriteSuccess())
        .tag("result", "success")
        .register(registry);
    FunctionCounter.builder(
            "nightim.dispatch.offline.write", metrics, m -> m.snapshot().offlineWriteFailure())
        .tag("result", "failure")
        .register(registry);
    FunctionCounter.builder(
            "nightim.dispatch.ack.requests", metrics, m -> m.snapshot().ackRequests())
        .register(registry);
    FunctionCounter.builder("nightim.dispatch.ack.items", metrics, m -> m.snapshot().ackItems())
        .register(registry);
    FunctionCounter.builder("nightim.dispatch.ack.removed", metrics, m -> m.snapshot().ackRemoved())
        .register(registry);
    FunctionCounter.builder(
            "nightim.dispatch.ack.failures", metrics, m -> m.snapshot().ackFailures())
        .register(registry);
  }
}
