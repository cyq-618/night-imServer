package com.nightim.common.executor;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/** 线程池目录：按定义创建、按名称获取，并在停机时按各自等待时间关闭。 只治理本进程自建线程池，不接管 Netty EventLoop 或 RocketMQ 内部线程。 */
public final class ExecutorRegistry implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(ExecutorRegistry.class);

  private final Map<String, ExecutorDefinition> definitions;
  private final Map<String, ThreadPoolExecutor> executors;
  private final Map<String, Counter> failedCounters;
  private volatile boolean running;

  public ExecutorRegistry(Collection<ExecutorDefinition> definitions, MeterRegistry registry) {

    if (definitions == null || definitions.isEmpty()) {
      throw new IllegalArgumentException("executor definitions must not be empty");
    }

    Map<String, ExecutorDefinition> definitionMap = new LinkedHashMap<>();

    for (ExecutorDefinition definition : definitions) {

      if (definition == null) {
        throw new IllegalArgumentException("executor definition must not be null");
      }

      if (definitionMap.putIfAbsent(definition.name(), definition) != null) {
        throw new IllegalArgumentException("duplicate executor name: " + definition.name());
      }
    }

    Map<String, ThreadPoolExecutor> executorMap = new LinkedHashMap<>();
    // 线程池的创建，生命周期交由 ExecutorRegistry 管理
    definitionMap
        .values()
        .forEach(
            definition ->
                executorMap.put(definition.name(), ExecutorFactory.create(definition, registry)));

    this.definitions = Collections.unmodifiableMap(definitionMap);
    this.executors = Collections.unmodifiableMap(executorMap);

    Map<String, Counter> counterMap = new LinkedHashMap<>();
    definitionMap
        .keySet()
        .forEach(
            name ->
                counterMap.put(
                    name,
                    Counter.builder("nightim.executor.failed")
                        .description("Failed tasks by managed executor")
                        .tag("pool", name)
                        .register(registry)));
    this.failedCounters = Collections.unmodifiableMap(counterMap);

    definitionMap
        .values()
        .forEach(
            definition ->
                log.info(
                    "Managed executor: name={}, core={}, max={}, queue={}, rejection={}",
                    definition.name(),
                    definition.coreSize(),
                    definition.maxSize(),
                    definition.queueCapacity(),
                    definition.rejectionPolicy()));
  }

  /** 按名称获取受管线程池；未知名称直接失败，避免误用未治理的池。 */
  public ExecutorService get(String name) {
    ThreadPoolExecutor executor = executors.get(name);
    if (executor == null) {
      throw new IllegalArgumentException("unknown executor: " + name);
    }
    return executor;
  }

  /** 返回带 MDC 传播的 Executor 视图；任务异常统一计数，避免线程池被未捕获异常打断。 */
  public Executor executor(String name) {
    ExecutorService delegate = get(name);
    Counter failed = failedCounters.get(name);
    return task ->
        delegate.execute(
            MdcTaskDecorator.wrap(
                task,
                error -> {
                  failed.increment();
                  log.error("Task failed in executor {}: ", name, error);
                }));
  }

  /** 返回全部受管线程池名称，供启动日志与诊断使用。 */
  public Set<String> names() {
    return executors.keySet();
  }

  @Override
  public void start() {
    running = true;
  }

  @Override
  public void stop() {
    running = false;
    executors.forEach(this::shutdown);
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  /** 尽早启动、最后停止，确保 Web/gRPC 入口先关闭后再停业务线程池。 */
  @Override
  public int getPhase() {
    return Integer.MIN_VALUE;
  }

  /** 先拒绝新任务，再在定义的时间内等待在途任务，超时后强制关闭。 */
  private void shutdown(String name, ThreadPoolExecutor executor) {
    executor.shutdown();
    try {
      long awaitSeconds = definitions.get(name).awaitTerminationSeconds();
      if (!executor.awaitTermination(awaitSeconds, TimeUnit.SECONDS)) {
        executor.shutdownNow();
      }
    } catch (InterruptedException e) {
      executor.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }
}
