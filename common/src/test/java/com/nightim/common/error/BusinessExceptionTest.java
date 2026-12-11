package com.nightim.common.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BusinessExceptionTest {

  @Test
  void exposesErrorCodeAndDefaultMessage() {
    BusinessException exception = new BusinessException(CommonErrorCode.INVALID_ARGUMENT);

    assertThat(exception.errorCode()).isEqualTo(CommonErrorCode.INVALID_ARGUMENT);
    assertThat(exception.getMessage()).isEqualTo("参数非法");
    assertThat(exception.retryable()).isFalse();
  }

  @Test
  void retryableFollowsErrorCode() {
    BusinessException exception = new BusinessException(CommonErrorCode.RATE_LIMITED);

    assertThat(exception.retryable()).isTrue();
  }

  @Test
  void rejectsNullErrorCode() {
    assertThatThrownBy(() -> new BusinessException(null)).isInstanceOf(NullPointerException.class);
  }
}
