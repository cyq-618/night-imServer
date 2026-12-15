# connect/ — Netty / WebSocket 长连接

> 仅在本目录生效。设计依据：§5.5、§10、§11；协议见 `docs/api/websocket-protocol.md`。**这里跑的是 EventLoop，不是普通请求线程池。**

## 硬约束
- **EventLoop 上禁止阻塞调用**：DB 访问、同步 RPC、大文件 IO 一律不许直接在里面做。
- Presence 的注册、TTL 续期、断开清理**都必须以 `connection_id` 做条件操作**（Lua 比较后再删/续期）；禁止按 `device_id` 直接 `DEL`，否则旧连接会误删新连接路由。
- TTL 与心跳周期要匹配，宕机靠 TTL 兜底，不能只靠主动清理。
- 慢客户端要有限制：写缓冲积压上限、超限断开策略、Direct Memory 预算。
- 不直接操作核心业务表（已由 `RepositoryGuardTest` 拦截依赖方向）。
- 不把 Presence 当权威：连接断了就清，Redis 丢了靠重连重建。

## 必须
- **握手限流**：`nightim.connect.limits.handshake-rate-per-second` 按 IP 每秒握手上限，**默认 0 关闭**（企业 NAT / LB 后面按 IP 限流会误伤，交给 LB + `max-unauthenticated-per-ip` + `auth-timeout-ms` 兜底）；>0 时超限拒绝并记 `WebSocket handshake rate limited`。
- `AUTH` 成功即异步入队注册，**不等待 Redis**；Redis 故障只告警，不阻断 AUTH。
- 已读回执由 Connect 校验后直投 MQ（命令 17），不等待落库；投递成功回 `READ_RECEIPT_ACK`，失败回 `50301` 可重试。
- 离线副本清理 ≠ 已读；写入 Channel ≠ 设备已接收；不得混用。
- 命令号 14 保持 reserved，禁止复用（`RepositoryGuardTest` 已拦）。

## 容量（起始值，需压测验证）
- 目标 6 实例、单节点 10000 稳定连接是**压测验收目标**，不是性能保证；Heap / Direct Memory 各约 2GB 起步，别都顶到容器上限。
- 单节点连接硬上限 `nightim.connect.netty.max-connections` 默认 **50000**（含未完成握手的连接），单 IP 未认证连接上限 `nightim.connect.limits.max-unauthenticated-per-ip` 默认 **500**；两者是「LB 抗洪水」之后的兜底，需同步把进程 `nofile` 提到 6 万以上，否则内核先拒。

## 已知限制
- 公钥从文件加载，未消费 Gateway JWKS；密钥轮换需重启全部 Connect。
- 真实 Redis 故障切换、SIGTERM、高连接数 KICK 送达率未压测。
- logout / 禁用成员不会主动踢掉已建 WebSocket，存在最长 30 分钟 token 有效窗口。
