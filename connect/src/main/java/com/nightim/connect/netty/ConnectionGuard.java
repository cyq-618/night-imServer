package com.nightim.connect.netty;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** 未认证连接与握手频率限制。目的是防止只握手不鉴权占满连接； 计数按 IP 维度，认证成功后立即释放未认证名额。 */
public class ConnectionGuard {

  private static final int CLEANUP_THRESHOLD = 10_000;

  private final int maxUnauthenticatedPerIp;
  private final int handshakeRatePerSecond;
  private final ConcurrentHashMap<String, AtomicInteger> unauthenticated =
      new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, Window> handshakeWindows = new ConcurrentHashMap<>();

  /** 创建限流守卫；handshakeRatePerSecond <= 0 表示关闭按 IP 握手限流，maxUnauthenticatedPerIp 至少 1。 */
  public ConnectionGuard(int maxUnauthenticatedPerIp, int handshakeRatePerSecond) {
    this.maxUnauthenticatedPerIp = Math.max(1, maxUnauthenticatedPerIp);
    this.handshakeRatePerSecond = handshakeRatePerSecond;
  }

  /**
   * 按 IP 占用一个未认证名额；达到上限返回 false，ip 为空直接放行。 用 compute 原子化，避免 release 移除映射后并发 acquire 在孤儿计数器上自增导致的漏计。
   */
  public boolean tryAcquireUnauthenticated(String ip) {
    if (ip == null) {
      return true;
    }
    AtomicBoolean allowed = new AtomicBoolean();
    unauthenticated.compute(
        ip,
        (key, existing) -> {
          int current = existing == null ? 0 : existing.get();
          if (current >= maxUnauthenticatedPerIp) {
            return existing;
          }
          allowed.set(true);
          if (existing == null) {
            return new AtomicInteger(1);
          }
          existing.incrementAndGet();
          return existing;
        });
    return allowed.get();
  }

  /** 归还未认证名额，计数减到 0 时移除该 IP 条目。 */
  public void releaseUnauthenticated(String ip) {
    if (ip == null) {
      return;
    }
    unauthenticated.computeIfPresent(
        ip, (key, counter) -> counter.decrementAndGet() <= 0 ? null : counter);
  }

  /** 固定窗口按 IP 限制握手频率；handshakeRatePerSecond <= 0 时直接放行。 */
  public boolean tryHandshake(String ip) {
    if (handshakeRatePerSecond <= 0 || ip == null) {
      return true;
    }
    long currentSecond = System.currentTimeMillis() / 1000;
    AtomicBoolean acquired = new AtomicBoolean();
    handshakeWindows.compute(
        ip,
        (key, window) -> {
          if (window == null || window.second() != currentSecond) {
            acquired.set(true);
            return new Window(currentSecond, 1);
          }
          if (window.count() >= handshakeRatePerSecond) {
            acquired.set(false);
            return window;
          }
          acquired.set(true);
          return new Window(currentSecond, window.count() + 1);
        });
    if (handshakeWindows.size() > CLEANUP_THRESHOLD) {
      handshakeWindows.entrySet().removeIf(entry -> entry.getValue().second() < currentSecond - 1);
    }
    return acquired.get();
  }

  /** 某 IP 在当前秒内的握手窗口。 */
  private record Window(
      /** 秒级时间戳。 */
      long second,
      /** 该秒内已握手次数。 */
      int count) {}
}
