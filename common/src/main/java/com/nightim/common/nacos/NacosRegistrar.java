package com.nightim.common.nacos;

import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/** 启动完成后把本实例注册到 Nacos，停机时注销。 注册失败只按 30 秒重试，不阻塞启动，也不影响已经可用的业务链路。 */
public class NacosRegistrar implements ApplicationListener<ApplicationReadyEvent>, AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(NacosRegistrar.class);
  private static final long RETRY_SECONDS = 30;

  private final NacosConnection connection;
  private final NacosProperties properties;
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          runnable -> {
            Thread thread = new Thread(runnable, "nacos-registrar");
            thread.setDaemon(true);
            return thread;
          });
  private final AtomicBoolean closed = new AtomicBoolean();
  private volatile boolean registered;

  /** 创建注册器。 */
  public NacosRegistrar(NacosConnection connection, NacosProperties properties) {
    this.connection = connection;
    this.properties = properties;
  }

  /** 启动完成后异步注册本实例；未配置服务名或端口时直接跳过。 */
  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    if (!properties.registrationReady()) {
      log.info(
          "Nacos registration skipped: registerEnabled={}, serviceName={}, port={}",
          properties.registerEnabled(),
          properties.serviceName(),
          properties.port());
      return;
    }
    executor.execute(this::register);
  }

  /** 执行注册；客户端不可用或注册失败时安排 30 秒后重试。 */
  private void register() {
    if (closed.get() || registered) {
      return;
    }
    NamingService naming = connection.namingService();
    if (naming == null) {
      scheduleRetry();
      return;
    }
    Instance instance = instance();
    try {
      naming.registerInstance(properties.serviceName(), properties.group(), instance);
      registered = true;
      log.info(
          "Registered to Nacos: service={}, group={}, ip={}, port={}, metadata={}",
          properties.serviceName(),
          properties.group(),
          instance.getIp(),
          instance.getPort(),
          instance.getMetadata());
    } catch (Exception e) {
      log.warn(
          "Nacos registration failed, retry in {}s: service={}, error={}",
          RETRY_SECONDS,
          properties.serviceName(),
          e.toString());
      scheduleRetry();
    }
  }

  /** 安排一次延迟重试；执行器已关闭时忽略。 */
  @SuppressWarnings("FutureReturnValueIgnored")
  private void scheduleRetry() {
    if (closed.get()) {
      return;
    }
    try {
      executor.schedule(this::register, RETRY_SECONDS, TimeUnit.SECONDS);
    } catch (RuntimeException e) {
      log.debug("Nacos registration retry skipped after executor shutdown: {}", e.toString());
    }
  }

  /** 按当前配置构造待注册的临时实例（权重 1、Ephemeral）。 */
  private Instance instance() {
    Instance instance = new Instance();
    instance.setIp(resolveIp());
    instance.setPort(properties.port());
    instance.setClusterName(properties.cluster());
    instance.setWeight(1.0);
    instance.setEphemeral(true);
    instance.setMetadata(new HashMap<>(properties.metadata()));
    return instance;
  }

  /** 优先使用配置 IP，否则取本机地址；回环地址只告警。 */
  private String resolveIp() {
    if (properties.instanceIp() != null && !properties.instanceIp().isBlank()) {
      return properties.instanceIp().trim();
    }
    try {
      String address = InetAddress.getLocalHost().getHostAddress();
      if (address.startsWith("127.")) {
        log.warn(
            "Resolved loopback address for Nacos registration; set nightim.nacos.instance-ip "
                + "when the host has multiple network interfaces: address={}",
            address);
      }
      return address;
    } catch (Exception e) {
      throw new IllegalStateException(
          "Cannot resolve local address for Nacos registration; " + "set nightim.nacos.instance-ip",
          e);
    }
  }

  /** 注销已注册实例并关闭重试线程池，未注册时只关闭线程池。 */
  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) {
      return;
    }
    executor.shutdownNow();
    if (!registered) {
      return;
    }
    NamingService naming = connection.namingService();
    if (naming == null) {
      return;
    }
    try {
      Instance instance = instance();
      naming.deregisterInstance(properties.serviceName(), properties.group(), instance);
      log.info(
          "Deregistered from Nacos: service={}, ip={}, port={}",
          properties.serviceName(),
          instance.getIp(),
          instance.getPort());
    } catch (Exception e) {
      log.warn(
          "Nacos deregistration failed: service={}, error={}",
          properties.serviceName(),
          e.toString());
    }
  }
}
