package com.nightim.common.executor;

/** 单个线程池的不可变定义：名称、并发度、队列容量、拒绝策略与停机等待时间。 */
public record ExecutorDefinition(
    String name,
    int coreSize,
    int maxSize,
    int queueCapacity,
    RejectionPolicy rejectionPolicy,
    long awaitTerminationSeconds) {

  public ExecutorDefinition {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("executor name must not be blank");
    }
    if (coreSize <= 0 || maxSize < coreSize) {
      throw new IllegalArgumentException("invalid executor size: " + name);
    }
    if (queueCapacity <= 0) {
      throw new IllegalArgumentException("executor queue capacity must be positive: " + name);
    }
    if (rejectionPolicy == null) {
      throw new IllegalArgumentException("executor rejection policy must not be null: " + name);
    }
    if (awaitTerminationSeconds < 0) {
      throw new IllegalArgumentException(
          "executor await termination must not be negative: " + name);
    }
  }

  /** 队列满或停机后的拒绝语义。 */
  public enum RejectionPolicy {
    /** 计数后抛出 RejectedExecutionException，由调用方决定降级。 */
    ABORT,
    /** 计数后静默丢弃，适用于可降级任务。 */
    DISCARD
  }
}
