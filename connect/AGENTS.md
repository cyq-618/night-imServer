# connect/ — Netty / WebSocket 长连接

> 仅在本目录生效。设计依据：§5.5、§10、§11；协议见 `docs/api/websocket-protocol.md`。**这里跑的是 EventLoop，不是普通请求线程池。**

## 职责

- WebSocket 握手与连接生命周期；首帧 `AUTH` 鉴权（JWT 本地验签，ADR-021）。
- 心跳与断线检测；连接与 user / tenant / device 绑定。
- Redis 在线连接注册与清理。
- 接收客户端消息，通过 gRPC 转给 Message。
- 接收 Dispatch 的批量推送请求，写入 Channel（含撤回通知）。
- 客户端 ACK 上报；已读回执走 WS 命令 17，Connect 校验后直投 MQ，不等待落库；断线重连支持。

## 不做

- 不承担复杂业务事务，**不直接操作核心业务表**。
- 不在本服务做消息持久化、seq 分配、成员展开。
- 不把 Presence 当权威：连接断了就清，Redis 丢了就靠重连重建。

## 硬约束

- **EventLoop 上禁止阻塞调用**：DB 访问、同步 RPC、大文件 IO 一律不许直接在里面做。
- Presence 的注册、TTL 续期、断开清理**都必须以 `connection_id` 做条件操作**（Lua 比较后再删/续期）；禁止按 `device_id` 直接 `DEL`，否则旧连接会误删新连接路由。
- TTL 与心跳周期要匹配，宕机靠 TTL 兜底，不能只靠主动清理。
- 慢客户端要有限制：写缓冲积压上限、超限断开策略、Direct Memory 预算。

## 容量与资源（起始值，需压测验证）

- 容量目标：6 个实例（开发环境当前 4 个），三个可用区各 2 个；单节点 10000 条稳定连接是**压测验收目标**，不是性能保证。
- Heap 约 2GB、Direct Memory 约 2GB 起步；要把 Metaspace、线程栈、Netty allocator、TLS 与容器开销一起算，别把两项都顶到容器上限。

## 协议与入口

- 入口：`ws://<host>:8085/ws`，客户端必须声明子协议 `im.v1.protobuf`；只接受二进制 `WsEnvelope`，文本帧返回 `ERROR` 并关闭。
- 首帧 `AUTH` 用 Gateway 公钥本地验签（RS256，claims `tenant_id / member_id / device_id`）；10 秒未认证、验签失败、重复 AUTH 按协议表处理。
- 心跳 30/90 秒；单帧 64KB、正文 16KB、20 条/秒/连接；未认证连接单 IP 20 条、握手 10 次/秒。
- 连接最大寿命 24 小时；停机向已握手连接发送 `KICK SERVER_SHUTTING_DOWN`。

## Presence 与设备注册

- Key：`nightim:presence:{tenant_id}:{member_id}:{device_id}`，Hash 字段 `node_id / connection_id / expire_at`，TTL 默认 120 秒（`NIGHT_IM_CONNECT_PRESENCE_TTL_MS`，必须大于心跳超时 90 秒）。
- 节点标识：`nightim.connect.node-id` / `NIGHT_IM_CONNECT_NODE_ID`，每个实例必须唯一；Dispatch 按该值聚合。
- `AUTH` 成功即异步入队注册，**不等待 Redis**：Presence 是路由缓存，Redis 故障只告警，不阻断 AUTH；注册在专用单线程有界队列执行。
- `PING` 异步入队续期；`channelInactive` 异步入队条件删除；续期与删除均为 Lua `HGET connection_id` 比较后再操作。
- 设备注册表：`AUTH` 时写 `nightim:devices:{tenant_id}:{member_id}`（ZSET，成员 `device_id`，score 最近认证时间），只保留最近 20 台，TTL 30 天；与 Presence Key 跨 slot，分两次 Redis 调用，失败只告警。

## 消息发送与推送

- `SEND_MESSAGE` 接受 `TEXT/IMAGE/FILE/VOICE`：文本消息 `text` 非空且 `file_id` 为空；附件消息 `file_id` 非空（≤36 字符）且 `text` 为空；其他类型拒绝。
- 通过异步 gRPC 调 Message(9090) 的 `SendMessage`，回调直接写 `SEND_ACK`；`fileId` 透传，文件内容不经过 Connect。
- 内部 gRPC `im.push.v1.ConnectPushService/PushBatch`，端口 `9001`（`NIGHT_IM_CONNECT_GRPC_PORT` 可覆盖），只应内网开放；请求 `node_id` 与本实例不一致时全部返回 `MISROUTED`。
- 连接表：`ConnectionRegistry` 在 `AUTH` 成功时按 `connection_id` 登记 Channel + 身份快照；未认证连接不会进入推送表。
- 投递校验：`connection_id` 必须存在，且 `tenant_id / member_id / device_id` 与该连接鉴权身份一致，否则 `NOT_CONNECTED`。
- 背压：Channel 不活跃或写缓冲超水位直接返回 `NOT_CONNECTED`，不排队、不断连；`DELIVERED` 只表示写入 Netty 写队列。

## ACK、已读与撤回

- `CLIENT_ACK`：单帧最多 200 条；`conversation_id` 正整数、`seq > 0`，非法项跳过；校验后用鉴权身份异步 gRPC 上报 Dispatch(9002)，deadline 2000ms，EventLoop 不阻塞。
- `ClientAck.want_result=true` 时回 `CLIENT_ACK_RESULT`（命令 15 / body 19），字段 `accepted_count / removed_count / error`；不设置时保持不回帧，`protocol_version` 仍为 1。
- 已读回执（2026-12-08 已实现，待 MQ 联调）：`READ_RECEIPT_BATCH`（命令 17）由 Connect 校验形状后直投 MQ `im-read-receipt`，key=`tenantId:senderId`（senderId 来自客户端上报，客户端取自服务端下发消息载荷）；投递成功回 `READ_RECEIPT_ACK`（命令 18），失败回 `50301` 可重试。校验、水位、攒批落库在 Message 消费端。`nightim.connect.read-receipt.mq.enabled` 默认 false，关闭时直接 ACK 并丢弃（仅本地开发）。
- 命令号 14 保持 reserved，禁止复用；旧客户端发送 14 返回 `UNSUPPORTED_COMMAND`。
- 撤回：Dispatch 推送的 `MESSAGE_RECALLED`（命令 16）由 `ConnectPushService` 写 `RecallPush`（`message_id / conversation_id / seq / operator_member_id / recalled_at`），旧客户端忽略。
- 离线副本清理、已读、投递 ACK 不得混用：离线副本清理 ≠ 已读；写入 Channel ≠ 设备已接收。

## 指标与故障行为

- 独立端口 `nightim.connect.metrics.port`（默认 9101，`NIGHT_IM_CONNECT_METRICS_PORT` 可覆盖）暴露 `GET /metrics`、`GET /health`。
- 指标：JVM；`nightim.connect.connections`（Gauge）、`connections.rejected`、`auth{result}`、`send.ack{result}`、`push.batches`、`push.targets`、`push.results{status}`。
- `nightim.connect.netty.*`：`worker-threads`（默认 0 = 2×CPU）、`so-backlog`（默认 1024）、`max-connections`（默认 0 不限制，含未完成握手连接）。
- Redis 全故障时 AUTH 与 PING 仍可用；停机先发 `KICK` 再关闭连接。

## 验收

- `WsFrameHandlerTest`、`JwtVerifierTest`、`ConnectPushTransportTest`、`ConnectAckTransportTest`、`WsServerSmokeTest`、`RedisPresenceStoreIT`、`ConnectionLimitHandlerTest`。
- 改动协议、Presence、ACK/已读/撤回转发或 Netty 资源参数时必须补对应用例。

## 已知限制

- Connect 启动时从文件加载公钥，未消费 Gateway 的 JWKS；密钥轮换需重启全部 Connect。
- 真实 Redis 连接超时/故障切换、真实进程 SIGTERM、高连接数下 KICK 送达率、连接上限拒绝行为均未压测验证。
- logout / 禁用成员不会主动踢掉已建立的 WebSocket，存在最长 30 分钟 token 有效窗口。
