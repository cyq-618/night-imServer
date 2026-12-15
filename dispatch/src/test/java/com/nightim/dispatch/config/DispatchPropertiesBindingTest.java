package com.nightim.dispatch.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** 验证 presence 配置能通过 Spring Boot 构造器绑定；嵌套 record 存在多构造器时会静默绑定失败。 */
class DispatchPropertiesBindingTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(TestConfig.class);

  @Test
  void bindsReadModeBatchAndShadowSettings() {
    runner
        .withPropertyValues(
            "nightim.dispatch.presence.read-mode=CANARY",
            "nightim.dispatch.presence.batch-enabled=true",
            "nightim.dispatch.presence.batch-size=150",
            "nightim.dispatch.presence.shadow-permille=5",
            "nightim.dispatch.presence.v2-tenant-ids[0]=9",
            "nightim.dispatch.presence.scan-count=200",
            "nightim.dispatch.presence.max-devices-per-member=10")
        .run(
            context -> {
              DispatchProperties properties = context.getBean(DispatchProperties.class);
              assertThat(properties.presence()).isNotNull();
              assertThat(properties.presence().readMode()).isEqualTo(PresenceReadMode.CANARY);
              assertThat(properties.presence().batchEnabled()).isTrue();
              assertThat(properties.presence().batchSize()).isEqualTo(150);
              assertThat(properties.presence().shadowPermille()).isEqualTo(5);
              assertThat(properties.presence().v2TenantIds()).containsExactly(9L);
              assertThat(properties.presence().readsV2(9L)).isTrue();
              assertThat(properties.presence().readsV2(1L)).isFalse();
            });
  }

  @Test
  void defaultsToV1SingleReadWhenMissing() {
    runner
        .withPropertyValues("nightim.dispatch.presence.scan-count=200")
        .run(
            context -> {
              DispatchProperties properties = context.getBean(DispatchProperties.class);
              assertThat(properties.presence().readMode()).isEqualTo(PresenceReadMode.V1);
              assertThat(properties.presence().batchEnabled()).isFalse();
              assertThat(properties.presence().batchSize()).isEqualTo(200);
              assertThat(properties.presence().shadowPermille()).isZero();
              assertThat(properties.presence().v2TenantIds()).isEqualTo(List.of());
              assertThat(properties.presence().maxDevicesPerMember()).isEqualTo(10);
            });
  }

  @Test
  void missingPresenceFallsBackToSafeDefaults() {
    runner.run(
        context -> {
          DispatchProperties properties = context.getBean(DispatchProperties.class);
          assertThat(properties.presence()).isNotNull();
          assertThat(properties.presence().readMode()).isEqualTo(PresenceReadMode.V1);
          assertThat(properties.presence().batchEnabled()).isFalse();
        });
  }

  @Configuration
  @EnableConfigurationProperties(DispatchProperties.class)
  static class TestConfig {}
}
