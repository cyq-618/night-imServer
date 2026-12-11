# WebSocket 协议 v1

> 状态：已定案（2026-11-29）。实现阶段：阶段 4c（Connect WebSocket 接入）。
> 权威设计：`tob_im_architecture_design_reviewed_2026-11-28.md` §14；决策记录：ADR-018 ~ ADR-021。
> 本文与设计文档冲突时，以设计文档为准；发现冲突先停下报告，不要自行改代码。

## 1. 范围

覆盖客户端与 Connect 之间的实时通道：

- 首帧鉴权、心跳、断线检测。
- 消息发送、服务端持久化 ACK、消息推送。
- 客户端接收 ACK、已读回执。
- 错误返回与踢下线。

不覆盖：

- 登录、租户选择、token 刷新（HTTPS API，见设计文档 §5.1、ADR-018/019）。
- 历史消息查询、会话列表（HTTPS API）。
- 附件上传下载（对象存储预签名 URL，阶段 7）。
- 服务间 gRPC 与 RocketMQ 事件（见设计文档 §9、§14.3）。

## 2. 传输与握手

| 项 | 约定 |
|---|---|
| 协议 | WSS，TLS 在 LB/WAF 卸载或透传 |
| 地址 | `wss://<connect-host>/ws` |
| 子协议 | `im.v1.protobuf`，客户端必须在 `Sec-WebSocket-Protocol` 声明 |
| 帧类型 | 只接受二进制帧；文本帧返回 `ERROR` 并关闭 |
| 路由 | 公网 LB 直接转发到 Connect，不经过 Gateway |
| 凭证位置 | 握手阶段不带凭证；JWT 只出现在首帧 `AUTH`，不得放 URL/query |

握手成功后连接处于 `UNAUTHENTICATED` 状态，**10 秒内必须发送 `AUTH` 帧**。超时、首帧不是 `AUTH`、验签失败都关闭连接。

## 3. 首帧鉴权

### 3.1 流程

1. 客户端建立 WSS 连接，声明子协议 `im.v1.protobuf`。
2. 客户端发送 `AUTH`，payload 携带 access token。
3. Connect 使用 Gateway 暴露的内网 JWKS 本地验签 JWT（RS256，按 `kid` 缓存公钥）。
4. 校验通过后，Connect 从 claims 取出 `sub`(user_id)、`tenant_id`、`member_id`、`device_id`，绑定到连接上下文。
5. Connect 异步注册 Presence：Key 为 `nightim:presence:{tenant_id}:{member_id}:{device_id}`，Hash 字段 `node_id / connection_id / expire_at`，TTL 与心跳匹配（默认 120 秒），不得在 EventLoop 上阻塞。
6. 注册不等待 Redis 返回即回复 `AUTH_RESULT.success=true` 并下发 `heartbeat_interval_ms`；Presence 是可重建的路由缓存，Redis 异常只记录告警，不阻断 AUTH。

> 阶段 5 实现说明：同设备新连接注册会覆盖旧连接的路由；旧连接的心跳续期与断开清理因 `connection_id` 不匹配而自动失效。同一设备的多条连接中只有最新一条可被 Dispatch 路由。

### 3.2 JWT 要求

必须包含且校验：

- `iss`、`aud`、`exp`、`iat`、`jti`。
- `sub` = `user_id`。
- `tenant_id` = 租户 ID。
- `member_id` = 租户成员 ID。
- `device_id` = 设备 ID。
- `type` = `access`。
- `roles`。

claim 命名以 Gateway `JwtService` 实际签发为准（2026-11-30 对齐）；不允许 Connect 同时兼容多套命名。
允许 60 秒时钟偏差。缺失任一必填 claim 按 `INVALID_TOKEN` 处理。

### 3.3 失败与限制

| 场景 | 处理 |
|---|---|
| 10 秒内未收到 `AUTH` | 关闭连接（1008），记录指标 |
| 首帧不是 `AUTH` | 返回 `ERROR UNAUTHENTICATED`，计一次失败；累计 3 次关闭 |
| token 过期 | 返回 `AUTH_RESULT`，`error.code=TOKEN_EXPIRED`，关闭；客户端刷新 token 后重连 |
| token 无效/签名失败/缺 claim | `INVALID_TOKEN`，关闭 |
| 成员已禁用/离职（启用状态检查时） | `MEMBER_DISABLED`，关闭；未启用时依靠 KICK + token 过期窗口 |
| 同一连接重复 `AUTH` | 已认证后收到 `AUTH` 返回 `ALREADY_AUTHENTICATED`，不改变绑定 |

未认证连接默认限制：单 IP 最多 20 条并发未认证连接、10 次握手/秒；超过直接关闭。限制值可配置，但必须存在，防止只握手不认证占用资源。

`AUTH` 帧内容和 JWT 不得写入日志、Trace 或错误响应；鉴权失败只记录必要的错误码与连接元信息。

### 3.4 连接生命周期

- access token 过期**不主动断开**已认证连接；客户端重连时使用刷新后的 token。
- 连接最大寿命默认 24 小时（带抖动），到期发送 `KICK CONNECTION_EXPIRED` 后关闭，客户端重新建连。
- 禁用、撤销、服务停机通过 `KICK` 立即生效。
- 同一用户允许多条连接；同一 `device_id` 也允许多条连接（例如浏览器多标签页），客户端按 `message_id` 去重。Presence 记录必须包含 `connection_id`，续期与清理都按 `connection_id` 条件操作，禁止按 `device_id` 直接删除；同设备只有最新注册的连接持有路由。

### 3.5 禁用即时性边界

- 已建立连接：禁用、撤销通过 `KICK` 立即断开。
- 新连接：首帧 Auth 只做 JWT 本地验签；在 access token 未过期的窗口内（≤30 分钟），被禁用成员的旧 token 仍可能建立新连接。
- 若要求新连接也立即阻断，阶段 2 增加 Redis 成员状态键检查（例如 `auth:blocked:{tid}:{mid}`，禁用时写入，TTL 覆盖 access token 生命周期）；Connect 鉴权时异步读取，命中返回 `MEMBER_DISABLED`。该检查不改变本文协议。

## 4. Envelope

每个 WebSocket 二进制帧承载一个 `WsEnvelope`，不做额外长度前缀（WebSocket 帧本身有边界）。

```proto
syntax = "proto3";
package im.ws.v1;

message WsEnvelope {
  uint32 protocol_version = 1;  // 当前 1
  Command command = 2;
  string request_id = 3;        // 客户端生成，服务端在响应中回显
  string client_msg_id = 4;     // SEND_MESSAGE 由客户端设置；SEND_ACK / MESSAGE 回显原始值
  int64 timestamp = 5;          // 帧创建时间，毫秒
  oneof body {
    AuthRequest auth = 10;
    AuthResult auth_result = 11;
    Ping ping = 12;
    Pong pong = 13;
    SendMessageRequest send_message = 14;
    SendMessageAck send_ack = 15;
    MessagePush message_push = 16;
    ClientAck client_ack = 17;
    reserved 18; // 原 ReadReceipt：随命令 14 废弃
    ClientAckResult client_ack_result = 19;
    RecallPush recall_push = 20;
    ReadReceiptBatch read_receipt_batch = 21;
    ReadReceiptAck read_receipt_ack = 22;
    ErrorInfo error = 90;
    Kick kick = 91;
  }
}

enum Command {
  COMMAND_UNSPECIFIED = 0;
  AUTH = 1;
  AUTH_RESULT = 2;
  PING = 3;
  PONG = 4;
  SEND_MESSAGE = 10;
  SEND_ACK = 11;
  MESSAGE = 12;
  CLIENT_ACK = 13;
  reserved 14; // 原 READ_RECEIPT：编号禁止复用
  CLIENT_ACK_RESULT = 15;
  MESSAGE_RECALLED = 16;
  READ_RECEIPT_BATCH = 17; // 已读批量上报（2026-12-08 改版，替代 HTTP 上报）
  READ_RECEIPT_ACK = 18;   // 服务端已投递 MQ 的受理回执
  ERROR = 90;
  KICK = 91;
}
```

约定：

- `tenant_id`、`member_id`、`device_id` 不进入客户端帧；由连接鉴权上下文绑定，服务端不信任客户端自报值。
- `request_id` 用于请求-响应关联；服务端在 `SEND_ACK`、`AUTH_RESULT`、`CLIENT_ACK_RESULT`、`ERROR` 中回显。
- `client_msg_id` 是发送幂等键，全系统全局唯一；同一次发送的所有重试必须复用。
- 未知字段按 Protobuf 规则忽略；未知命令返回 `UNSUPPORTED_COMMAND`，不断连。
- 迁移状态（2026-12-08）：命令 14 已 reserved；新增命令 17/18（已读上报改走长连接，HTTP 上报待下线），完整定义与客户端规则见 `docs/architecture/read-receipt-mq-redesign.md`。

## 5. 命令与 Payload

| 命令 | 方向 | 用途 |
|---|---|---|
| `AUTH` | C → S | 首帧鉴权 |
| `AUTH_RESULT` | S → C | 鉴权结果与心跳参数 |
| `PING` | C → S | 心跳 |
| `PONG` | S → C | 心跳响应 |
| `SEND_MESSAGE` | C → S | 发送消息 |
| `SEND_ACK` | S → C | 持久化 ACK / 幂等结果 |
| `MESSAGE` | S → C | 消息推送 |
| `CLIENT_ACK` | C → S | 客户端接收 ACK（批量） |
| `CLIENT_ACK_RESULT` | S → C | 客户端显式请求时的 ACK 处理结果 |
| 14（原 `READ_RECEIPT`） | - | **已删除**：编号 reserved，服务端返回 `UNSUPPORTED_COMMAND` |
| `MESSAGE_RECALLED` | S → C | 消息撤回实时推送（增量命令） |
| `READ_RECEIPT_BATCH` | C → S | 已读批量上报（≤200 条/帧，items 带 sender_id） |
| `READ_RECEIPT_ACK` | S → C | 已读上报已投递 MQ 的受理回执 |
| `ERROR` | S → C | 非致命错误 |
| `KICK` | S → C | 服务端主动踢下线 |

### 5.1 鉴权与心跳

```proto
message AuthRequest {
  string access_token = 1;
}

message AuthResult {
  bool success = 1;
  uint32 heartbeat_interval_ms = 2;
  ErrorInfo error = 3;
}

message Ping {}

message Pong {
  int64 server_timestamp = 1;
}
```

### 5.2 消息发送

```proto
enum MessageType {
  MESSAGE_TYPE_UNSPECIFIED = 0;
  TEXT = 1;
  IMAGE = 2;
  FILE = 3;
  VOICE = 4;
}

message SendMessageRequest {
  string conversation_id = 1;
  MessageType type = 2;
  oneof content {
    string text = 3;
    string file_id = 4;
  }
}

enum AckStatus {
  ACK_STATUS_UNSPECIFIED = 0;
  OK = 1;
  DUPLICATE = 2;
  RETRYABLE = 3;
  REJECTED = 4;
}

message SendMessageAck {
  AckStatus status = 1;
  string message_id = 2;     // DUPLICATE 时为空
  string conversation_id = 3;
  int64 seq = 4;             // DUPLICATE 时为 0
  int64 server_timestamp = 5;
  ErrorInfo error = 6;
}
```

`SEND_ACK` 语义：

- **只有 MySQL 事务提交成功后才发送 `OK`**；不得在落库前返回成功。
- `client_msg_id` 从 envelope 回显，payload 不重复携带。
- 首次发送成功返回 `message_id` 与 `seq`。
- 幂等重复请求返回 `DUPLICATE`，**不返回原始 `message_id` 和 `seq`**（设计文档 §8.3）。
- 可重试的服务端错误返回 `RETRYABLE`，客户端按退避策略用原 `client_msg_id` 重发。
- 永久业务错误返回 `REJECTED`，不自动重试。

附件消息（`IMAGE` / `FILE` / `VOICE`）发送规则：

1. 先走 HTTPS 申请上传凭证：`POST /api/v1/attachments/upload-credentials`，body `{fileName, fileSize, contentType, checksum?}`；服务端生成 `file_id` 并返回短期 `uploadUrl`（15 分钟）。
2. 客户端用 `uploadUrl` 直传对象存储（PUT），`Content-Type` 必须与申请时一致；文件内容不经过 WebSocket，也不经过 IM 服务。
3. 发送 `SEND_MESSAGE`：`type=IMAGE/FILE/VOICE`，`content` 必须是 `file_id`，**不能携带 `text`**；文本消息则相反，`text` 非空且不能带 `file_id`。
4. 一个 `file_id` 只能绑定一条消息；重复使用返回 `REJECTED 40905`。消息落库时附件从 `PENDING` 变为 `BOUND`，失败整体回滚。
5. 下载走 `GET /api/v1/attachments/{fileId}/download-url`：上传者始终可下载；绑定消息后会话成员可下载；`PENDING` 阶段仅上传者可见。下载 URL 默认 10 分钟有效。
6. 服务端不校验文件是否已真实上传（事务内不做对象存储 HEAD）；未上传或已被删除时由对象存储返回 404。

### 5.3 消息推送

```proto
message MessagePush {
  string message_id = 1;
  string conversation_id = 2;
  int64 seq = 3;
  string sender_member_id = 4;
  MessageType type = 5;
  oneof content {
    string text = 6;
    AttachmentRef attachment = 7;
  }
  int64 client_timestamp = 8;
  int64 server_timestamp = 9;
}

message AttachmentRef {
  string file_id = 1;
  string file_name = 2;
  int64 file_size = 3;
  string content_type = 4;
  string checksum = 5;
}
```

- 发送者的其他设备也会收到该消息；envelope 中回显原始 `client_msg_id`，客户端用 `client_msg_id` / `message_id` 去重。
- 客户端按 `conversation_id + seq` 排序；seq 允许跳号，**不得因不连续自行补拉**。
- 附件只传元数据与 `file_id`，文件内容走对象存储；附件消息的 `text` 为空，客户端读取 `attachment`，再凭 `file_id` 申请下载 URL。

### 5.4 客户端接收 ACK（已读回执已废弃）

```proto
message ClientAck {
  repeated AckItem items = 1;
  bool want_result = 2;  // 显式请求 CLIENT_ACK_RESULT；不设置时保持旧行为（不回帧）
}

message AckItem {
  string message_id = 1;
  string conversation_id = 2;
  int64 seq = 3;
}

message ClientAckResult {
  uint32 accepted_count = 1; // 通过校验并已上报 Dispatch 的条数
  uint32 removed_count = 2;  // Dispatch 实际删除的离线副本条数
  ErrorInfo error = 3;       // 上报失败/超时时返回；成功时不设置
}

// 已废弃：客户端不要使用；命令号 14 保留，禁止复用
message ReadReceipt {
  string conversation_id = 1;
  repeated ReadItem items = 2;
}

// 已废弃：仅随 ReadReceipt 保留，客户端不要使用
message ReadItem {
  string message_id = 1;
  int64 seq = 2;
}
```

- `CLIENT_ACK` 表示客户端已接收并按协议处理，不等于已读。单帧最多 200 条，`conversation_id` 必须为正整数、`seq > 0`，非法项跳过；全部非法返回 `ERROR INVALID_ARGUMENT`。Connect 校验后异步上报 Dispatch，只删除该设备对应会话的离线副本。
- `CLIENT_ACK.want_result=true` 时，Connect 在 Dispatch 返回后回 `CLIENT_ACK_RESULT`：`accepted_count` 是通过校验并上报的条数，`removed_count` 是实际删除的离线副本条数（可能小于 `accepted_count`，表示该设备本就没有对应副本，属正常）。上报失败或超时返回 `error`（`50301 SERVICE_UNAVAILABLE`，可重试），客户端可安全重试同一批 ACK；不设置 `want_result` 时不回帧，保持向后兼容。
- 该校验与回帧只代表离线副本清理结果，不代表已读，也不推进设备同步游标；已读走 `READ_RECEIPT_BATCH`（命令 17）。
- 命令 14（原 `READ_RECEIPT`）已删除：客户端不得再用它上报已读；proto 中已 reserved，服务端收到后按未知命令返回 `ERROR UNSUPPORTED_COMMAND`，不落库。已读请使用命令 17（最多 200 条/帧）；HTTP `POST /api/v1/conversations/{conversationId}/read-receipts` 仅作过渡保留。
- 已读只代表成员阅读事实：发送者不能给自己的消息产生回执；非当前会话成员、跨会话消息、不存在的消息会被丢弃。已读不推进设备同步游标，也不等同于投递 ACK 或客户端接收 ACK。
- 已读名单通过 HTTPS `GET /api/v1/messages/{messageId}/read-receipts` 查询；只返回已读成员，不推断未读（缺少发送时刻成员快照），也没有多端已读实时推送。

### 5.5 消息撤回

```proto
message RecallPush {
  string message_id = 1;
  string conversation_id = 2;
  int64 seq = 3;
  string operator_member_id = 4;
  int64 recalled_at = 5; // epoch millis
}
```

- 撤回通过 HTTPS `POST /api/v1/messages/{messageId}/recall` 发起，不走 WebSocket 上行；发送者本人可在 `NIGHT_IM_MESSAGE_RECALL_WINDOW`（默认 2 分钟）内撤回自己的消息，群主/管理员可在 `NIGHT_IM_MESSAGE_RECALL_ADMIN_WINDOW`（默认 24 小时）内撤回群内他人消息，重复撤回幂等返回首次撤回时间。
- 撤回不物理删除、不改变 `seq`。服务端在事务提交后异步发布 `MessageRecalledEvent`，Dispatch 只向在线设备推送 `MESSAGE_RECALLED`，不写离线副本。
- 客户端收到 `MESSAGE_RECALLED` 后按 `message_id` 定位消息并展示“已撤回”占位；必须按 `message_id` 幂等处理，同一事件可能因 MQ 重投或补偿重复到达。
- 实时推送允许失败。离线期间或推送不可达时，客户端在增量同步后调用 `GET /api/v1/sync/conversations/{conversationId}/recalls?afterRecalledAt=&limit=` 补齐；游标由客户端按 `conversation_id` 持久化，服务端不保存。`scannedThroughRecalledAt` 之前的撤回记录已完整返回；同毫秒边界可能重复返回，按 `message_id` 幂等。
- 消息增量同步（`/api/v1/sync/conversations/{conversationId}/messages`）对已撤回消息返回 `recalled=true`、`recalledAt`，但 `text` 为空且不返回附件引用；客户端不得再从本地旧缓存恢复正文。
- 未升级客户端忽略未知命令 `MESSAGE_RECALLED`；重新同步后仍能通过 `recalled` 字段得到撤回状态。

### 5.6 错误与踢下线

```proto
message ErrorInfo {
  uint32 code = 1;
  string message = 2;
  bool retryable = 3;
  uint32 retry_after_ms = 4;
}

enum KickReason {
  KICK_REASON_UNSPECIFIED = 0;
  TOKEN_REVOKED = 1;
  MEMBER_DISABLED = 2;
  SERVER_SHUTTING_DOWN = 3;
  CONNECTION_EXPIRED = 4;
}

message Kick {
  KickReason reason = 1;
}
```

## 6. 发送与 ACK 时序

```text
Client                     Connect                    Message/MySQL/Dispatch
  |-- SEND_MESSAGE ---------->|                              |
  |   client_msg_id           |-- gRPC SendMessage ---------->|
  |                           |                              |-- 幂等 + seq + 事务提交
  |                           |<-- persisted result ---------|
  |<-- SEND_ACK OK -----------|                              |
  |   message_id + seq        |                              |
  |                           |                              |-- 事务外发布 MQ
  |                           |                              |-- Dispatch 推送
  |<-- MESSAGE ---------------|<-- PushBatch ----------------|
  |-- CLIENT_ACK ------------>|                              |
  |                           |-- ReportClientAck ---------->|
  |<-- CLIENT_ACK_RESULT -----|  (仅 want_result=true)       |
```

规则：

1. 客户端首次发送前把消息与 `client_msg_id` 写入本地待发送队列；收到 `OK` 才标记已发送。
2. 超时/断网/重连重试必须复用原 `client_msg_id`；只有用户发起新消息才生成新 UUID。
3. 收到 `DUPLICATE` 视为已持久化，不重试；等待 `MESSAGE` 推送或后续同步补齐 `message_id/seq`。
4. 收到 `RETRYABLE` 按设计文档 §8.4 的指数退避 + Full Jitter 重试；收到 `RATE_LIMITED`/`retry_after_ms` 优先遵守服务端等待时间。
5. 收到 `REJECTED` 不自动重试，展示失败原因和手动重试入口；手动重试仍复用原 ID。

## 7. 心跳与限额

| 项 | 默认值 | 说明 |
|---|---|---|
| 心跳间隔 | 30 秒 | 客户端发 `PING`，服务端回 `PONG` |
| 心跳超时 | 90 秒 | 服务端 90 秒未收到任何帧则关闭 |
| 单帧上限 | 64 KB | 超过直接关闭（1009） |
| 文本正文 | 16 KB | 超过返回 `PAYLOAD_TOO_LARGE`，不断连 |
| 发送频率 | 20 条/秒/连接 | 超限返回 `RATE_LIMITED` + `retry_after_ms` |
| 附件 | 仅 `file_id` | 文件内容不走 WebSocket；单文件上限 100 MB，可配置 |
| 慢客户端 | 写缓冲上限可配置 | 超限断开并记录指标，具体阈值阶段 4 压测确定 |

以上为第一阶段默认值，需在阶段 8 压测后校准。

## 8. 错误码

应用错误通过 `ERROR` 或 `SEND_ACK.error` 返回；只有协议/鉴权/超限才关闭连接。

| code | 名称 | 说明 | 可重试 |
|---:|---|---|---|
| 40001 | `INVALID_ARGUMENT` | 参数非法 | 否 |
| 40002 | `PAYLOAD_TOO_LARGE` | 正文或帧超过上限 | 否 |
| 40003 | `UNSUPPORTED_PROTOCOL_VERSION` | 协议版本不支持 | 否 |
| 40004 | `UNSUPPORTED_COMMAND` | 未知命令 | 否 |
| 40005 | `MALFORMED_FRAME` | Protobuf 解析失败 | 否 |
| 40101 | `UNAUTHENTICATED` | 未完成鉴权 | 否 |
| 40102 | `TOKEN_EXPIRED` | token 过期 | 刷新后重连 |
| 40103 | `INVALID_TOKEN` | token 无效 | 否 |
| 40104 | `AUTH_TIMEOUT` | 首帧鉴权超时 | 否 |
| 40105 | `AUTH_ATTEMPTS_EXCEEDED` | 鉴权失败次数超限 | 否 |
| 40106 | `ALREADY_AUTHENTICATED` | 已认证连接重复发送 AUTH | 否 |
| 40301 | `FORBIDDEN` | 无权限 | 否 |
| 40302 | `NOT_CONVERSATION_MEMBER` | 不在会话成员范围 | 否 |
| 40303 | `MEMBER_DISABLED` | 成员已禁用/离职 | 否 |
| 40304 | `ACCOUNT_DISABLED` | 账号已禁用 | 否 |
| 40305 | `ATTACHMENT_FORBIDDEN` | 无权访问该附件 | 否 |
| 40307 | `MESSAGE_RECALL_FORBIDDEN` | 无权撤回该消息 | 否 |
| 40401 | `CONVERSATION_NOT_FOUND` | 会话不存在 | 否 |
| 40402 | `MESSAGE_NOT_FOUND` | 消息不存在 | 否 |
| 40409 | `ATTACHMENT_NOT_FOUND` | 附件不存在 | 否 |
| 40901 | `CLIENT_MSG_ID_CONFLICT` | 幂等键冲突且身份不匹配 | 否 |
| 40905 | `ATTACHMENT_ALREADY_BOUND` | 附件已被消息使用 | 否 |
| 40906 | `MESSAGE_RECALL_EXPIRED` | 已超过撤回时间窗口 | 否 |
| 42901 | `RATE_LIMITED` | 触发限流 | 是 |
| 50001 | `INTERNAL` | 服务端内部错误 | 是 |
| 50301 | `UNAVAILABLE` | 依赖不可用 | 是 |
| 50302 | `SERVER_SHUTTING_DOWN` | 服务停机 | 是 |

WebSocket 关闭码约定：

- `1000` 正常关闭。
- `1008` 策略违规（未鉴权、鉴权失败）。
- `1009` 帧过大。
- `1011` 服务端内部错误。

## 9. 版本兼容

- 当前 `protocol_version = 1`，子协议 `im.v1.protobuf`。
- v1 内只做向后兼容的增量修改：新增字段用新字段号，未知字段忽略，不改变已有字段语义。
- `CLIENT_ACK_RESULT` 属于增量命令，只有客户端在 `ClientAck.want_result=true` 时才会收到；未升级的客户端不会收到未知命令，行为不变。
- `MESSAGE_RECALLED` 属于增量命令，只由 Dispatch 主动推送；旧客户端忽略即可，重新同步会通过 `SyncMessageView.recalled` 得到撤回状态。
- 未知命令返回 `UNSUPPORTED_COMMAND`，保持连接。
- 破坏性变更启用 `im.v2.protobuf` 并行，服务端至少同时支持当前版本和上一个 major；旧版本下线前必须通知客户端。

## 10. 多端与 Presence

- 每条连接绑定 `user_id + tenant_id + tenant_member_id + device_id + connection_id`。
- Redis Presence Key 必须包含 `tenant_id`，记录中必须包含 `connection_id`；注册、TTL 续期、断开清理都按 `connection_id` 条件操作，禁止按 `device_id` 直接 `DEL`。
- Dispatch 按成员展开其所有在线设备，再按 Connect 节点聚合 `PushBatch`；Connect 写入该节点上所有相关连接。
- 同一设备多连接允许，客户端按 `message_id` 去重；服务端不把“推送写入 Channel 成功”当成“设备已接收”。

## 11. 暂不实现

- 消息压缩（阶段 8 再评估）。
- JSON 调试通道（不提供；避免双协议）。
- 消息撤回、编辑、输入中状态（不在第一阶段范围）。
- 附件二进制走 WebSocket（禁止）。
- 服务端主动发起的心跳 `PING`（当前只做客户端发起）。
