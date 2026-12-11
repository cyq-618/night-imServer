package com.nightim.common.executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class ExecutorRegistryTest {

  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

  @Test
  void executesWithMdcAndBindsExecutorMetrics() throws Exception {
    ExecutorRegistry registry =
        registry(
            new ExecutorDefinition(
                "test-pool", 1, 1, 4, ExecutorDefinition.RejectionPolicy.ABORT, 1));
    try {
      CountDownLatch done = new CountDownLatch(1);
      AtomicReference<String> requestId = new AtomicReference<>();
      MDC.put("requestId", "req-1");

      registry
          .executor("test-pool")
          .execute(
              () -> {
                requestId.set(MDC.get("requestId"));
                done.countDown();
              });

      assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
      assertThat(requestId).hasValue("req-1");
      assertThat(MDC.get("requestId")).isEqualTo("req-1");
      assertThat(meterRegistry.getMeters())
          .anyMatch(meter -> meter.getId().getName().startsWith("executor."));
    } finally {
      MDC.clear();
      registry.stop();
    }
  }

  @Test
  void rejectionIncrementsCounterAndThrows() throws Exception {
    ExecutorRegistry registry =
        registry(
            new ExecutorDefinition(
                "reject-pool", 1, 1, 1, ExecutorDefinition.RejectionPolicy.ABORT, 1));
    CountDownLatch blocker = new CountDownLatch(1);
    CountDownLatch started = new CountDownLatch(1);
    try {
      registry
          .executor("reject-pool")
          .execute(
              () -> {
                started.countDown();
                awaitUninterruptibly(blocker);
              });
      assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();

      registry.executor("reject-pool").execute(() -> {});
      assertThatThrownBy(() -> registry.executor("reject-pool").execute(() -> {}))
          .isInstanceOf(RejectedExecutionException.class);

      assertThat(
              meterRegistry
                  .get("nightim.executor.rejected")
                  .tag("pool", "reject-pool")
                  .counter()
                  .count())
          .isEqualTo(1.0);
    } finally {
      blocker.countDown();
      registry.stop();
    }
  }

  @Test
  void taskFailureIncrementsCounterAndPoolRemainsUsable() throws Exception {
    ExecutorRegistry registry =
        registry(
            new ExecutorDefinition(
                "fail-pool", 1, 1, 4, ExecutorDefinition.RejectionPolicy.ABORT, 1));
    try {
      registry
          .executor("fail-pool")
          .execute(
              () -> {
                throw new IllegalStateException("boom");
              });

      CountDownLatch done = new CountDownLatch(1);
      registry.executor("fail-pool").execute(done::countDown);

      assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
      assertThat(
              meterRegistry
                  .get("nightim.executor.failed")
                  .tag("pool", "fail-pool")
                  .counter()
                  .count())
          .isEqualTo(1.0);
    } finally {
      registry.stop();
    }
  }

  @Test
  void unknownPoolAndDuplicateNamesFailFast() {
    ExecutorRegistry registry =
        registry(
            new ExecutorDefinition(
                "known-pool", 1, 1, 1, ExecutorDefinition.RejectionPolicy.ABORT, 1));
    try {
      assertThatThrownBy(() -> registry.get("missing-pool"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("missing-pool");
    } finally {
      registry.stop();
    }

    ExecutorDefinition duplicate =
        new ExecutorDefinition(
            "duplicate-pool", 1, 1, 1, ExecutorDefinition.RejectionPolicy.ABORT, 1);
    assertThatThrownBy(() -> new ExecutorRegistry(List.of(duplicate, duplicate), meterRegistry))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("duplicate-pool");
    assertThatThrownBy(
            () -> new ExecutorRegistry(java.util.Collections.singletonList(null), meterRegistry))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("must not be null");
  }

  @Test
  void stopShutsDownManagedPools() {
    ExecutorRegistry registry =
        registry(
            new ExecutorDefinition(
                "stop-pool", 1, 1, 1, ExecutorDefinition.RejectionPolicy.ABORT, 1));
    ExecutorService executor = registry.get("stop-pool");

    registry.start();
    assertThat(registry.isRunning()).isTrue();
    registry.stop();

    assertThat(registry.isRunning()).isFalse();
    assertThat(executor.isShutdown()).isTrue();
  }

  private ExecutorRegistry registry(ExecutorDefinition definition) {
    return new ExecutorRegistry(List.of(definition), meterRegistry);
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
