package com.nightim.message.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DataSourceConfigurationContextTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(DataSourceConfiguration.class)
          .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
          .withPropertyValues(
              "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/night_im",
              "spring.datasource.username=test",
              "spring.datasource.password=test",
              "nightim.core.datasource.url=jdbc:mysql://127.0.0.1:3306/night_im",
              "nightim.core.datasource.username=test",
              "nightim.core.datasource.password=test");

  @Test
  void wiresTwoPoolsAndRegistersCoreMappers() {
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasBean("messageDataSource");
          assertThat(context).hasBean("coreDataSource");
          assertThat(context).hasBean("sqlSessionFactory");
          assertThat(context).hasBean("coreSqlSessionFactory");
          assertThat(context).hasBean("coreMapperScanner");
          // coreMapperScanner 必须把 com.nightim.core 的 @Mapper 注册为 bean
          assertThat(context).hasBean("imConversationMapper");
        });
  }
}
