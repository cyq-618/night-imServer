package com.nightim.gateway.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.web.RequestIdFilter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gateway 第一道限流：
 *
 * <ul>
 *   <li>/api/v1/auth/ 下按 IP 每分钟计数，挡住登录爆破与刷新令牌试探；
 *   <li>其他 /api/v1/ 接口按 IP 每秒计数，挡住单机高频刷接口。
 * </ul>
 *
 * 客户端 IP 优先取 X-Forwarded-For / X-Real-IP，前提是 Gateway 只经可信 LB 暴露； 直接对公网开放时这两个头可被伪造，需要在上层清洗。
 */
public class RateLimitFilter extends OncePerRequestFilter {

  private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

  private static final String LOGIN_PATH_PREFIX = "/api/v1/auth/";
  private static final String API_PATH_PREFIX = "/api/v1/";
  private static final String PING_PATH = "/api/v1/ping";
  private static final String FORWARDED_FOR_HEADER = "X-Forwarded-For";
  private static final String REAL_IP_HEADER = "X-Real-IP";
  private static final long REDIS_RETRY_BACKOFF_MILLIS = 30_000L;

  private final boolean enabled;
  private final FixedWindowRateLimiter loginLimiter;
  private final FixedWindowRateLimiter apiLimiter;
  private final RedisFixedWindowRateLimiter distributedLoginLimiter;
  private final RedisFixedWindowRateLimiter distributedApiLimiter;
  private final ObjectMapper objectMapper;
  private final Counter loginLimited;
  private final Counter apiLimited;
  private final Counter redisFailures;
  private final Set<String> trustedProxies;
  private volatile long redisRetryAt;

  /** 创建仅本机限流的过滤器。 */
  public RateLimitFilter(
      RateLimitProperties properties, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
    this(properties, objectMapper, meterRegistry, null);
  }

  /** 创建可选用 Redis 全局限流的过滤器。 */
  public RateLimitFilter(
      RateLimitProperties properties,
      ObjectMapper objectMapper,
      MeterRegistry meterRegistry,
      StringRedisTemplate redisTemplate) {
    this.enabled = properties.enabledOrDefault();
    this.loginLimiter =
        new FixedWindowRateLimiter(60_000L, properties.loginPerMinutePerIp(), properties.maxKeys());
    this.apiLimiter =
        new FixedWindowRateLimiter(1_000L, properties.apiPerSecondPerIp(), properties.maxKeys());
    boolean distributed = properties.distributedEnabledOrDefault() && redisTemplate != null;
    this.distributedLoginLimiter =
        distributed
            ? new RedisFixedWindowRateLimiter(
                redisTemplate, 60_000L, properties.loginPerMinutePerIp())
            : null;
    this.distributedApiLimiter =
        distributed
            ? new RedisFixedWindowRateLimiter(redisTemplate, 1_000L, properties.apiPerSecondPerIp())
            : null;
    this.objectMapper = objectMapper;
    this.loginLimited =
        Counter.builder("nightim.gateway.rate.limited")
            .tag("scope", "login")
            .description("Gateway 登录类接口限流拒绝数")
            .register(meterRegistry);
    this.apiLimited =
        Counter.builder("nightim.gateway.rate.limited")
            .tag("scope", "api")
            .description("Gateway 通用接口限流拒绝数")
            .register(meterRegistry);
    this.redisFailures =
        Counter.builder("nightim.gateway.rate.limit.redis.failures")
            .description("Redis 全局限流不可用、回退本机限流的次数")
            .register(meterRegistry);
    this.trustedProxies = normalize(properties.trustedProxies());
  }

  /** 非 API 请求、预检与 ping 不计数；未启用限流时整体跳过。 */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    if (!enabled || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
      return true;
    }
    String path = request.getRequestURI();
    return !path.startsWith(API_PATH_PREFIX) || PING_PATH.equals(path);
  }

  /** 按路径区分登录/通用额度取令牌，拒绝时写 42901 与 Retry-After 并计数。 */
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    boolean login = request.getRequestURI().startsWith(LOGIN_PATH_PREFIX);
    String clientIp = clientIp(request);
    FixedWindowRateLimiter.Decision decision = tryAcquire(login, clientIp);
    if (!decision.allowed()) {
      if (login) {
        loginLimited.increment();
      } else {
        apiLimited.increment();
      }
      writeRejected(request, response, decision.retryAfterSeconds());
      return;
    }
    filterChain.doFilter(request, response);
  }

  /** 优先使用 Redis 做多实例共享计数；Redis 异常时退回本机计数， 30 秒内不再重试 Redis，避免每个请求都等超时。 */
  private FixedWindowRateLimiter.Decision tryAcquire(boolean login, String clientIp) {
    if (distributedLoginLimiter != null && System.currentTimeMillis() >= redisRetryAt) {
      try {
        return login
            ? distributedLoginLimiter.tryAcquire("nightim:ratelimit:login:" + clientIp)
            : distributedApiLimiter.tryAcquire("nightim:ratelimit:api:" + clientIp);
      } catch (RuntimeException e) {
        redisRetryAt = System.currentTimeMillis() + REDIS_RETRY_BACKOFF_MILLIS;
        redisFailures.increment();
        log.warn("Redis rate limiter unavailable, falling back to local: {}", e.toString());
      }
    }
    return login
        ? loginLimiter.tryAcquire("login:" + clientIp)
        : apiLimiter.tryAcquire("api:" + clientIp);
  }

  /** 输出统一限流错误体，并带上建议重试秒数。 */
  private void writeRejected(
      HttpServletRequest request, HttpServletResponse response, long retryAfterSeconds)
      throws IOException {
    response.setStatus(CommonErrorCode.RATE_LIMITED.code() / 100);
    response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    objectMapper.writeValue(
        response.getWriter(),
        ApiResponse.failure(
            CommonErrorCode.RATE_LIMITED,
            CommonErrorCode.RATE_LIMITED.message(),
            RequestIdFilter.current(request)));
  }

  /** 只有请求来自可信代理（LB/WAF）时才采信转发头；否则一律以 TCP 对端地址为准， 避免客户端直接伪造 X-Forwarded-For 绕过限流。 */
  private String clientIp(HttpServletRequest request) {
    String remoteAddr = request.getRemoteAddr();
    if (remoteAddr == null || remoteAddr.isBlank()) {
      remoteAddr = "unknown";
    }
    if (!trustedProxies.contains(remoteAddr)) {
      return remoteAddr;
    }
    String forwardedFor = request.getHeader(FORWARDED_FOR_HEADER);
    if (forwardedFor != null && !forwardedFor.isBlank()) {
      // 可信代理通常按 $proxy_add_x_forwarded_for 追加，真实客户端 IP 在最右侧；取最左会被客户端伪造值绕过限流。
      int comma = forwardedFor.lastIndexOf(',');
      String last = (comma >= 0 ? forwardedFor.substring(comma + 1) : forwardedFor).trim();
      if (!last.isEmpty()) {
        return last;
      }
    }
    String realIp = request.getHeader(REAL_IP_HEADER);
    if (realIp != null && !realIp.isBlank()) {
      return realIp.trim();
    }
    return remoteAddr;
  }

  /** 规范化可信代理列表并去空。 */
  private static Set<String> normalize(List<String> proxies) {
    Set<String> normalized = new LinkedHashSet<>();
    for (String proxy : proxies) {
      if (proxy != null && !proxy.isBlank()) {
        normalized.add(proxy.trim());
      }
    }
    return Set.copyOf(normalized);
  }
}
