package com.nightim.dispatch.offline;

import com.nightim.common.offline.OfflineMessage;
import com.nightim.dispatch.metrics.DispatchMetrics;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 默认离线写入实现：写失败只影响这一份可丢缓存，不抛给投递编排； Redis 故障时按 30 秒窗口限流告警，避免批量消费把日志打满。 */
public class DefaultOfflineMessageWriter implements OfflineMessageWriter {

  private static final Logger log = LoggerFactory.getLogger(DefaultOfflineMessageWriter.class);

  private static final long WARN_INTERVAL_MS = 30_000L;

  private final OfflineMessageStore store;
  private final boolean enabled;
  private final DispatchMetrics metrics;
  private final AtomicLong lastWarnAt = new AtomicLong();
  private final AtomicLong suppressedWarnings = new AtomicLong();

  /** 创建带开关与指标统计的离线写入器。 */
  public DefaultOfflineMessageWriter(
      OfflineMessageStore store, boolean enabled, DispatchMetrics metrics) {
    this.store = store;
    this.enabled = enabled;
    this.metrics = metrics;
  }

  /** 判断离线写入是否启用。 */
  @Override
  public boolean enabled() {
    return enabled;
  }

  /** 写单设备离线副本；未开启或写入异常返回 false，并记录指标与限流告警。 */
  @Override
  public boolean write(long tenantId, long memberId, String deviceId, OfflineMessage message) {
    if (!enabled) {
      return false;
    }
    try {
      store.append(tenantId, memberId, deviceId, message);
      metrics.offlineWriteSucceeded();
      return true;
    } catch (RuntimeException e) {
      metrics.offlineWriteFailed();
      warnThrottled(tenantId, memberId, deviceId, message, e);
      return false;
    }
  }

  @Override
  public boolean batched() {
    return enabled && store.batched();
  }

  @Override
  public List<OfflineCopy.Result> writeBatch(List<OfflineCopy> requests) {
    if (!batched()) return OfflineMessageWriter.super.writeBatch(requests);
    List<OfflineCopy.Result> results;
    RuntimeException error = null;
    try {
      results = store.appendBatch(requests);
      if (results.size() != requests.size()) {
        throw new IllegalStateException("missing offline batch replies");
      }
    } catch (RuntimeException failure) {
      results = Collections.nCopies(requests.size(), OfflineCopy.Result.UNKNOWN);
      error = failure;
    }
    for (int i = 0; i < results.size(); i++) {
      if (results.get(i) == OfflineCopy.Result.SAVED) {
        metrics.offlineWriteSucceeded();
      } else {
        metrics.offlineWriteFailed();
        OfflineCopy copy = requests.get(i);
        if (error == null) error = new IllegalStateException("offline result " + results.get(i));
        warnThrottled(copy.tenantId(), copy.memberId(), copy.deviceId(), copy.message(), error);
      }
    }
    return results;
  }

  /** 30 秒窗口内只告警一次，其余失败只累计被抑制的数量。 */
  private void warnThrottled(
      long tenantId,
      long memberId,
      String deviceId,
      OfflineMessage message,
      RuntimeException error) {
    long now = System.currentTimeMillis();
    long previous = lastWarnAt.get();
    if (now - previous >= WARN_INTERVAL_MS && lastWarnAt.compareAndSet(previous, now)) {
      long suppressed = suppressedWarnings.getAndSet(0);
      log.warn(
          "Offline save failed: tenantId={}, memberId={}, deviceId={}, "
              + "conversationId={}, seq={}, suppressed={}, error={}",
          tenantId,
          memberId,
          deviceId,
          message.conversationId(),
          message.seq(),
          suppressed,
          error.toString());
    } else {
      suppressedWarnings.incrementAndGet();
    }
  }
}
