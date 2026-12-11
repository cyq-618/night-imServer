package com.nightim.message.read.mq;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** 已读事件消费与攒批指标。 */
@Component
public class ReadReceiptMetrics {

  private final Counter accepted;
  private final Counter invalid;
  private final Counter dropped;
  private final Counter flushSuccess;
  private final Counter flushFailure;

  /** 注册已读链路计数器。 */
  public ReadReceiptMetrics(MeterRegistry meterRegistry) {
    this.accepted =
        Counter.builder("nightim.read_receipt.events")
            .tag("result", "accepted")
            .register(meterRegistry);
    this.invalid =
        Counter.builder("nightim.read_receipt.events")
            .tag("result", "invalid")
            .register(meterRegistry);
    this.dropped =
        Counter.builder("nightim.read_receipt.events")
            .tag("result", "dropped")
            .register(meterRegistry);
    this.flushSuccess =
        Counter.builder("nightim.read_receipt.flush")
            .tag("result", "success")
            .register(meterRegistry);
    this.flushFailure =
        Counter.builder("nightim.read_receipt.flush")
            .tag("result", "failure")
            .register(meterRegistry);
  }

  /** 累加有效事件。 */
  public void accepted() {
    accepted.increment();
  }

  /** 累加非法事件。 */
  public void invalid() {
    invalid.increment();
  }

  /** 累加缓冲满丢弃事件。 */
  public void dropped() {
    dropped.increment();
  }

  /** 累加落库成功批次。 */
  public void flushSuccess() {
    flushSuccess.increment();
  }

  /** 累加落库失败批次。 */
  public void flushFailure() {
    flushFailure.increment();
  }
}
