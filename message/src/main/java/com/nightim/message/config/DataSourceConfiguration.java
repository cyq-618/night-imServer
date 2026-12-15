package com.nightim.message.config;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import javax.sql.DataSource;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.mapper.MapperScannerConfigurer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * core 与 message 的数据源隔离。
 *
 * <p>合并前 core 与 message 各自独立连接池；合并后若共用一套，core 的慢查询（群成员展开、通讯录树）会耗尽连接 拖垮 message 发送链路。这里给 core 单独的
 * Hikari 池与 SqlSessionFactory，message 继续用主池。
 *
 * <p>注意：core 的 Service 事务注解必须显式绑定 {@code coreTransactionManager}，否则会落到 @Primary 的 message
 * 事务管理器上，出现「事务管理器与 mapper 的 DataSource 不一致」的问题。
 */
@Configuration
public class DataSourceConfiguration {

  // ===== message 主数据源（发送链路，@Primary） =====

  @Primary
  @Bean
  @ConfigurationProperties("spring.datasource")
  public DataSourceProperties messageDataSourceProperties() {
    return new DataSourceProperties();
  }

  @Primary
  @Bean
  @ConfigurationProperties("spring.datasource.hikari")
  public HikariDataSource messageDataSource(
      @Qualifier("messageDataSourceProperties") DataSourceProperties properties,
      ObjectProvider<MeterRegistry> meterRegistries) {
    HikariDataSource dataSource =
        (HikariDataSource)
            properties.initializeDataSourceBuilder().type(TimedHikariDataSource.class).build();
    MeterRegistry registry = meterRegistries.getIfAvailable();
    if (registry != null && dataSource instanceof TimedHikariDataSource timed) {
      timed.setAcquireTimer(
          Timer.builder("nightim.message.db.connection.acquire")
              .description("应用侧从 Hikari 池获取数据库连接耗时")
              .publishPercentileHistogram()
              .minimumExpectedValue(Duration.ofNanos(100_000))
              .maximumExpectedValue(Duration.ofSeconds(10))
              .register(registry));
    }
    return dataSource;
  }

  @Primary
  @Bean
  public PlatformTransactionManager transactionManager(
      @Qualifier("messageDataSource") DataSource dataSource) {
    return new DataSourceTransactionManager(dataSource);
  }

  @Primary
  @Bean
  public SqlSessionFactory sqlSessionFactory(@Qualifier("messageDataSource") DataSource dataSource)
      throws Exception {
    return buildSqlSessionFactory(dataSource);
  }

  // ===== core 独立数据源（读多写少） =====

  @Bean
  @ConfigurationProperties("nightim.core.datasource")
  public DataSourceProperties coreDataSourceProperties() {
    return new DataSourceProperties();
  }

  @Bean
  @ConfigurationProperties("nightim.core.datasource.hikari")
  public HikariDataSource coreDataSource(
      @Qualifier("coreDataSourceProperties") DataSourceProperties properties) {
    return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
  }

  @Bean
  public PlatformTransactionManager coreTransactionManager(
      @Qualifier("coreDataSource") DataSource dataSource) {
    return new DataSourceTransactionManager(dataSource);
  }

  @Bean
  public SqlSessionFactory coreSqlSessionFactory(@Qualifier("coreDataSource") DataSource dataSource)
      throws Exception {
    return buildSqlSessionFactory(dataSource);
  }

  /** core 的 mapper 扫描器，绑定 coreSqlSessionFactory。声明为 static 避免配置类被过早实例化。 */
  @Bean
  public static MapperScannerConfigurer coreMapperScanner() {
    MapperScannerConfigurer scanner = new MapperScannerConfigurer();
    scanner.setBasePackage("com.nightim.core");
    scanner.setAnnotationClass(Mapper.class);
    scanner.setSqlSessionFactoryBeanName("coreSqlSessionFactory");
    return scanner;
  }

  /** 构建独立的 MyBatis-Plus SqlSessionFactory，配置与 application.yml 的 mybatis-plus 保持一致。 */
  private static SqlSessionFactory buildSqlSessionFactory(DataSource dataSource) throws Exception {
    MybatisConfiguration configuration = new MybatisConfiguration();
    configuration.setMapUnderscoreToCamelCase(true);
    GlobalConfig.DbConfig dbConfig = new GlobalConfig.DbConfig();
    dbConfig.setIdType(IdType.AUTO);
    GlobalConfig globalConfig = new GlobalConfig();
    globalConfig.setBanner(false);
    globalConfig.setDbConfig(dbConfig);
    MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
    factory.setDataSource(dataSource);
    factory.setConfiguration(configuration);
    factory.setGlobalConfig(globalConfig);
    return factory.getObject();
  }
}
