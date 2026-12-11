package com.nightim.common.nacos;

import java.util.Map;

/** 发现到的服务实例快照。metadata 由注册方写入（端口、node-id 等），缺失时按空 Map 处理。 */
public record ServiceInstance(
    /** 实例唯一标识。 */
    String instanceId,
    /** 主机地址。 */
    String host,
    /** 实例主端口。 */
    int port,
    /** 注册元数据。 */
    Map<String, String> metadata) {

  /** 规范化元数据为空 Map。 */
  public ServiceInstance {
    if (metadata == null) {
      metadata = Map.of();
    }
  }

  /** 获取指定元数据值。 */
  public String metadata(String key) {
    return metadata.get(key);
  }

  /** 判断地址与端口是否可路由。 */
  public boolean routable() {
    return host != null && !host.isBlank() && port > 0;
  }
}
