package com.nightim.connect.netty;

/** 单连接发送令牌桶。容量等于每秒额度，允许短突发；超限时给出 retry_after_ms。 */
final class SendRateLimiter {

  private final double permitsPerSecond;
  private final double capacity;
  private double tokens;
  private long lastRefillNanos;

  /** 创建令牌桶，容量等于每秒额度。 */
  SendRateLimiter(int permitsPerSecond) {
    this.permitsPerSecond = Math.max(1, permitsPerSecond);
    this.capacity = this.permitsPerSecond;
    this.tokens = this.capacity;
    this.lastRefillNanos = System.nanoTime();
  }

  /** 先按时间补充令牌，取到令牌返回 true，否则 false。 */
  synchronized boolean tryAcquire() {
    refill();
    if (tokens >= 1.0d) {
      tokens -= 1.0d;
      return true;
    }
    return false;
  }

  /** 返回需等待的毫秒数，令牌充足时为 0。 */
  synchronized long retryAfterMillis() {
    refill();
    if (tokens >= 1.0d) {
      return 0L;
    }
    return (long) Math.ceil((1.0d - tokens) / permitsPerSecond * 1000.0d);
  }

  /** 按经过时间补充令牌并更新补充时刻。 */
  private void refill() {
    long now = System.nanoTime();
    double refill = (now - lastRefillNanos) / 1_000_000_000.0d * permitsPerSecond;
    tokens = Math.min(capacity, tokens + refill);
    lastRefillNanos = now;
  }
}
