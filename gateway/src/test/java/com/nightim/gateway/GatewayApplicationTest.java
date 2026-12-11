package com.nightim.gateway;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nightim.gateway.auth.JwtService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class GatewayApplicationTest {

  @Autowired private MockMvc mockMvc;

  @Autowired private JwtService jwtService;

  @Test
  void pingReturnsUnifiedResponse() throws Exception {
    mockMvc
        .perform(get("/api/v1/ping"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("OK"))
        .andExpect(jsonPath("$.data").value("pong"));
  }

  @Test
  void pingPropagatesRequestId() throws Exception {
    mockMvc
        .perform(get("/api/v1/ping").header("X-Request-Id", "req-1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.requestId").value("req-1"));
  }

  @Test
  void protectedPathWithoutTokenReturns401() throws Exception {
    mockMvc
        .perform(get("/api/v1/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value(40101));
  }

  @Test
  void meReturnsTokenIdentity() throws Exception {
    String token = jwtService.issueAccessToken(7L, 1L, 11L, "dev-1", List.of("ADMIN"));

    mockMvc
        .perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.userId").value(7))
        .andExpect(jsonPath("$.data.tenantId").value(1))
        .andExpect(jsonPath("$.data.memberId").value(11))
        .andExpect(jsonPath("$.data.deviceId").value("dev-1"))
        .andExpect(jsonPath("$.data.roles[0]").value("ADMIN"));
  }

  @Test
  void unknownPathWithTokenReturnsUnifiedNotFound() throws Exception {
    String token = jwtService.issueAccessToken(1L, 1L, 1L, "dev-1", List.of());

    mockMvc
        .perform(get("/api/v1/unknown").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(40400))
        .andExpect(jsonPath("$.message").value("资源不存在"));
  }

  @Test
  void invalidTokenReturns401() throws Exception {
    mockMvc
        .perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value(40103));
  }

  @Test
  void healthEndpointIsUp() throws Exception {
    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }

  @Test
  void prometheusEndpointIsExposed() throws Exception {
    mockMvc
        .perform(get("/actuator/prometheus"))
        .andExpect(status().isOk())
        .andExpect(content().string(containsString("jvm_memory_used_bytes")));
  }
}
