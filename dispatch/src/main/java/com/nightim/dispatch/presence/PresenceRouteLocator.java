package com.nightim.dispatch.presence;

import com.nightim.common.presence.PresenceRoute;
import java.util.List;

/** 查询目标成员当前在线的设备与 Connect 节点。只读 Presence，不查群成员表。 */
public interface PresenceRouteLocator {

  /** 返回目标成员当前在线的设备与节点；无在线设备返回空列表。 */
  List<PresenceRoute> findRoutes(long tenantId, long memberId);
}
