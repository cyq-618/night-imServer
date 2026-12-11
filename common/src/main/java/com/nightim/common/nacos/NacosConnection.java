package com.nightim.common.nacos;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.PropertyKeyConst;
import com.alibaba.nacos.api.naming.NamingService;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 懒创建 Nacos NamingService。Nacos 不可达时创建失败只记录告警并返回 null， 让调用方继续使用配置文件地址，而不是让服务启动失败。 */
public class NacosConnection implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(NacosConnection.class);

  private final NacosProperties properties;
  private volatile NamingService namingService;

  /** 创建 Nacos 连接封装。 */
  public NacosConnection(NacosProperties properties) {
    this.properties = properties;
  }

  /** 懒创建并缓存 NamingService；Nacos 不可达时返回 null，由调用方回退配置地址。 */
  public NamingService namingService() {
    NamingService current = namingService;
    if (current != null) {
      return current;
    }
    synchronized (this) {
      if (namingService == null) {
        namingService = create();
      }
      return namingService;
    }
  }

  /** 按配置构造客户端属性并创建 NamingService，任何失败都只告警并返回 null。 */
  private NamingService create() {
    Properties clientProperties = new Properties();
    clientProperties.put(PropertyKeyConst.SERVER_ADDR, properties.serverAddr());
    if (!properties.namespace().isBlank()) {
      clientProperties.put(PropertyKeyConst.NAMESPACE, properties.namespace());
    }
    if (properties.hasCredentials()) {
      clientProperties.put(PropertyKeyConst.USERNAME, properties.username());
      clientProperties.put(PropertyKeyConst.PASSWORD, properties.password());
    }
    try {
      NamingService created = NacosFactory.createNamingService(clientProperties);
      log.info(
          "Nacos naming client created: serverAddr={}, namespace={}, group={}",
          properties.serverAddr(),
          properties.namespace(),
          properties.group());
      return created;
    } catch (Exception e) {
      // 创建失败后下次调用会重试，期间注册与发现都按"不可用"处理。
      log.warn(
          "Nacos naming client unavailable, services keep using configured addresses: serverAddr={}, error={}",
          properties.serverAddr(),
          e.toString());
      return null;
    }
  }

  /** 关闭已创建的 NamingService，未创建或关闭异常只告警。 */
  @Override
  public void close() {
    NamingService current = namingService;
    if (current == null) {
      return;
    }
    try {
      current.shutDown();
    } catch (Exception e) {
      log.warn("Nacos naming client shutdown failed: error={}", e.toString());
    }
  }
}
