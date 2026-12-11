package com.nightim.common.nacos;

import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.listener.Event;
import com.alibaba.nacos.api.naming.listener.NamingEvent;
import com.alibaba.nacos.api.naming.pojo.Instance;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 基于 Nacos 订阅的服务实例缓存。首次访问时同步拉取一次并订阅后续变更； Nacos 不可用时返回空列表，由调用方回退到配置文件地址。 */
public class NacosDiscovery implements ServiceInstanceSelector {

  private static final Logger log = LoggerFactory.getLogger(NacosDiscovery.class);
  private static final long RETRY_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);

  private final NacosConnection connection;
  private final NacosProperties properties;
  private final Map<String, CacheEntry> caches = new ConcurrentHashMap<>();

  /** 创建发现器。 */
  public NacosDiscovery(NacosConnection connection, NacosProperties properties) {
    this.connection = connection;
    this.properties = properties;
  }

  /** 返回服务实例缓存；发现关闭或服务名非法时返回空列表。 */
  @Override
  public List<ServiceInstance> instances(String serviceName) {
    if (!Boolean.TRUE.equals(properties.discoveryEnabled())
        || serviceName == null
        || serviceName.isBlank()) {
      return List.of();
    }
    CacheEntry entry = caches.computeIfAbsent(serviceName, key -> new CacheEntry());
    ensureSubscribed(serviceName, entry);
    return entry.instances;
  }

  /** 首次访问时拉取实例并订阅变更，失败后 30 秒内不再重试。 */
  private void ensureSubscribed(String serviceName, CacheEntry entry) {
    if (entry.subscribed) {
      return;
    }
    long now = System.nanoTime();
    if (now < entry.nextAttemptNanos) {
      return;
    }
    synchronized (entry) {
      if (entry.subscribed || System.nanoTime() < entry.nextAttemptNanos) {
        return;
      }
      NamingService naming = connection.namingService();
      if (naming == null) {
        entry.nextAttemptNanos = System.nanoTime() + RETRY_INTERVAL_NANOS;
        return;
      }
      List<String> clusters = List.of(properties.cluster());
      try {
        entry.instances =
            map(naming.selectInstances(serviceName, properties.group(), clusters, true));
        naming.subscribe(
            serviceName, properties.group(), clusters, event -> onEvent(serviceName, entry, event));
        entry.subscribed = true;
        log.info(
            "Nacos discovery subscribed: service={}, group={}, cluster={}, count={}",
            serviceName,
            properties.group(),
            properties.cluster(),
            entry.instances.size());
      } catch (Exception e) {
        // 30 秒内不再重试，避免 Nacos 故障时每次请求都阻塞在客户端超时上。
        entry.nextAttemptNanos = System.nanoTime() + RETRY_INTERVAL_NANOS;
        log.warn(
            "Nacos discovery unavailable, fallback to configured address: service={}, error={}",
            serviceName,
            e.toString());
      }
    }
  }

  /** 订阅回调：用最新实例替换缓存，非实例事件忽略。 */
  private void onEvent(String serviceName, CacheEntry entry, Event event) {
    if (!(event instanceof NamingEvent namingEvent)) {
      return;
    }
    List<ServiceInstance> updated = map(namingEvent.getInstances());
    entry.instances = updated;
    log.info("Nacos instances changed: service={}, count={}", serviceName, updated.size());
  }

  /** 过滤掉不健康、禁用或地址非法的实例，转为实例快照。 */
  private static List<ServiceInstance> map(List<Instance> instances) {
    if (instances == null || instances.isEmpty()) {
      return List.of();
    }
    return instances.stream()
        .filter(Instance::isHealthy)
        .filter(Instance::isEnabled)
        .filter(instance -> instance.getIp() != null && instance.getPort() > 0)
        .map(
            instance ->
                new ServiceInstance(
                    instance.getInstanceId(),
                    instance.getIp(),
                    instance.getPort(),
                    instance.getMetadata()))
        .toList();
  }

  private static final class CacheEntry {

    private volatile List<ServiceInstance> instances = List.of();
    private volatile boolean subscribed;
    private volatile long nextAttemptNanos;
  }
}
