package com.nightim.common.nacos;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** 只有显式开启 nightim.nacos.enabled 才创建 Nacos 客户端；默认关闭，全部走配置文件地址。 */
@AutoConfiguration
@ConditionalOnClass(name = "com.alibaba.nacos.api.naming.NamingService")
@ConditionalOnProperty(prefix = "nightim.nacos", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(NacosProperties.class)
public class NacosAutoConfiguration {

  /** 创建 Nacos 连接封装。 */
  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean
  public NacosConnection nacosConnection(NacosProperties properties) {
    return new NacosConnection(properties);
  }

  /** 创建服务发现器。 */
  @Bean
  @ConditionalOnMissingBean
  public NacosDiscovery nacosDiscovery(NacosConnection connection, NacosProperties properties) {
    return new NacosDiscovery(connection, properties);
  }

  /** 创建服务注册器。 */
  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean
  public NacosRegistrar nacosRegistrar(NacosConnection connection, NacosProperties properties) {
    return new NacosRegistrar(connection, properties);
  }
}
