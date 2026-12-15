package com.nightim.dispatch.presence;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.dispatch.device.DeviceRegistryReader;
import com.nightim.dispatch.device.RedisDeviceRegistryReader;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 生产 Redis 实现必须重写批量契约，防止 V2 读取意外落回接口 default 的逐个调用循环。 */
class PresenceBatchContractTest {

  @Test
  void redisRouteLocatorOverridesBatchMethod() throws NoSuchMethodException {
    Method method = PresenceRouteLocator.class.getMethod("findRoutesBatch", long.class, List.class);

    assertThat(method.getDeclaringClass()).isEqualTo(PresenceRouteLocator.class);
    assertThat(RedisPresenceRouteLocator.class.getMethod("findRoutesBatch", long.class, List.class))
        .extracting(Method::getDeclaringClass)
        .isEqualTo(RedisPresenceRouteLocator.class);
  }

  @Test
  void redisDeviceRegistryReaderOverridesBatchMethod() throws NoSuchMethodException {
    Method method =
        DeviceRegistryReader.class.getMethod("findDevicesBatch", long.class, List.class);

    assertThat(method.getDeclaringClass()).isEqualTo(DeviceRegistryReader.class);
    assertThat(
            RedisDeviceRegistryReader.class.getMethod("findDevicesBatch", long.class, List.class))
        .extracting(Method::getDeclaringClass)
        .isEqualTo(RedisDeviceRegistryReader.class);
  }
}
