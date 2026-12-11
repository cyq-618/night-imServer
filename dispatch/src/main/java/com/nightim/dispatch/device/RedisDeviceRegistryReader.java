package com.nightim.dispatch.device;

import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.dispatch.config.DispatchProperties;
import java.util.List;
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 设备注册表读取：ZSET 反转按最近认证时间倒序取前 N 台。 Key 由 Connect 在 AUTH 时写入，Dispatch 只读不写。 */
public class RedisDeviceRegistryReader implements DeviceRegistryReader {

  private final StringRedisTemplate redis;
  private final DispatchProperties.Offline properties;

  /** 创建 Redis 设备注册表读取器。 */
  public RedisDeviceRegistryReader(
      StringRedisTemplate redis, DispatchProperties.Offline properties) {
    this.redis = redis;
    this.properties = properties;
  }

  /** 按最近认证时间倒序取最多 N 台设备，无数据返回空列表。 */
  @Override
  public List<String> findDevices(long tenantId, long memberId) {
    Set<String> devices =
        redis
            .opsForZSet()
            .reverseRange(
                DeviceRegistryKey.of(tenantId, memberId), 0, properties.maxDevicesPerMember() - 1);
    return devices == null ? List.of() : List.copyOf(devices);
  }
}
