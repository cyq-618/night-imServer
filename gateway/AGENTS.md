# gateway/ — 登录、认证与 HTTP 入口

> 仅在本目录生效，优先级高于根 AGENTS.md。设计依据：§5.1、§15。

## 职责

- 登录入口；账号密码凭证校验（ADR-018）；企业 SSO/OIDC 留扩展点。
- JWT 签发、验签；access 30 分钟、refresh 7 天轮换与撤销（ADR-018）。
- HTTP API 路由、限流与基础防护。
- 从 Token 解析可信身份上下文：`user_id`、`tenant_id`、`tenant_member_id`、`device_id`、`role/permission`。
- 对外 API 的基础鉴权。

## 不做（越界最常见）

- 不做消息持久化、群成员管理核心事务、会话 seq 分配、大规模消息扇出、WebSocket 连接生命周期。
- **不直接拥有所有业务表的写权限**；核心业务校验归 Core / Message。
- **不是反向代理**：TLS 卸载与初步分流由 Nginx / 云 LB 完成，WebSocket 从 LB 直连 Connect，不经过 Gateway。

## 约束

- `tenant_id` 只从解析出的身份上下文取，**绝不信任请求里带的 tenant_id**（§15.1）。
- 限流、鉴权失败、越权访问（token 租户与请求租户不一致）必须记审计：`tenant_id`、`member_id`、IP、UA。
- 返回 `429` 时给出 `Retry-After`，客户端依赖它做退避。
- 不把异常栈、内部错误细节透给客户端。

## 对外接口

| 能力 | 接口 |
|---|---|
| 认证 | `POST /api/v1/auth/login`、`select-tenant`、`refresh`、`logout`；`GET /api/v1/auth/jwks` |
| 同步 | `GET /api/v1/sync/conversations`、`/sync/conversations/{id}/messages`、`/sync/offline/conversations/{id}` |
| 已读 | 查询：`GET /api/v1/messages/{messageId}/read-receipts`（`messageId` 为 `message_uuid`），返回 `{readCount, memberIds}`；上报已切至 WS 命令 17，`POST /api/v1/conversations/{id}/read-receipts` 仅过渡保留 |
| 未读 | `GET /api/v1/conversations` 返回 `unreadCount / hasUnread`；`POST /api/v1/conversations/{id}/read` 整会话标记已读 |
| 附件 | `POST /api/v1/attachments/upload-credentials`、`GET /api/v1/attachments/{fileId}/download-url` |
| 健康 | `GET /api/v1/ping`（不限流） |

- 身份只从 access token 取；以 `X-Actor-Member-Id` / `X-Device-Id` 传给 Core/Message，Gateway 不直接读写消息表、不访问对象存储。
- 会话列表先取 Core 会话，再批量取 Message 未读水位合并；Message 不可用时未读降级为 0/false，会话列表仍返回；"标记已读"失败原样透传。
- 下游业务错误码原样透传；网络失败降级 `50301`。

## 限流与请求链路

- 限流在鉴权前执行：`/api/v1/auth/**` 按 IP 每分钟（默认 10），其他 `/api/v1/**` 按 IP 每秒（默认 100）；`/api/v1/ping`、`/actuator/**` 不限；超限 `42901` + `Retry-After`。
- `nightim.gateway.rate-limit.distributed-enabled` 默认 true：Redis Lua `INCR + PEXPIRE` 做多实例共享计数；Redis 异常回退本机固定窗口并 30 秒内不重试，计数 `nightim.gateway.rate.limit.redis.failures`。
- 只有 `nightim.gateway.rate-limit.trusted-proxies` 中的对端地址才采信 `X-Forwarded-For` / `X-Real-IP`，否则一律用 TCP 对端地址。
- `RequestIdFilter` 生成/校验 `X-Request-Id`，写入 MDC 与响应头；内部调用统一走 `InternalRestClients`（连接 2 秒 / 读 3 秒），透传请求 ID。
- Redis 只用于限流计数，健康检查关闭；Redis 故障不阻断 API，也不把 Gateway 标记为 DOWN。
- `server.shutdown=graceful`，最多等待 20 秒；`/actuator/prometheus` 暴露指标，带 `application=night-im-gateway`。

## 验收

- 用例至少覆盖：无 token、过期 token、租户不匹配、被限流四类路径。
- 跨租户请求必须被拒绝，且日志里能查到审计记录。
- 当前覆盖：`RateLimitFilterTest` / `FixedWindowRateLimiterTest`（限流与 Redis 回退、可信代理头）、`InternalRestClientsTest`（请求 ID）、`SyncControllerTest` / `MessageSyncClientTest`（同步透传）、`ReadReceiptControllerTest` / `MessageReadReceiptClientTest`（已读名单）、`AttachmentControllerTest` / `AttachmentClientTest`（附件）、`GatewayApplicationTest`（Prometheus 端点）。

## 已知限制

- `trusted-proxies` 只在单测/本地验证，未在真实 LB 地址下验证。
- 审计目前只落日志，`operation_audit_log` 表尚未建。
- 限流只按 IP，暂无租户/用户维度配额。
