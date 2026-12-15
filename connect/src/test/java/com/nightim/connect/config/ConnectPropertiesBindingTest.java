package com.nightim.connect.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.connect.presence.PresenceWriteMode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** 验证 presence 配置能通过 Spring Boot 构造器绑定；嵌套 record 存在多构造器时会静默绑定失败。 */
class ConnectPropertiesBindingTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(TestConfig.class);

  @Test
  void bindsPresenceWriteModeAndHardLimit() {
    runner
        .withPropertyValues(
            "nightim.connect.node-id=n1",
            "nightim.connect.presence.ttl-ms=120000",
            "nightim.connect.presence.write-mode=V2",
            "nightim.connect.presence.field-hard-limit=32")
        .run(
            context -> {
              ConnectProperties properties = context.getBean(ConnectProperties.class);
              assertThat(properties.presence()).isNotNull();
              assertThat(properties.presence().ttlMs()).isEqualTo(120_000L);
              assertThat(properties.presence().writeMode()).isEqualTo(PresenceWriteMode.V2);
              assertThat(properties.presence().fieldHardLimit()).isEqualTo(32);
            });
  }

  @Test
  void defaultsWriteModeToV1WhenMissing() {
    runner
        .withPropertyValues("nightim.connect.node-id=n1", "nightim.connect.presence.ttl-ms=120000")
        .run(
            context -> {
              ConnectProperties properties = context.getBean(ConnectProperties.class);
              assertThat(properties.presence().writeMode()).isEqualTo(PresenceWriteMode.V1);
              assertThat(properties.presence().fieldHardLimit()).isEqualTo(64);
            });
  }

  @Test
  void missingPresenceFallsBackToSafeDefaults() {
    runner
        .withPropertyValues("nightim.connect.node-id=n1")
        .run(
            context -> {
              ConnectProperties properties = context.getBean(ConnectProperties.class);
              assertThat(properties.presence()).isNotNull();
              assertThat(properties.presence().ttlMs()).isEqualTo(120_000L);
              assertThat(properties.presence().writeMode()).isEqualTo(PresenceWriteMode.V1);
              assertThat(properties.presence().fieldHardLimit()).isEqualTo(64);
            });
  }

  @Configuration
  @EnableConfigurationProperties(ConnectProperties.class)
  static class TestConfig {}
}
