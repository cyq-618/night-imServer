package com.nightim.common.presence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PresenceKeyTest {

  @Test
  void buildsDeviceKeyAndMemberPattern() {
    assertThat(PresenceKey.of(1L, 2L, "dev-3")).isEqualTo("nightim:presence:1:2:dev-3");
    assertThat(PresenceKey.pattern(1L, 2L)).isEqualTo("nightim:presence:1:2:*");
  }

  @Test
  void buildsMemberKeyV2WithVersionPrefix() {
    assertThat(PresenceKey.memberKeyV2(1L, 2L)).isEqualTo("nightim:presence:v2:1:2");
  }

  @Test
  void extractsDeviceIdOnlyFromMatchingPrefix() {
    assertThat(PresenceKey.deviceIdOf("nightim:presence:1:2:dev-3", 1L, 2L)).isEqualTo("dev-3");
    assertThat(PresenceKey.deviceIdOf("nightim:presence:1:2:", 1L, 2L)).isNull();
    assertThat(PresenceKey.deviceIdOf("nightim:presence:1:3:dev-3", 1L, 2L)).isNull();
    assertThat(PresenceKey.deviceIdOf(null, 1L, 2L)).isNull();
  }
}
