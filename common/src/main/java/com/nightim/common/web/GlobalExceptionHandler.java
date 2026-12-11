package com.nightim.common.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * HTTP 接口的统一异常出口。约束：
 *
 * <ul>
 *   <li>错误码前三位即 HTTP 状态码（如 40101 → 401），不做第二套映射表。
 *   <li>只返回业务语义信息，不把异常栈和内部细节透给客户端。
 *   <li>日志只记录请求元信息，不记录请求体、token 等敏感内容。
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  /** 业务异常按错误码前三位映射 HTTP 状态，5xx 记 error 日志，不返回异常栈。 */
  @ExceptionHandler(BusinessException.class)
  public ResponseEntity<ApiResponse<Void>> handleBusinessException(
      BusinessException ex, HttpServletRequest request) {
    ErrorCode errorCode = ex.errorCode();
    HttpStatus status = resolveHttpStatus(errorCode);
    String requestId = requestIdOf(request);
    if (status.is5xxServerError()) {
      log.error(
          "Business exception: requestId={}, method={}, path={}, code={}",
          requestId,
          request.getMethod(),
          request.getRequestURI(),
          errorCode.code(),
          ex);
    } else {
      log.warn(
          "Business exception: requestId={}, method={}, path={}, code={}, message={}",
          requestId,
          request.getMethod(),
          request.getRequestURI(),
          errorCode.code(),
          ex.getMessage());
    }
    return buildResponse(status, ApiResponse.failure(errorCode, ex.getMessage(), requestId));
  }

  /** 参数校验或请求体解析失败统一返回 40001，不暴露具体解析错误。 */
  @ExceptionHandler({
    MethodArgumentNotValidException.class,
    BindException.class,
    MissingServletRequestParameterException.class,
    HttpMessageNotReadableException.class
  })
  public ResponseEntity<ApiResponse<Void>> handleBadRequest(
      Exception ex, HttpServletRequest request) {
    String requestId = requestIdOf(request);
    log.warn(
        "Bad request: requestId={}, method={}, path={}, type={}",
        requestId,
        request.getMethod(),
        request.getRequestURI(),
        ex.getClass().getSimpleName());
    return buildResponse(
        HttpStatus.BAD_REQUEST,
        ApiResponse.failure(
            CommonErrorCode.INVALID_ARGUMENT,
            CommonErrorCode.INVALID_ARGUMENT.message(),
            requestId));
  }

  /** 路由或静态资源不存在时返回 40400。 */
  @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
  public ResponseEntity<ApiResponse<Void>> handleNotFound(
      Exception ex, HttpServletRequest request) {
    String requestId = requestIdOf(request);
    log.warn(
        "Resource not found: requestId={}, method={}, path={}",
        requestId,
        request.getMethod(),
        request.getRequestURI());
    return buildResponse(
        HttpStatus.NOT_FOUND,
        ApiResponse.failure(HttpErrorCode.NOT_FOUND, HttpErrorCode.NOT_FOUND.message(), requestId));
  }

  /** 请求方法不被支持时返回 40500。 */
  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<ApiResponse<Void>> handleMethodNotAllowed(
      HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
    String requestId = requestIdOf(request);
    log.warn(
        "Method not allowed: requestId={}, method={}, path={}",
        requestId,
        request.getMethod(),
        request.getRequestURI());
    return buildResponse(
        HttpStatus.METHOD_NOT_ALLOWED,
        ApiResponse.failure(
            HttpErrorCode.METHOD_NOT_ALLOWED,
            HttpErrorCode.METHOD_NOT_ALLOWED.message(),
            requestId));
  }

  /** 未预期异常兜底：记录 error 日志并返回 50001，隐藏内部细节。 */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ApiResponse<Void>> handleUnexpected(
      Exception ex, HttpServletRequest request) {
    String requestId = requestIdOf(request);
    log.error(
        "Unhandled exception: requestId={}, method={}, path={}",
        requestId,
        request.getMethod(),
        request.getRequestURI(),
        ex);
    return buildResponse(
        HttpStatus.INTERNAL_SERVER_ERROR,
        ApiResponse.failure(
            CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.message(), requestId));
  }

  /** 错误码前三位即 HTTP 状态码；非法或非错误区间统一按 500 处理。 */
  private static HttpStatus resolveHttpStatus(ErrorCode errorCode) {
    HttpStatus status = HttpStatus.resolve(errorCode.code() / 100);
    return status != null && status.isError() ? status : HttpStatus.INTERNAL_SERVER_ERROR;
  }

  /** 构造响应；限流错误附加 Retry-After 默认值。 */
  private static ResponseEntity<ApiResponse<Void>> buildResponse(
      HttpStatus status, ApiResponse<Void> body) {
    HttpHeaders headers = new HttpHeaders();
    if (status == HttpStatus.TOO_MANY_REQUESTS) {
      // 限流实现接入后改为携带具体退避时长；先给客户端一个可依赖的默认值。
      headers.set(HttpHeaders.RETRY_AFTER, "1");
    }
    return ResponseEntity.status(status).headers(headers).body(body);
  }

  /** 取当前请求的链路标识，没有时返回 null。 */
  private static String requestIdOf(HttpServletRequest request) {
    return RequestIdFilter.current(request);
  }
}
