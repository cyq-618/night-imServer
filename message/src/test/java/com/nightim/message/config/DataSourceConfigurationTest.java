package com.nightim.message.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;

class DataSourceConfigurationTest {

  private final DataSourceConfiguration configuration = new DataSourceConfiguration();

  @Test
  void buildsIndependentSqlSessionFactoriesPerDataSource() throws Exception {
    SqlSessionFactory messageFactory = configuration.sqlSessionFactory(dataSource());
    SqlSessionFactory coreFactory = configuration.coreSqlSessionFactory(dataSource());

    // 两个 SqlSessionFactory 必须相互独立，且各自持有独立的 MyBatis Configuration。
    assertThat(messageFactory).isNotSameAs(coreFactory);
    assertThat(messageFactory.getConfiguration()).isNotSameAs(coreFactory.getConfiguration());
  }

  private static HikariDataSource dataSource() {
    DataSourceProperties properties = new DataSourceProperties();
    properties.setUrl("jdbc:mysql://127.0.0.1:3306/night_im");
    properties.setUsername("test");
    properties.setPassword("test");
    return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
  }
}
