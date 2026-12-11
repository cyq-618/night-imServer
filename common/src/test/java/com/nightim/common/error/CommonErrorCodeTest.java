package com.nightim.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class CommonErrorCodeTest {

  @Test
  void codesAreUnique() {
    Set<Integer> codes =
        Arrays.stream(CommonErrorCode.values())
            .map(CommonErrorCode::code)
            .collect(Collectors.toSet());

    assertThat(codes).hasSize(CommonErrorCode.values().length);
  }

  @Test
  void onlyTransientErrorsAreRetryable() {
    assertThat(CommonErrorCode.RATE_LIMITED.retryable()).isTrue();
    assertThat(CommonErrorCode.INTERNAL_ERROR.retryable()).isTrue();
    assertThat(CommonErrorCode.SERVICE_UNAVAILABLE.retryable()).isTrue();
    assertThat(CommonErrorCode.INVALID_ARGUMENT.retryable()).isFalse();
    assertThat(CommonErrorCode.FORBIDDEN.retryable()).isFalse();
  }
}
