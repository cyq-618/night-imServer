# dispatch/ — 消费事件、在线路由与推送

> 仅在本目录生效。设计依据：§5.4、§9.2、§9.4、§10.3。

## 职责

- 消费 RocketMQ 消息事件（新消息、撤回）。
- 读取事件携带的目标成员列表（投递范围已由 Message 展开并分片，Dispatch 只逐成员路由）。
- 查目标成员的在线设备与 Connect 节点，在转发层展开该成员的多台设备。
- 按 Connect 节点聚合目标设备，用内部 gRPC 批量 `PushBatch`。
- 在线设备实时推送；离线或不可达设备写入设备维度离线消息。
- 处理推送失败、消费位点；监控消费积压与推送延迟。

## 绝对不做

- **不查 `im_group_member`**、不解析群角色或成员结构、不重新计算"谁该收到"。
- 不做消息权威持久化、不修改 `im_message`。
- 不把"成员"整体标记为在线/离线——**在线状态按设备判断**。

## 约束

- MQ 是至少一次投递：消费端必须幂等，重复消息按 `copy_id` / `client_msg_id` 去重，不能重复推送。
- 在线推送成功 ≠ 设备已接收 ≠ 成员已读；三种状态不要互相推断。
- 离线副本是**设备维度可丢缓存**，可从 `im_message` 权威正文回源重建；不要把它当唯一存储。
- 发送者的其他设备仍要收到自己发的消息（发送者本人生成不了群接收副本，走设备推送 / 同步补齐）。
- 按节点聚合时注意单次批量大小，避免一次性塞爆 Connect 写缓冲。

## 消费契约

- 新消息：`nightim.dispatch.mq.enabled` 默认 `false`；订阅 `im-message-created`（`NIGHT_IM_MQ_TOPIC`），消费组默认 `night-im-dispatch-consumer`，4–16 线程。
- 撤回：订阅 `im-message-recalled`，消费组 `night-im-dispatch-recall-consumer`，只推在线设备、不写离线副本。
- Broker 未就绪时进程不退出，按 30 秒重试启动。
- 始终返回 `CONSUME_SUCCESS`；坏消息丢弃并记录 msgId。实时推送失败不依赖 MQ 重投，由设备同步水位补拉。
- 进程内按 `copy_id` 做 10 万条 LRU 去重，防 Broker 重投重复推送；进程重启后的重复由客户端按 `conversation_id + seq` 去重。

## 在线路由

- 按 `tenant_id + member_id` 用 `SCAN nightim:presence:{tenant}:{member}:*` 展开该成员全部在线设备（单成员上限 10，超过告警截断）；过滤 `expire_at` 已过期项。
- 不查群成员表；Presence 缺失不代表离线设备不存在，离线路由看设备注册表。

## 聚合与推送

- 同一副本的多个设备按 `node_id` 分组，每组按 `max-targets-per-batch`（默认 100）切块，一次 `PushBatch`。
- 节点地址优先取 Nacos 发现的 Connect 实例（metadata `node-id + grpc-port`）；发现为空时回退 `nightim.dispatch.connect-nodes`（默认 `connect-local-1=127.0.0.1:9001`）。
- 结果：`DELIVERED` 只表示写入 Connect Channel；`NOT_CONNECTED` / `MISROUTED` / 未配置节点计为未送达，不抛异常、不重投。

## 离线副本与 ACK

- 设备注册表（只读）：`nightim:devices:{tenant_id}:{member_id}`，ZSET 成员 `device_id`、score 最近认证时间；Connect 写入，Dispatch 用 `ZREVRANGE` 取最近 20 台；只覆盖最近 30 天认证过的设备。
- 离线副本：`nightim:offline:v1:{tenant_id}:{member_id}:{device_id}:{conversation_id}`，ZSET 成员是 `OfflineMessage` JSON，score 为 seq；同 seq 覆盖写；单设备单会话保留最新 500 条；每次写入重置 TTL 30 天。
- 写入时机：Presence 无路由 → 注册表内所有非在线设备；推送返回 `NOT_CONNECTED` / `MISROUTED` / 结果缺失、节点未配置、RPC 异常 → 对应目标；`DELIVERED` 不写。写失败只告警，不打断实时推送与 MQ 消费。
- ACK：内部 gRPC `im.push.v1.ClientAckService/ReportClientAck`，端口 `9002`（`NIGHT_IM_DISPATCH_GRPC_PORT` 可覆盖），只应内网开放。
- Connect 上报 `tenant/member/device + items(message_id, conversation_id, seq)`；Dispatch 按 conversation 分组、按精确 seq 删除（不按区间删），Key 空时删除，返回实际删除数；单请求最多 200 条。
- 离线 ACK 只清理该设备副本，**不代表已读**，也不推进设备同步游标。

## 指标

- 独立端口 `nightim.dispatch.metrics.port`（默认 9102，`NIGHT_IM_DISPATCH_METRICS_PORT` 可覆盖）暴露 `GET /metrics` 与 `GET /health`。
- 指标：JVM；`nightim.dispatch.offline.write{result}`、`nightim.dispatch.ack.*`；`nightim.dispatch.push.*`（batches / events / duplicates / unsupported / no_routes / route_failures / targets / results{status} / registry_failures）；`nightim.dispatch.mq.local_backlog`（PushConsumer 本地待消费数，-1 表示未启动）。
- **Broker 位点差未实现**：rocketmq-tools 5.3.0 的 Admin API 与开发 Broker 4.9.7 不兼容（`request type 351 not supported`），已移除该依赖；不要再用 `DefaultMQAdminExt.examineConsumeStats` 查 4.9.7 Broker。

## 验收

- `PushDispatcherTest`（占位/多设备/离线写/附件映射/写失败计数）、`DispatchMqConsumeIT`（真实 RocketMQ + Redis：在线推送、离线写入）、`RedisPresenceRouteLocatorIT`、`RedisOfflineMessageStoreIT`、`ClientAckGrpcIT`。
- 改动推送或离线逻辑必须能观测：推送结果、离线写成功/失败、ACK 删除数。

## 已知限制

- 真实 Broker 消费积压、Prometheus 抓取、告警规则、真实大群多成员分片端到端未验证。
- Dispatch 未做独立 LB；Connect→Dispatch ACK 走 Nacos 发现（多实例轮询），发现为空时回退配置地址；当前开发环境 Dispatch 2 实例。
- 消费端没有死信队列；失败依赖同步水位兜底。
