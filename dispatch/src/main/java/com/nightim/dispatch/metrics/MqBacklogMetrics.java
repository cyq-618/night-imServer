package com.nightim.dispatch.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.function.LongSupplier;

/**
 * MQ 消费积压代理指标：PushConsumer 本地待消费队列的消息数。 真实 Broker 位点差需要 RocketMQ Admin API；当前 5.3.0 Admin 与开发
 * Broker 4.9.7 协议不兼容， 因此先用本地待消费量观察消费停滞与堆积趋势（-1 表示消费者未启动）。
 */
public class MqBacklogMetrics {

  /** 注册 MQ 本地积压 Gauge。 */
  public MqBacklogMetrics(LongSupplier backlogSupplier, MeterRegistry registry) {
    Gauge.builder(
            "nightim.dispatch.mq.local_backlog",
            backlogSupplier,
            supplier -> {
              try {
                return supplier.getAsLong();
              } catch (RuntimeException e) {
                return -1;
              }
            })
        .description("PushConsumer 本地待消费消息数（-1 表示未启动或读取失败）")
        .register(registry);
  }
}
