package com.nightim.gateway.ratelimit;

import java.util.concurrent.ConcurrentHashMap;

/** 单进程固定窗口计数器。窗口到期后重新计数；key 数量有上限， 达到上限时先清理过期窗口，仍满则对新 key 放行，避免限流器本身成为内存风险。 */
public final class FixedWindowRateLimiter {

  /** 限流判定结果。 */
  public record Decision(
      /** 是否放行。 */
      boolean allowed,
      /** 建议重试秒数。 */
      long retryAfterSeconds) {

    /** 构造放行结果。 */
    static Decision permit() {
      return new Decision(true, 0);
    }

    /** 构造拒绝结果。 */
    static Decision denied(long retryAfterSeconds) {
      return new Decision(false, retryAfterSeconds);
    }
  }

  /** 固定窗口计数。 */
  private record Window(
      /** 窗口起始毫秒。 */
      long startMillis,
      /** 窗口内计数。 */
      int count) {}

  private final long windowMillis;
  private final int limit;
  private final int maxKeys;
  private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

  /** 创建固定窗口限流器。 */
  public FixedWindowRateLimiter(long windowMillis, int limit, int maxKeys) {
    this.windowMillis = windowMillis;
    this.limit = limit;
    this.maxKeys = maxKeys;
  }

  /** 窗口内计数未超限放行，超限返回建议重试秒数；key 满载时优先清理过期窗口。 */
  public Decision tryAcquire(String key) {
    long now = System.currentTimeMillis();
    if (windows.size() >= maxKeys) {
      windows.entrySet().removeIf(entry -> now - entry.getValue().startMillis() >= windowMillis);
      if (windows.size() >= maxKeys && !windows.containsKey(key)) {
        return Decision.permit();
      }
    }
    Window updated =
        windows.compute(
            key,
            (ignored, current) -> {
              if (current == null || now - current.startMillis() >= windowMillis) {
                return new Window(now, 1);
              }
              return new Window(current.startMillis(), current.count() + 1);
            });
    if (updated.count() <= limit) {
      return Decision.permit();
    }
    long remainingMillis = windowMillis - (now - updated.startMillis());
    return Decision.denied(Math.max(1, (remainingMillis + 999) / 1000));
  }
}
