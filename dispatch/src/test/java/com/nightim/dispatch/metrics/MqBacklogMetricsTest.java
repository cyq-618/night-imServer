package com.nightim.dispatch.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class MqBacklogMetricsTest {

  @Test
  void exposesSupplierValueAsGauge() {
    AtomicLong backlog = new AtomicLong(7);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    new MqBacklogMetrics(backlog::get, registry);

    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isEqualTo(7);
    assertThat(registry.get("nightim.dispatch.mq.local_backlog_available").gauge().value())
        .isEqualTo(1);
  }

  @Test
  void reflectsBacklogChangesAndZero() {
    AtomicLong backlog = new AtomicLong(0);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    new MqBacklogMetrics(backlog::get, registry);

    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isZero();
    backlog.set(42);
    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isEqualTo(42);
    backlog.set(0);
    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isZero();
  }

  @Test
  void reportsMinusOneWhenSupplierFails() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    new MqBacklogMetrics(new FailingSupplier(), registry);

    assertThatCode(() -> registry.get("nightim.dispatch.mq.local_backlog").gauge().value())
        .doesNotThrowAnyException();
    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isEqualTo(-1);
    assertThat(registry.get("nightim.dispatch.mq.local_backlog_available").gauge().value())
        .isZero();
  }

  @Test
  void reportsMinusOneWhenConsumerNotStarted() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    new MqBacklogMetrics(() -> -1L, registry);

    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isEqualTo(-1);
    assertThat(registry.get("nightim.dispatch.mq.local_backlog_available").gauge().value())
        .isZero();
  }

  @Test
  void gaugeSurvivesGcOfTemporarySupplierLambda() {
    AtomicLong backlog = new AtomicLong(11);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    // 模拟 Spring 容器持有的 MqBacklogMetrics Bean；临时 lambda 仅作为 Supplier 传入，不被外部引用。
    MqBacklogMetrics metrics = new MqBacklogMetrics(() -> backlog.get(), registry);

    System.gc();
    System.runFinalization();
    System.gc();

    // 旧实现用临时 lambda 作 Gauge state，GC 后 Gauge 变 NaN；这里必须仍可读且随值变化。
    assertThat(metrics).isNotNull();
    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isEqualTo(11);
    backlog.set(23);
    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isEqualTo(23);
  }

  private static final class FailingSupplier implements java.util.function.LongSupplier {
    @Override
    public long getAsLong() {
      throw new IllegalStateException("consumer down");
    }
  }
}
