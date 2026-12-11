package com.nightim.common.nacos;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/** 保证业务模块总能注入 ServiceInstanceSelector：Nacos 未开启或创建失败时返回空实例， 调用方据此回退配置文件地址。 */
@AutoConfiguration
@AutoConfigureAfter(NacosAutoConfiguration.class)
public class ServiceDiscoveryAutoConfiguration {

  /** 注册服务发现选择器，Nacos 不可用时降级为空实现。 */
  @Bean
  @ConditionalOnMissingBean
  public ServiceInstanceSelector serviceInstanceSelector(ObjectProvider<NacosDiscovery> discovery) {
    NacosDiscovery available = discovery.getIfAvailable();
    return available != null ? available : ServiceInstanceSelector.empty();
  }
}
