package com.nightim.dispatch.metrics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** 周期输出离线写与 ACK 删除的增量指标；没有活动时保持静默。 日志间隔由 {@code nightim.dispatch.metrics.log-interval-ms} 控制。 */
public class DispatchMetricsLogger {

  private static final Logger log = LoggerFactory.getLogger(DispatchMetricsLogger.class);

  private final DispatchMetrics metrics;

  /** 创建周期指标日志。 */
  public DispatchMetricsLogger(DispatchMetrics metrics) {
    this.metrics = metrics;
  }

  /** 周期取增量打印；无活动时保持静默。 */
  @Scheduled(fixedDelayString = "${nightim.dispatch.metrics.log-interval-ms:60000}")
  public void logInterval() {
    DispatchMetrics.Snapshot delta = metrics.drainDelta();
    if (delta.hasActivity()) {
      log.info(
          "Dispatch offline metrics: offlineWriteSuccess={}, offlineWriteFailure={}, "
              + "ackRequests={}, ackItems={}, ackRemoved={}, ackFailures={}",
          delta.offlineWriteSuccess(),
          delta.offlineWriteFailure(),
          delta.ackRequests(),
          delta.ackItems(),
          delta.ackRemoved(),
          delta.ackFailures());
    }
  }
}
