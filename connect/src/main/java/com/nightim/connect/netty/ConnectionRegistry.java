package com.nightim.connect.netty;

import com.nightim.connect.auth.ConnectionIdentity;
import io.netty.channel.Channel;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * connection_id -> 已认证连接。Presence 里的路由只带 connection_id， Dispatch 的 PushBatch 必须能精确落到某条连接，而不是按
 * device 猜。
 */
public class ConnectionRegistry {

  /** 已认证连接快照：连接 ID、身份与 Channel。 */
  public record RegisteredConnection(
      /** 连接 ID。 */
      String connectionId,
      /** 认证身份。 */
      ConnectionIdentity identity,
      /** 底层 Channel。 */
      Channel channel) {}

  private final ConcurrentHashMap<String, RegisteredConnection> connections =
      new ConcurrentHashMap<>();

  /** 登记已认证连接到 connection_id 路由表，供 PushBatch 精确定位。 */
  public void register(String connectionId, ConnectionIdentity identity, Channel channel) {
    connections.put(connectionId, new RegisteredConnection(connectionId, identity, channel));
  }

  /** 按连接 ID 移除路由。 */
  public void unregister(String connectionId) {
    connections.remove(connectionId);
  }

  /** 按连接 ID 查找已认证连接。 */
  public Optional<RegisteredConnection> find(String connectionId) {
    if (connectionId == null || connectionId.isBlank()) {
      return Optional.empty();
    }
    return Optional.ofNullable(connections.get(connectionId));
  }

  /** 返回当前所有连接的不可变快照。 */
  public Collection<RegisteredConnection> snapshot() {
    return List.copyOf(connections.values());
  }

  /** 返回已认证连接数。 */
  public int size() {
    return connections.size();
  }
}
