package com.nightim.gateway.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.web.RequestIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Bearer access token 鉴权。受保护路径缺失/无效 token 直接返回统一错误体； 通过后把身份写入 ThreadLocal，finally 必须清理。 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

  private static final String BEARER_PREFIX = "Bearer ";
  private static final List<String> PUBLIC_PREFIXES = List.of("/api/v1/auth/", "/actuator/");
  private static final List<String> PUBLIC_PATHS = List.of("/api/v1/ping", "/error");

  private final JwtService jwtService;
  private final ObjectMapper objectMapper;

  /** 创建 JWT 鉴权过滤器。 */
  public JwtAuthenticationFilter(JwtService jwtService, ObjectMapper objectMapper) {
    this.jwtService = jwtService;
    this.objectMapper = objectMapper;
  }

  /** 公开路径直接放行；其余路径校验 Bearer token 并写入身份上下文，失败返回统一错误体后清理。 */
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    if (isPublic(request)) {
      filterChain.doFilter(request, response);
      return;
    }
    String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
      log.warn(
          "Auth rejected: no token, path={}, ip={}, ua={}",
          request.getRequestURI(),
          request.getRemoteAddr(),
          request.getHeader("User-Agent"));
      writeError(request, response, CommonErrorCode.UNAUTHENTICATED);
      return;
    }
    try {
      AuthContext context =
          jwtService.parseAccessToken(authorization.substring(BEARER_PREFIX.length()));
      AuthContextHolder.set(context);
      filterChain.doFilter(request, response);
    } catch (BusinessException e) {
      log.warn(
          "Auth rejected: code={}, path={}, ip={}, ua={}",
          e.errorCode().code(),
          request.getRequestURI(),
          request.getRemoteAddr(),
          request.getHeader("User-Agent"));
      writeError(request, response, e.errorCode());
    } finally {
      AuthContextHolder.clear();
    }
  }

  /** 预检请求、ping/error 与认证/监控前缀视为公开，无需鉴权。 */
  private static boolean isPublic(HttpServletRequest request) {
    if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
      return true;
    }
    String path = request.getRequestURI();
    return PUBLIC_PATHS.contains(path) || PUBLIC_PREFIXES.stream().anyMatch(path::startsWith);
  }

  /** 写出统一失败响应体。 */
  private void writeError(
      HttpServletRequest request, HttpServletResponse response, ErrorCode errorCode)
      throws IOException {
    response.setStatus(errorCode.code() / 100);
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    objectMapper.writeValue(
        response.getWriter(),
        ApiResponse.failure(errorCode, errorCode.message(), RequestIdFilter.current(request)));
  }
}
