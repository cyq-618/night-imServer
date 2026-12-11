package com.nightim.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Test
  void limitsLoginByClientIp() throws Exception {
    RateLimitFilter filter = filter(true, 2, 100);

    assertThat(statusOf(filter, loginRequest("1.1.1.1"))).isEqualTo(200);
    assertThat(statusOf(filter, loginRequest("1.1.1.1"))).isEqualTo(200);

    MockHttpServletResponse denied = new MockHttpServletResponse();
    filter.doFilter(loginRequest("1.1.1.1"), denied, (req, res) -> {});

    assertThat(denied.getStatus()).isEqualTo(429);
    assertThat(denied.getHeader(HttpHeaders.RETRY_AFTER)).isNotBlank();
    JsonNode body = objectMapper.readTree(denied.getContentAsString());
    assertThat(body.get("code").asInt()).isEqualTo(42901);
  }

  @Test
  void limitsGeneralApiByClientIp() throws Exception {
    RateLimitFilter filter = filter(true, 10, 2);

    assertThat(statusOf(filter, apiRequest("2.2.2.2"))).isEqualTo(200);
    assertThat(statusOf(filter, apiRequest("2.2.2.2"))).isEqualTo(200);
    assertThat(statusOf(filter, apiRequest("2.2.2.2"))).isEqualTo(429);
  }

  @Test
  void countsDifferentClientIpsIndependently() throws Exception {
    RateLimitFilter filter = filter(true, 1, 100);

    assertThat(statusOf(filter, loginRequest("3.3.3.3"))).isEqualTo(200);
    assertThat(statusOf(filter, loginRequest("3.3.3.3"))).isEqualTo(429);
    assertThat(statusOf(filter, loginRequest("4.4.4.4"))).isEqualTo(200);
  }

  @Test
  void skipsPingAndDisabledLimiter() throws Exception {
    RateLimitFilter filter = filter(true, 1, 1);
    MockHttpServletRequest ping = new MockHttpServletRequest("GET", "/api/v1/ping");
    ping.setRemoteAddr("5.5.5.5");
    assertThat(statusOf(filter, ping)).isEqualTo(200);
    assertThat(statusOf(filter, ping)).isEqualTo(200);

    RateLimitFilter disabled = filter(false, 1, 1);
    MockHttpServletRequest api = apiRequest("6.6.6.6");
    assertThat(statusOf(disabled, api)).isEqualTo(200);
    assertThat(statusOf(disabled, api)).isEqualTo(200);
  }

  @Test
  void fallsBackToLocalWhenRedisFails() throws Exception {
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    doThrow(new IllegalStateException("redis down"))
        .when(redis)
        .execute(any(RedisScript.class), anyList(), any());
    RateLimitFilter filter =
        new RateLimitFilter(
            new RateLimitProperties(true, 1, 100, 100, true, List.of()), objectMapper,
            new SimpleMeterRegistry(), redis);

    assertThat(statusOf(filter, loginRequest("7.7.7.7"))).isEqualTo(200);
    assertThat(statusOf(filter, loginRequest("7.7.7.7"))).isEqualTo(429);
  }

  @Test
  void honorsForwardedForOnlyFromTrustedProxy() throws Exception {
    RateLimitFilter filter = filterWithProxies("10.0.0.1");

    assertThat(statusOf(filter, proxiedLogin("10.0.0.1", "3.3.3.3"))).isEqualTo(200);
    assertThat(statusOf(filter, proxiedLogin("10.0.0.1", "3.3.3.3"))).isEqualTo(429);
    assertThat(statusOf(filter, proxiedLogin("10.0.0.1", "4.4.4.4"))).isEqualTo(200);
  }

  @Test
  void ignoresForwardedForFromUntrustedPeer() throws Exception {
    RateLimitFilter filter = filterWithProxies("10.0.0.1");

    assertThat(statusOf(filter, proxiedLogin("10.0.0.2", "3.3.3.3"))).isEqualTo(200);
    assertThat(statusOf(filter, proxiedLogin("10.0.0.2", "4.4.4.4"))).isEqualTo(429);
  }

  private RateLimitFilter filterWithProxies(String... proxies) {
    return new RateLimitFilter(
        new RateLimitProperties(true, 1, 100, 100, false, List.of(proxies)),
        objectMapper,
        new SimpleMeterRegistry());
  }

  private RateLimitFilter filter(boolean enabled, int loginLimit, int apiLimit) {
    return new RateLimitFilter(
        new RateLimitProperties(enabled, loginLimit, apiLimit, 100, false, List.of()),
        objectMapper,
        new SimpleMeterRegistry());
  }

  private static MockHttpServletRequest loginRequest(String clientIp) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
    request.setRemoteAddr(clientIp);
    return request;
  }

  private static MockHttpServletRequest proxiedLogin(String remoteAddr, String clientIp) {
    MockHttpServletRequest request = loginRequest(remoteAddr);
    request.addHeader("X-Forwarded-For", clientIp);
    return request;
  }

  private static MockHttpServletRequest apiRequest(String clientIp) {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
    request.setRemoteAddr(clientIp);
    return request;
  }

  private static int statusOf(RateLimitFilter filter, MockHttpServletRequest request)
      throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, (req, res) -> {});
    return response.getStatus();
  }
}
