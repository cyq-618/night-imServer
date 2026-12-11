package com.nightim.connect.presence;

import com.nightim.common.presence.PresenceRoute;
import java.util.Optional;

/**
 * 设备在线路由存储。register / renew / remove 由 EventLoop 调用，实现必须把 Redis IO 移到专用线程且不得阻塞；find 是给
 * Dispatch/运维查询用的同步接口，禁止在 EventLoop 调用。
 */
public interface PresenceStore {

  /** 异步登记设备在线路由，失败只告警。 */
  void register(long tenantId, long memberId, String deviceId, String connectionId);

  /** 仅当 connection_id 匹配时异步续期路由 TTL。 */
  void renew(long tenantId, long memberId, String deviceId, String connectionId);

  /** 仅当 connection_id 匹配时异步删除路由。 */
  void remove(long tenantId, long memberId, String deviceId, String connectionId);

  /** 同步读取设备在线路由，禁止在 EventLoop 调用。 */
  Optional<PresenceRoute> find(long tenantId, long memberId, String deviceId);
}
