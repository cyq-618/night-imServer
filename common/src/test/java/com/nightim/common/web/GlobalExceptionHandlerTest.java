package com.nightim.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.NoHandlerFoundException;

class GlobalExceptionHandlerTest {

  private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

  @Test
  void businessExceptionUsesHttpStatusFromErrorCode() {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/login");
    request.addHeader("X-Request-Id", "req-1");

    ResponseEntity<ApiResponse<Void>> response =
        handler.handleBusinessException(
            new BusinessException(CommonErrorCode.UNAUTHENTICATED), request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().code()).isEqualTo(40101);
    assertThat(response.getBody().requestId()).isEqualTo("req-1");
  }

  @Test
  void rateLimitedSetsRetryAfter() {
    ResponseEntity<ApiResponse<Void>> response =
        handler.handleBusinessException(
            new BusinessException(CommonErrorCode.RATE_LIMITED), new MockHttpServletRequest());

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
  }

  @Test
  void unexpectedExceptionDoesNotLeakInternalMessage() {
    ResponseEntity<ApiResponse<Void>> response =
        handler.handleUnexpected(
            new IllegalStateException("db password leaked"), new MockHttpServletRequest());

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().code()).isEqualTo(50001);
    assertThat(response.getBody().message()).isEqualTo(CommonErrorCode.INTERNAL_ERROR.message());
    assertThat(response.getBody().message()).doesNotContain("password");
  }

  @Test
  void unknownPathUsesTransportNotFoundCode() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/missing");

    ResponseEntity<ApiResponse<Void>> response =
        handler.handleNotFound(
            new NoHandlerFoundException("GET", "/api/v1/missing", new HttpHeaders()), request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().code()).isEqualTo(40400);
    assertThat(response.getBody().message()).isEqualTo("资源不存在");
  }
}
