package com.nightim.common.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PerfTraceTest {

  @Test
  void disabledAndEmptyKeysNeverSample() {
    assertThat(PerfTrace.disabled().sampled("copy-1")).isFalse();
    assertThat(new PerfTrace(1000).sampled(null)).isFalse();
    assertThat(new PerfTrace(1000).sampled("")).isFalse();
  }

  @Test
  void boundariesNormalizePermille() {
    assertThat(new PerfTrace(-5).samplePermille()).isZero();
    assertThat(new PerfTrace(2000).samplePermille()).isEqualTo(1000);
    assertThat(new PerfTrace(1000).sampled("copy-1")).isTrue();
  }

  @Test
  void samplingIsDeterministicPerKey() {
    PerfTrace trace = new PerfTrace(50);
    boolean first = trace.sampled("uuid-1|G|0");
    for (int i = 0; i < 20; i++) {
      assertThat(trace.sampled("uuid-1|G|0")).isEqualTo(first);
    }
    assertThat(trace.sampled("uuid-1|G|0")).isEqualTo(new PerfTrace(50).sampled("uuid-1|G|0"));
  }

  @Test
  void samplesRoughlyPermilleFraction() {
    PerfTrace trace = new PerfTrace(100);
    int sampled = 0;
    for (int i = 0; i < 2000; i++) {
      if (trace.sampled("copy-" + i)) {
        sampled++;
      }
    }
    assertThat(sampled).isBetween(100, 300);
  }
}
