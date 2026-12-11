package com.nightim.common.nacos;

import java.util.List;

/** 按服务名选取可路由实例。返回空列表表示"发现不可用"，调用方必须回退到配置文件地址， 不能把空列表当成"目标服务没有实例"而拒绝请求。 */
@FunctionalInterface
public interface ServiceInstanceSelector {

  /** 返回服务实例列表；空列表表示发现不可用，调用方需回退配置地址。 */
  List<ServiceInstance> instances(String serviceName);

  /** 返回始终为空的发现实现。 */
  static ServiceInstanceSelector empty() {
    return serviceName -> List.of();
  }
}
