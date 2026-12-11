package com.nightim.gateway.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 限流过滤器排在请求 ID 之后、鉴权之前：即使未认证也能先挡住高频来源。 */
@Configuration
public class RateLimitConfiguration {

  /** 注册限流过滤器于请求 ID 之后、鉴权之前，Redis 模板缺失时自动退回本机限流。 */
  @Bean
  public FilterRegistrationBean<RateLimitFilter> rateLimitFilter(
      RateLimitProperties properties,
      ObjectMapper objectMapper,
      MeterRegistry meterRegistry,
      ObjectProvider<StringRedisTemplate> redisTemplate) {
    FilterRegistrationBean<RateLimitFilter> registration =
        new FilterRegistrationBean<>(
            new RateLimitFilter(
                properties, objectMapper, meterRegistry, redisTemplate.getIfAvailable()));
    registration.addUrlPatterns("/*");
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
    return registration;
  }
}
