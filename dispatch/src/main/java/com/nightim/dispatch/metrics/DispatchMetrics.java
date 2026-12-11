package com.nightim.dispatch.metrics;

import java.util.concurrent.atomic.LongAdder;

/** 离线写与 ACK 删除的进程内指标。Dispatch 没有 Web 容器，第一阶段不引入 Prometheus； 用累计值 + 周期增量日志暴露失败与未确认副本情况。 */
public class DispatchMetrics {

  private final Counter offlineWriteSuccess = new Counter();
  private final Counter offlineWriteFailure = new Counter();
  private final Counter ackRequests = new Counter();
  private final Counter ackItems = new Counter();
  private final Counter ackRemoved = new Counter();
  private final Counter ackFailures = new Counter();

  /** 记录一次离线写成功。 */
  public void offlineWriteSucceeded() {
    offlineWriteSuccess.increment();
  }

  /** 记录一次离线写失败。 */
  public void offlineWriteFailed() {
    offlineWriteFailure.increment();
  }

  /** 记录一次 ACK 请求及其条目数。 */
  public void ackRequested(int items) {
    ackRequests.increment();
    ackItems.add(items);
  }

  /** 记录删除的离线副本条数。 */
  public void ackRemoved(long removed) {
    ackRemoved.add(removed);
  }

  /** 记录一次 ACK 处理失败。 */
  public void ackFailed() {
    ackFailures.increment();
  }

  /** 返回当前累计值快照。 */
  public Snapshot snapshot() {
    return new Snapshot(
        offlineWriteSuccess.total(),
        offlineWriteFailure.total(),
        ackRequests.total(),
        ackItems.total(),
        ackRemoved.total(),
        ackFailures.total());
  }

  /** 取走自上次调用以来的增量，供周期日志使用，避免反复打印累计值。 */
  public Snapshot drainDelta() {
    return new Snapshot(
        offlineWriteSuccess.drain(),
        offlineWriteFailure.drain(),
        ackRequests.drain(),
        ackItems.drain(),
        ackRemoved.drain(),
        ackFailures.drain());
  }

  public record Snapshot(
      /** 离线写成功次数。 */
      long offlineWriteSuccess,
      /** 离线写失败次数。 */
      long offlineWriteFailure,
      /** ACK 请求次数。 */
      long ackRequests,
      /** ACK 条目数。 */
      long ackItems,
      /** 删除的离线副本条数。 */
      long ackRemoved,
      /** ACK 失败次数。 */
      long ackFailures) {

    /** 是否有任意非零指标，供周期日志判断是否静默。 */
    public boolean hasActivity() {
      return offlineWriteSuccess > 0
          || offlineWriteFailure > 0
          || ackRequests > 0
          || ackItems > 0
          || ackRemoved > 0
          || ackFailures > 0;
    }
  }

  private static final class Counter {

    private final LongAdder total = new LongAdder();
    private final LongAdder delta = new LongAdder();

    /** 累加一次。 */
    private void increment() {
      total.increment();
      delta.increment();
    }

    /** 累加指定数值。 */
    private void add(long value) {
      total.add(value);
      delta.add(value);
    }

    /** 获取累计值。 */
    private long total() {
      return total.sum();
    }

    /** 取走并清零增量。 */
    private long drain() {
      return delta.sumThenReset();
    }
  }
}
