package com.nightim.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 请求链路标识：优先沿用调用方传入的 X-Request-Id，缺失或非法时生成 UUID。 标识同时写入响应头与 MDC，Gateway/Core/Message 的日志和跨服务调用靠它串联。
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Request-Id";
  public static final String MDC_KEY = "requestId";
  public static final String ATTRIBUTE = RequestIdFilter.class.getName() + ".requestId";

  private static final int MAX_LENGTH = 64;

  /** 只接受可安全写入日志与响应头的字符，避免换行等日志注入。 */
  private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._:-]+");

  /** 解析或生成链路标识，写入请求属性、响应头与 MDC，请求结束后清理 MDC。 */
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String requestId = resolveOrCreate(request.getHeader(HEADER));
    request.setAttribute(ATTRIBUTE, requestId);
    response.setHeader(HEADER, requestId);
    MDC.put(MDC_KEY, requestId);
    try {
      filterChain.doFilter(request, response);
    } finally {
      MDC.remove(MDC_KEY);
    }
  }

  /** 当前请求的链路标识。没有经过过滤器（如直接调用异常处理）时回退到请求头。 */
  public static String current(HttpServletRequest request) {
    Object value = request.getAttribute(ATTRIBUTE);
    if (value instanceof String requestId) {
      return requestId;
    }
    String header = request.getHeader(HEADER);
    return header == null || header.isBlank() ? null : header;
  }

  /** 校验候选标识（长度≤64 且仅安全字符），不合法时生成 UUID。 */
  static String resolveOrCreate(String candidate) {
    if (candidate != null) {
      String trimmed = candidate.trim();
      if (!trimmed.isEmpty() && trimmed.length() <= MAX_LENGTH && SAFE.matcher(trimmed).matches()) {
        return trimmed;
      }
    }
    return UUID.randomUUID().toString();
  }
}
