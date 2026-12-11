package com.nightim.common.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SensitiveDataMaskerTest {

  @Test
  void masksPhoneKeepingPrefixAndSuffix() {
    assertThat(SensitiveDataMasker.maskPhone("13800138000")).isEqualTo("138****8000");
  }

  @Test
  void masksShortPhoneCompletely() {
    assertThat(SensitiveDataMasker.maskPhone("123456")).isEqualTo("***");
    assertThat(SensitiveDataMasker.maskPhone("1234567")).isEqualTo("***");
  }

  @Test
  void masksMediumLengthPhoneKeepingOnlyEdges() {
    assertThat(SensitiveDataMasker.maskPhone("123456789")).isEqualTo("12****89");
  }

  @Test
  void keepsNullOrEmptyPhoneUnchanged() {
    assertThat(SensitiveDataMasker.maskPhone(null)).isNull();
    assertThat(SensitiveDataMasker.maskPhone("")).isEmpty();
  }

  @Test
  void masksTokenKeepingSmallPrefixAndSuffix() {
    assertThat(SensitiveDataMasker.maskToken("abcdefghijklmnop")).isEqualTo("abcd****mnop");
  }

  @Test
  void masksShortTokenCompletely() {
    assertThat(SensitiveDataMasker.maskToken("short")).isEqualTo("***");
    assertThat(SensitiveDataMasker.maskToken("123456789012")).isEqualTo("***");
  }

  @Test
  void keepsNullOrEmptyTokenUnchanged() {
    assertThat(SensitiveDataMasker.maskToken(null)).isNull();
    assertThat(SensitiveDataMasker.maskToken("")).isEmpty();
  }
}
