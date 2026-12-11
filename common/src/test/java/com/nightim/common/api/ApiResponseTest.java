package com.nightim.common.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightim.common.error.CommonErrorCode;
import org.junit.jupiter.api.Test;

class ApiResponseTest {

  @Test
  void okResponseUsesSuccessCode() {
    ApiResponse<String> response = ApiResponse.ok("payload");

    assertThat(response.code()).isEqualTo(ApiResponse.SUCCESS_CODE);
    assertThat(response.message()).isEqualTo("OK");
    assertThat(response.data()).isEqualTo("payload");
    assertThat(response.requestId()).isNull();
    assertThat(response.success()).isTrue();
  }

  @Test
  void okResponseCarriesRequestId() {
    ApiResponse<String> response = ApiResponse.ok("payload", "req-1");

    assertThat(response.requestId()).isEqualTo("req-1");
  }

  @Test
  void failureResponseUsesErrorCode() {
    ApiResponse<Void> response = ApiResponse.failure(CommonErrorCode.INVALID_ARGUMENT);

    assertThat(response.code()).isEqualTo(40001);
    assertThat(response.message()).isEqualTo("参数非法");
    assertThat(response.data()).isNull();
    assertThat(response.success()).isFalse();
  }

  @Test
  void failureResponseKeepsCustomMessageAndRequestId() {
    ApiResponse<Void> response = ApiResponse.failure(CommonErrorCode.FORBIDDEN, "无权访问该会话", "req-2");

    assertThat(response.code()).isEqualTo(40301);
    assertThat(response.message()).isEqualTo("无权访问该会话");
    assertThat(response.requestId()).isEqualTo("req-2");
  }

  @Test
  void messageMustNotBeNull() {
    assertThatThrownBy(() -> new ApiResponse<>(0, null, null, null))
        .isInstanceOf(NullPointerException.class);
  }
}
