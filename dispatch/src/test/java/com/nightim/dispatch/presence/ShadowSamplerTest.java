package com.nightim.dispatch.presence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ShadowSamplerTest {

  @Test
  void boundariesNeverOrAlwaysSample() {
    assertThat(ShadowSampler.sampled(1L, 2L, 0)).isFalse();
    assertThat(ShadowSampler.sampled(1L, 2L, -5)).isFalse();
    assertThat(ShadowSampler.sampled(1L, 2L, 1000)).isTrue();
    assertThat(ShadowSampler.sampled(1L, 2L, 2000)).isTrue();
  }

  @Test
  void samplingIsDeterministicForTenantMemberPair() {
    boolean first = ShadowSampler.sampled(1L, 42L, 500);
    for (int i = 0; i < 20; i++) {
      assertThat(ShadowSampler.sampled(1L, 42L, 500)).isEqualTo(first);
    }
    assertThat(ShadowSampler.sampled(1L, 42L, 0)).isFalse();
  }

  @Test
  void samplesRoughlyPermilleFraction() {
    int sampled = 0;
    for (long memberId = 1; memberId <= 2000; memberId++) {
      if (ShadowSampler.sampled(9L, memberId, 100)) {
        sampled++;
      }
    }
    assertThat(sampled).isBetween(100, 300);
  }
}
