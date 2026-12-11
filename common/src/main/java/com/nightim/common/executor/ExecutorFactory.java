package com.nightim.common.executor;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 按统一定义创建有界线程池，负责线程命名、Micrometer 指标与拒绝计数。 只创建本进程自建池，不接管 Netty EventLoop 或 RocketMQ 内部线程。 */
public final class ExecutorFactory {

  private static final Logger log = LoggerFactory.getLogger(ExecutorFactory.class);

  private ExecutorFactory() {}

  /** 创建有界线程池并绑定指标；线程名格式为 {@code name-N}。 */
  public static ThreadPoolExecutor create(ExecutorDefinition definition, MeterRegistry registry) {

    AtomicInteger sequence = new AtomicInteger();

    ThreadPoolExecutor executor =
        new ThreadPoolExecutor(
            definition.coreSize(),
            definition.maxSize(),
            60L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(definition.queueCapacity()),
            runnable -> {
              Thread thread =
                  new Thread(runnable, definition.name() + "-" + sequence.incrementAndGet());
              thread.setDaemon(true);
              thread.setUncaughtExceptionHandler(
                  (failedThread, error) ->
                      log.error(
                          "Uncaught exception in executor {}: thread={}",
                          definition.name(),
                          failedThread.getName(),
                          error));
              return thread;
            },
            rejectionHandler(definition, registry));

    ExecutorServiceMetrics.monitor(registry, executor, definition.name());

    return executor;
  }

  /** 拒绝时先计数，再按策略抛出或静默丢弃。 */
  private static RejectedExecutionHandler rejectionHandler(
      ExecutorDefinition definition, MeterRegistry registry) {

    Counter rejected =
        Counter.builder("nightim.executor.rejected")
            .description("Rejected tasks by managed executor")
            .tag("pool", definition.name())
            .register(registry);
    return (task, executor) -> {
      rejected.increment();
      if (definition.rejectionPolicy() == ExecutorDefinition.RejectionPolicy.ABORT) {
        throw new RejectedExecutionException(definition.name() + " queue full");
      }
    };
  }
}
