package com.nightim.dispatch.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.function.LongSupplier;

/**
 * MQ 消费积压代理指标：PushConsumer 本地待消费队列的消息数（-1 表示消费者未启动、读取失败或已关闭）。
 *
 * <p>真实 Broker 位点差需 org.apache.rocketmq:rocketmq-tools 的 DefaultMQAdminExt（client 与 Broker 已对齐为
 * 4.9.7，协议兼容），尚未接入； 先用本地待消费量观察消费停滞与堆积趋势。
 *
 * <p>Micrometer 的 {@code Gauge.builder(name, state, fn)} 只弱引用 state；若把临时 lambda 当 state，GC 后 Gauge
 * 变成 NaN。 这里由本指标对象强引用 Supplier，并把 this 作为 Gauge 的 state，保证 GC 后仍可读。
 */
public class MqBacklogMetrics {

  private final LongSupplier backlogSupplier;

  /** 注册 MQ 本地积压 Gauge；Supplier 由本对象强引用，避免被 GC 回收后 Gauge 返回 NaN。 */
  public MqBacklogMetrics(LongSupplier backlogSupplier, MeterRegistry registry) {
    if (backlogSupplier == null) {
      throw new IllegalArgumentException("backlogSupplier must not be null");
    }
    this.backlogSupplier = backlogSupplier;
    Gauge.builder("nightim.dispatch.mq.local_backlog", this, MqBacklogMetrics::sample)
        .description("PushConsumer 本地待消费消息数（-1 表示未启动或读取失败）")
        .register(registry);
    Gauge.builder("nightim.dispatch.mq.local_backlog_available", this, MqBacklogMetrics::available)
        .description("MQ 本地积压读数是否可用（1 可用，0 不可用）")
        .register(registry);
  }

  /** 读取本地积压：不可用或异常统一返回 -1，与真实 0 积压区分。 */
  private double sample() {
    try {
      long value = backlogSupplier.getAsLong();
      return value < 0 ? -1d : value;
    } catch (RuntimeException e) {
      return -1d;
    }
  }

  /** 读数可用返回 1，不可用返回 0 供告警区分。 */
  private double available() {
    return sample() >= 0 ? 1d : 0d;
  }
}
