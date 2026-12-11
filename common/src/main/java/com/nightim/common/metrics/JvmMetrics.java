package com.nightim.common.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics;
import io.micrometer.core.instrument.binder.system.ProcessorMetrics;

/** 没有 Spring Boot Actuator 的服务手动绑定基础 JVM 指标，便于和业务指标一起抓取。 */
public final class JvmMetrics {

  /** 创建 JVM 指标工具。 */
  private JvmMetrics() {}

  /** 绑定内存、线程、类加载与处理器等基础 JVM 指标到注册表。 */
  public static void bind(MeterRegistry registry) {
    new JvmMemoryMetrics().bindTo(registry);
    new JvmThreadMetrics().bindTo(registry);
    new ClassLoaderMetrics().bindTo(registry);
    new ProcessorMetrics().bindTo(registry);
  }
}
