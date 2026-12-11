package com.nightim.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FixedWindowRateLimiterTest {

  @Test
  void deniesAfterLimitWithinWindow() {
    FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(60_000L, 2, 100);

    assertThat(limiter.tryAcquire("k").allowed()).isTrue();
    assertThat(limiter.tryAcquire("k").allowed()).isTrue();
    FixedWindowRateLimiter.Decision denied = limiter.tryAcquire("k");

    assertThat(denied.allowed()).isFalse();
    assertThat(denied.retryAfterSeconds()).isPositive();
  }

  @Test
  void countsKeysIndependently() {
    FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(60_000L, 1, 100);

    assertThat(limiter.tryAcquire("a").allowed()).isTrue();
    assertThat(limiter.tryAcquire("b").allowed()).isTrue();
    assertThat(limiter.tryAcquire("a").allowed()).isFalse();
  }

  @Test
  void allowsNewKeysWhenCapacityReached() {
    FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(60_000L, 1, 1);

    assertThat(limiter.tryAcquire("a").allowed()).isTrue();
    // 达到 key 上限后对新 key 放行，限流器不能成为内存放大点。
    assertThat(limiter.tryAcquire("b").allowed()).isTrue();
  }
}
