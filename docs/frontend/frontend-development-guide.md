# night-imServer 聊天客户端前端开发参考文档

> 版本：v1.2（2026-12-03）
> 适用：企业 IM 聊天客户端（PC Web），React + TypeScript
> 权威来源：后端代码（`gateway/`、`core/`、`message/`、`connect/`）、[WebSocket 协议](../api/websocket-protocol.md)、[AGENTS.md](../../AGENTS.md)
> 冲突处理：本文与后端代码或协议文档冲突时，以后端代码/协议文档为准，并先停下来报告，不要自行猜测字段。
> v1.2 变更：新增消息与附件搜索，详细接入说明拆到 [message-search-integration.md](./message-search-integration.md)。

---

## 0. 一页速览（先读这一页）

前端只对接两个入口：

| 通道 | 地址 | 用途 |
| --- | --- | --- |
| HTTPS API | Gateway，默认 `http://<gateway>:8081` | 登录、租户选择、会话、群、通讯录、同步、已读查询、撤回/撤回补偿、附件凭证 |
| WSS | Connect，默认 `ws://<connect>:8085/ws` | 首帧鉴权、心跳、发消息、收消息、接收 ACK、已读上报、撤回推送、踢下线 |

必须记住的 11 条红线：

1. `tenant_id`、`member_id`、`device_id` **只从 access token 取**，前端请求里不要传，传了后端也不信。
2. 发送消息只有 WebSocket `SEND_MESSAGE`，**没有 HTTP 发送接口**。
3. `client_msg_id` 是全局幂等键：一次发送从生成到最终成功/失败，**所有重试必须复用同一个 UUID**。
4. 只有收到 `SEND_ACK.status=OK` 才算持久化成功；`DUPLICATE` 表示已持久化，但**不返回** `message_id` 和 `seq`。
5. `seq` 会话内单调递增但**允许跳号**；客户端不得因为 seq 不连续自行补拉。
6. 设备同步游标由**客户端**按 `device_id + conversation_id` 持久化，服务端没有游标表。
7. 只有 MySQL 提交后的 `SEND_ACK` 才是持久化 ACK；`CLIENT_ACK` 是接收确认，已读上报（WS 命令 17）是已读，三者不能混用。
8. 已读查询只返回**已读成员名单**，不返回未读名单，也没有实时已读推送。
9. 撤回走 **HTTP 接口**；已读上报改走 **WebSocket 命令 17**（HTTP 上报仅过渡保留）；撤回事件通过 WS 推送 + 同步补偿触达其他端（已实现）。
10. 附件内容直传对象存储，WebSocket 只传 `file_id`，不传二进制。
11. 当前后端**没有 CORS 配置**，本地开发必须用 Vite 代理；浏览器不要直连 Gateway 的跨域地址。

当前后端已知缺口（前端要先按降级方案做，不要自己造接口）：

- 没有历史消息**向前翻页**（`beforeSeq`），只有 `afterSeq` 向后同步。
- 会话列表**没有最后一条消息预览**；未读数/红点来自会话列表的 `unreadCount / hasUnread`。
- 没有消息编辑、输入中状态、在线状态、已读实时推送；消息撤回、撤回补偿与 ES 搜索接口已实现。
- 没有 HTTP 发消息接口。
- 没有 CORS 配置。
- 已读上报走 WS 命令 17（HTTP 仅过渡）；已读查询、撤回与撤回补偿走 HTTP，契约见 §3.8 / §3.9 / §5.7。

---

## 1. 产品范围

### 1.1 本期范围（仅聊天客户端）

- 登录、租户选择、刷新 token、退出登录。
- 会话列表、单聊发起、群聊创建。
- 聊天窗口：文本消息、图片/文件/语音消息（附件）。
- 消息发送状态、失败重试、断线重连。
- 消息多端同步、离线缓存快速预览。
- 已读回执上报（HTTP）与已读名单查询。
- 消息撤回（发送者撤回自己的消息、群主/管理员撤回群内他人消息、已撤回占位、撤回事件同步）。
- 通讯录：部门树、部门成员、成员搜索。
- 群管理基础能力：建群、加人、移除、改角色、退群、解散。

### 1.2 不在本期范围

- 租户/成员/部门管理后台（`/api/v1/admin/**` 不在客户端使用）。
- 运营后台、套餐、审计。
- 消息编辑、转发、收藏、表情回复。
- 输入中状态、在线状态、朋友圈/动态。
- 音视频通话。
- 多语言（可预留 i18n 结构，但本期只做中文）。

---

## 2. 技术栈与工程规范

### 2.1 推荐技术栈

| 类别 | 选型 | 说明 |
| --- | --- | --- |
| 框架 | React 19（或团队现有 18.x）+ TypeScript 5.x | `strict: true`，禁止 `any` 泛滥 |
| 构建 | Vite | 本地代理 Gateway，生产由 Nginx 托管静态资源 |
| 路由 | React Router | 登录、租户选择、聊天主界面 |
| 服务端状态 | TanStack Query v5 | 会话、群、通讯录、同步、已读查询 |
| 客户端状态 | Zustand | 会话 session、WS 连接、发送队列、UI 状态 |
| 样式 | Tailwind CSS + shadcn/ui + Radix | 统一设计 token，禁止散落魔法色值 |
| 图标 | lucide-react | 统一图标库 |
| Protobuf | protobufjs（推荐由 `common/src/main/proto/im/ws/v1/ws_protocol.proto` 生成 TS 类型） | 不要手写枚举数值 |
| 本地存储 | idb（IndexedDB） | 消息缓存、设备游标、待发送队列 |
| 表单/校验 | react-hook-form + zod | 登录、建群、加人 |
| 时间 | date-fns | 消息时间分组、相对时间 |
| 长列表 | react-virtuoso 或 @tanstack/react-virtual | 消息与会话虚拟化 |
| 测试 | Vitest + React Testing Library + MSW + Playwright | 单测、组件、HTTP mock、E2E |
| 质量 | ESLint + Prettier + `tsc --noEmit` | CI 必须全绿 |

### 2.2 目录结构（Feature-Sliced）

```text
src/
  app/                 # 应用入口、Provider、路由、全局样式
  pages/               # 路由页面：login、tenant-select、chat、contacts
  features/
    auth/              # 登录、租户选择、token 刷新
    session/           # 当前用户/租户/设备
    conversation/      # 会话列表、创建单聊
    message/           # 消息列表、发送状态机、消息气泡
    sync/              # 设备游标、增量同步、离线预览
    read/              # 已读上报与已读名单
    attachment/        # 上传凭证、直传、下载 URL
    group/             # 建群、成员管理
    directory/         # 部门树、成员搜索
  entities/            # 领域类型与纯函数（message、conversation、member）
  shared/
    api/               # HTTP client、ApiResponse 解包、错误映射
    ws/                # WS client、protobuf 编解码、重连、心跳
    storage/           # IndexedDB schema 与读写
    ui/                # Button、Dialog、Avatar、EmptyState 等
    lib/               # uuid、backoff、debounce、logger
    config/            # 环境变量与常量
  workers/             # 可选：SharedWorker 统一维护单条 WS
```

规则：

- 页面只做组合，不直接写 fetch/WebSocket。
- 每个 feature 暴露 `api.ts`、`model.ts`、`ui/`、`hooks/`。
- `entities` 不依赖 `features`；`features` 之间不互相 import，公共能力下沉到 `shared`。
- 禁止在组件里直接读 `localStorage`，统一走 `shared/storage`。

### 2.3 环境变量

```bash
VITE_API_BASE_URL=http://192.168.10.105:8081
VITE_WS_URL=ws://192.168.10.107:8085/ws
VITE_WS_SUBPROTOCOL=im.v1.protobuf
```

生产环境使用 `https://` 与 `wss://`；本地开发使用 Vite 代理：

```ts
// vite.config.ts
server: {
  proxy: {
    '/api': {
      target: process.env.VITE_API_BASE_URL ?? 'http://192.168.10.105:8081',
      changeOrigin: true,
    },
  },
}
```

WebSocket 不走 Vite 代理也能连（Connect 支持直接握手），但要把 `VITE_WS_URL` 指向可达的 Connect 节点。

---

## 3. HTTP 契约

### 3.1 统一响应

所有 HTTP 接口返回：

```ts
interface ApiResponse<T> {
  code: number;        // 0 = 成功；其他为业务错误码
  message: string;
  data: T | null;
  requestId: string | null; // 成功时可能为 null，关联日志请用响应头 X-Request-Id
}
```

约定：

- 错误码前三位就是 HTTP 状态码，例如 `40107` → HTTP 401，`40905` → HTTP 409。
- 业务错误时 `data` 为 `null`，`message` 是可直接展示的中文。
- 429 响应带 `Retry-After` 响应头。
- 统一在 `shared/api` 解包：`code !== 0` 抛 `ApiError { code, message, requestId, retryable }`。

### 3.2 认证接口

| 方法 | 路径 | 鉴权 | 请求 | 响应 |
| --- | --- | --- | --- | --- |
| POST | `/api/v1/auth/login` | 否 | `{username, password, deviceId, platform}` | `TokenResponse` |
| POST | `/api/v1/auth/select-tenant` | 否 | `{selectionToken, tenantId, deviceId, platform}` | `TokenResponse` |
| POST | `/api/v1/auth/refresh` | 否 | `{refreshToken}` | `TokenResponse` |
| POST | `/api/v1/auth/logout` | 否 | `{refreshToken}` | `null` |
| GET | `/api/v1/auth/jwks` | 否 | 无 | JWKS |

`TokenResponse`：

```ts
type TokenResponse = {
  status: 'AUTHENTICATED' | 'TENANT_SELECTION_REQUIRED';
  accessToken?: string;
  refreshToken?: string;
  expiresIn?: number;          // 秒，access token 有效期，默认 1800
  selectionToken?: string;     // 仅在需要选择租户时返回
  selectionExpiresIn?: number; // 秒，默认 300
  tenant?: TenantSummary;      // 已认证时返回
  tenants?: TenantSummary[];   // 需要选择租户时返回
};

type TenantSummary = {
  tenantId: number;
  tenantCode: string;
  tenantName: string;
  memberId: number;
  displayName: string;
  roles: string[];
};
```

登录流程：

1. `POST /login`。
2. `status=AUTHENTICATED`：保存 token，进入聊天。
3. `status=TENANT_SELECTION_REQUIRED`：展示 `tenants`，用户选择后 `POST /select-tenant`，再保存返回的 token。

注意：

- `deviceId` 必须是稳定 UUID，首次生成后持久化；换设备才换。
- `platform` 传 `WEB`。
- access token 默认 30 分钟；refresh token 默认 7 天，且**刷新会轮换**：旧 refresh token 立即失效，必须原子替换保存新的 refresh token。
- 如果 refresh token 被重复使用，服务端会撤销整个 token family，返回 `40110`，此时必须强制重新登录。

### 3.3 当前用户

| 方法 | 路径 | 响应 |
| --- | --- | --- |
| GET | `/api/v1/me` | `{userId, tenantId, memberId, deviceId, roles}` |

### 3.4 会话

| 方法 | 路径 | 请求 | 响应 |
| --- | --- | --- | --- |
| POST | `/api/v1/conversations/single` | `{peerMemberId: number}` | `ConversationDetail` |
| GET | `/api/v1/conversations` | 无 | `ConversationSummary[]` |
| GET | `/api/v1/conversations/{conversationId}` | 无 | `ConversationDetail` |
| POST | `/api/v1/conversations/{conversationId}/read` | 无 | `{conversationId, lastReadSeq}`，整会话标记已读 |

```ts
type ConversationSummary = {
  conversationId: number;
  conversationType: 'SINGLE' | 'GROUP';
  groupId: number | null;
  title: string;
  peerMemberId: number | null;
  peerAvatarUrl: string | null;
  memberCount: number;
  lastSeq: number;
  createdAt: string;  // LocalDateTime
  updatedAt: string;
  unreadCount: number; // 水位近似值，允许 seq 跳号少量偏差
  hasUnread: boolean;  // 红点
};

type ConversationDetail = {
  conversationId: number;
  conversationType: 'SINGLE' | 'GROUP';
  groupId: number | null;
  title: string;
  peerMemberId: number | null;
  memberCount: number;
  lastSeq: number;
  createdAt: string;
  members: ConversationMember[];
};

type ConversationMember = {
  memberId: number;
  displayName: string;
  avatarUrl: string | null;
  memberNo: string | null;
  joinedAt: string;
};
```

服务端按 `updated_at DESC, id DESC` 返回会话列表。**没有**最后消息预览；`unreadCount / hasUnread` 由 Message 的水位计算后合并，Message 不可用时降级为 `0/false`，不影响会话列表。未读数是水位近似值，不能替代逐消息已读回执；客户端不要自行用本地数据覆盖服务端红点。

### 3.5 群组

| 方法 | 路径 | 请求 | 响应 |
| --- | --- | --- | --- |
| POST | `/api/v1/groups` | `{name, memberIds}` | `GroupDetail` |
| GET | `/api/v1/groups` | 无 | `GroupSummary[]` |
| GET | `/api/v1/groups/{groupId}` | 无 | `GroupDetail` |
| POST | `/api/v1/groups/{groupId}/members` | `{memberIds}` | `GroupDetail` |
| DELETE | `/api/v1/groups/{groupId}/members/{memberId}` | 无 | `GroupDetail` |
| PATCH | `/api/v1/groups/{groupId}/members/{memberId}/role` | `{role}` | `GroupDetail` |
| POST | `/api/v1/groups/{groupId}/leave` | 无 | `null` |
| DELETE | `/api/v1/groups/{groupId}` | 无 | `null`（解散） |

约束：

- `name` 必填，最长 128。
- `memberIds` 最多 1000；群成员上限 1000。
- 角色枚举：`OWNER` / `ADMIN` / `MEMBER`；只有 `OWNER` 能设置/取消 `ADMIN`；`OWNER` 不能通过改角色接口授予或转移。
- 群主退群、解散受 `40904 GROUP_OWNER_RESTRICTED` 限制。
- 退群/解散返回 `null`，前端需要重新拉会话列表并清理本地缓存。

```ts
type GroupSummary = {
  groupId: number;
  name: string;
  ownerMemberId: number;
  myRole: 'OWNER' | 'ADMIN' | 'MEMBER';
  conversationId: number;
  memberCount: number;
  createdAt: string;
};

type GroupDetail = {
  groupId: number;
  name: string;
  ownerMemberId: number;
  myRole: 'OWNER' | 'ADMIN' | 'MEMBER';
  conversationId: number;
  createdAt: string;
  members: GroupMember[];
};

type GroupMember = {
  memberId: number;
  displayName: string;
  avatarUrl: string | null;
  memberNo: string | null;
  role: 'OWNER' | 'ADMIN' | 'MEMBER';
  joinedAt: string;
};
```

### 3.6 通讯录

| 方法 | 路径 | 查询参数 | 响应 |
| --- | --- | --- | --- |
| GET | `/api/v1/directory/departments` | 无 | `DepartmentNode[]` |
| GET | `/api/v1/directory/departments/{departmentId}/members` | `includeChildren=false` | `DirectoryMember[]` |
| GET | `/api/v1/directory/members` | `keyword?`、`departmentId?`、`includeChildren=false`、`limit=50` | `DirectoryMember[]` |

```ts
type DepartmentNode = {
  id: number;
  name: string;
  sortOrder: number;
  children: DepartmentNode[];
};

type DirectoryMember = {
  memberId: number;
  displayName: string;
  avatarUrl: string | null;
  memberNo: string | null;
  departments: { id: number; name: string }[];
};
```

### 3.7 设备同步

| 方法 | 路径 | 查询参数 | 响应 |
| --- | --- | --- | --- |
| GET | `/api/v1/sync/conversations` | 无 | `ConversationWatermark[]` |
| GET | `/api/v1/sync/conversations/{conversationId}/messages` | `afterSeq=0`、`limit=100` | `ConversationSync` |
| GET | `/api/v1/sync/offline/conversations/{conversationId}` | `afterSeq=0`、`limit=100` | `OfflineCache` |

```ts
type ConversationWatermark = {
  conversationId: number;
  conversationType: 'SINGLE' | 'GROUP';
  lastSeq: number;
};

type ConversationSync = {
  conversationId: number;
  conversationType: 'SINGLE' | 'GROUP';
  conversationLastSeq: number;
  scannedThroughSeq: number;
  hasMore: boolean;
  messages: SyncMessage[];
};

type SyncMessage = {
  messageId: string;       // 消息 UUID
  conversationId: string;  // 注意：这里是字符串
  seq: number;
  senderMemberId: number;
  clientMsgId: string;
  msgType: 'TEXT' | 'IMAGE' | 'FILE' | 'VOICE';
  text: string | null;
  fileId: string | null;
  fileName: string | null;
  fileSize: number;
  contentType: string | null;
  checksum: string | null;
  serverTimestamp: number; // epoch millis
  recalled: boolean;       // 已撤回时 text/file* 为空
  recalledAt: number | null; // epoch millis
};

type OfflineCache = {
  conversationId: number;
  cachedThroughSeq: number;
  hasMore: boolean;
  messages: SyncMessage[];
};
```

分页默认 100、上限 200。服务端用 `limit + 1` 判断 `hasMore`。

### 3.8 已读回执

上报（WS 命令 17，本客户端使用；HTTP 接口仅过渡保留）：

| 方法 | 路径 | 请求 | 响应 |
| --- | --- | --- | --- |
| POST | `/api/v1/conversations/{conversationId}/read-receipts` | `{items: [{messageId, seq}]}` | `{acceptedCount, recordedCount}` |

查询（既有接口）：

| 方法 | 路径 | 响应 |
| --- | --- | --- |
| GET | `/api/v1/messages/{messageId}/read-receipts` | `{readCount, memberIds: string[]}` |

```ts
type ReadReportRequest = {
  items: { messageId: string; seq: number }[];
};

type ReadReportResult = {
  acceptedCount: number; // 通过校验的条数
  recordedCount: number; // 本次新增的已读成员数（按消息累加，重复项不计）
};

type ReadReceiptView = {
  readCount: number;
  memberIds: string[]; // 已读成员 ID；没有 readAt，不分页
};
```

- 单次最多 200 条；`messageId` 是消息 UUID，`seq > 0`。
- 幂等：重复上报同一批不会重复添加已读成员，也不会产生重复成员 ID。
- 只上报对方发送的消息；已读上报**不推进**设备同步游标。
- 查询返回 `readCount + memberIds`；不返回 `readAt`，**不返回未读名单**，不分页，一次返回全部已读成员 ID。
- 没有实时已读推送，需要时主动查询。
- 后端现状：已读上报走 WS `READ_RECEIPT_BATCH`（命令 17）；HTTP `POST /api/v1/conversations/{conversationId}/read-receipts` 仅过渡保留，新客户端优先用 WS。
- V9 起后端统一返回 `{readCount, memberIds}`（`memberIds` 为字符串数组）；旧的 `{memberId, readAt}[]` 不再返回。

### 3.9 消息撤回

| 方法 | 路径 | 请求 | 响应 |
| --- | --- | --- | --- |
| POST | `/api/v1/messages/{messageId}/recall` | 无（`messageId` 在路径） | `{messageId, conversationId, recalledAt}` |
| POST | `/api/v1/search/messages` | `MessageSearchRequest` | `{items, nextCursor}` |

```ts
type RecallResult = {
  messageId: string;
  conversationId: number;
  recalledAt: number; // epoch millis
};
```

- 发送者本人可在默认 2 分钟内撤回自己的消息（`NIGHT_IM_MESSAGE_RECALL_WINDOW` 可配）；群主/管理员可在默认 24 小时内撤回群内他人消息（`NIGHT_IM_MESSAGE_RECALL_ADMIN_WINDOW` 可配）。前端不自行判断权限，只按错误码提示。
- 撤回**不物理删除**，保留 `message_id` 和 `seq`，只把消息置为撤回状态；同步和推送都返回撤回标记。
- 幂等：重复撤回已撤回消息返回成功和原 `recalledAt`，不重复报错。
- 错误码：`40307 MESSAGE_RECALL_FORBIDDEN`（无权撤回该消息，如普通成员撤回他人消息）、`40402 MESSAGE_NOT_FOUND`（消息不存在）、`40906 MESSAGE_RECALL_EXPIRED`（超出对应时间窗口）。
- 撤回结果传播：WS `MESSAGE_RECALLED`（命令 16）+ 同步补偿接口，见 §9.3。

### 3.10 附件

| 方法 | 路径 | 请求 | 响应 |
| --- | --- | --- | --- |
| POST | `/api/v1/attachments/upload-credentials` | `{fileName, fileSize, contentType, checksum?}` | `UploadCredential` |
| GET | `/api/v1/attachments/{fileId}/download-url` | 无 | `DownloadUrl` |

```ts
type UploadCredential = {
  fileId: string;
  uploadUrl: string;   // 预签名 PUT，默认 15 分钟
  contentType: string;
  expiresAt: number;   // epoch millis
};

type DownloadUrl = {
  fileId: string;
  fileName: string;
  fileSize: number;
  contentType: string;
  downloadUrl: string; // 默认 10 分钟
  expiresAt: number;
};
```

### 3.11 消息与附件搜索

> 完整接入说明（字段约束、检索语义、分页规则、错误码与验收清单）见 [message-search-integration.md](./message-search-integration.md)。本节只保留速查契约。

| 方法 | 路径 | 请求 | 响应 |
| --- | --- | --- | --- |
| POST | `/api/v1/search/messages` | `MessageSearchRequest` | `{items, nextCursor}` |

```ts
type MessageSearchRequest = {
  keyword?: string;              // 消息正文或文件名，最多 200 字符
  conversationId?: number;       // 不传则在当前成员全部活跃会话内搜索
  senderMemberId?: number;
  msgType?: "TEXT" | "IMAGE" | "FILE" | "VOICE";
  hasAttachment?: boolean;       // true 只看附件消息
  startTime?: number;            // epoch millis
  endTime?: number;
  limit?: number;                // 默认 20，最大 50
  cursor?: string;               // 上一页的 nextCursor
};

type MessageSearchItem = {
  messageId: string;             // 消息 UUID
  conversationId: number;
  conversationType: "SINGLE" | "GROUP";
  seq: number;
  senderMemberId: number;
  msgType: string;
  snippet: string;               // 命中片段，[[H]]...[[/H]] 是命中标记
  fileName: string | null;
  fileSize: number | null;
  contentType: string | null;
  createdAt: number;             // epoch millis
};

type MessageSearchResponse = {
  items: MessageSearchItem[];
  nextCursor: string | null;     // null 表示没有下一页
};
```

- 至少提供一个真正的过滤条件（关键词、发送人、消息类型、是否有附件、时间范围）；只传 `conversationId` 不足。
- 权限由后端收敛：只搜索当前成员仍在的活跃会话，自动带 `tenant_id`；已撤回消息不会出现在结果中。
- 附件搜索用 `hasAttachment: true` 或 `msgType: "FILE"/"IMAGE"/"VOICE"`，匹配的是文件名与元数据，**不解析文件内容**。
- 分页：把 `nextCursor` 原样传回 `cursor`；为空表示结束。不要用页码。
- `snippet` 渲染前必须先转义文本，再把 `[[H]]`/`[[/H]]` 替换为 `<mark>`，禁止直接 `dangerouslySetInnerHTML`。
- 新消息索引有约 1 秒延迟；ES 未启用或不可用时返回 `50301`，前端展示“搜索暂不可用”，不要清空本地消息。
- 搜索结果点击后用 `messageId + conversationId` 定位本地消息；本地没有时走消息同步补齐，不要为每条搜索结果单独拉全文。

---

## 4. 认证与会话管理

### 4.1 Token 存储

- access token 只放内存（Zustand），不写 localStorage。
- refresh token 需要跨刷新保留，推荐 `sessionStorage` 或受限的 localStorage；如果后续后端支持 HttpOnly Cookie，优先迁移。
- 任何 token 都禁止进入 URL、日志、埋点、错误上报。
- 退出登录：调用 `/logout`，清空内存 token、sessionStorage、IndexedDB 中的会话/消息缓存，断开 WS。

### 4.2 刷新策略

- 请求前检查 access token 是否在 60 秒内过期，是则先刷新。
- 收到 401（`40101`/`40102`/`40103`）时触发一次刷新，成功后重放原请求一次；失败则跳登录。
- 刷新必须**单飞**：并发请求共享同一个 refresh Promise，避免 refresh token 轮换导致互相失效。
- 刷新返回新的 access token 和新的 refresh token，必须原子替换。

### 4.3 登录页状态

- 登录中：按钮 loading，禁止重复提交。
- 错误：`40107` 提示“账号或密码错误”；`40304` 提示“账号已禁用”；`42901` 提示稍后再试。
- 需要选择租户：展示租户列表，选择后调 `/select-tenant`；selection token 5 分钟有效，过期回到登录页。

---

## 5. WebSocket 协议

### 5.1 连接

- 地址：`ws(s)://<connect-host>/ws`
- 子协议：`im.v1.protobuf`，握手时必须在 `Sec-WebSocket-Protocol` 声明。
- 只接受二进制帧；文本帧会被 `ERROR` 并关闭。
- 握手不带 token；连接后 **10 秒内**发送 `AUTH`，否则关闭。
- JWT 只放 `AUTH` payload，禁止放 URL/query。

### 5.2 Envelope

每个二进制帧是一个 `WsEnvelope`（protobuf）：

```proto
message WsEnvelope {
  uint32 protocol_version = 1;  // 当前 1
  Command command = 2;
  string request_id = 3;        // 客户端生成 UUID，服务端响应回显
  string client_msg_id = 4;     // 发送消息时设置
  int64 timestamp = 5;          // 毫秒
  oneof body { ... }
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
  reserved 14;
  reserved "READ_RECEIPT";
  CLIENT_ACK_RESULT = 15;
  READ_RECEIPT_BATCH = 17;
  READ_RECEIPT_ACK = 18;
  ERROR = 90;
  KICK = 91;
}
```

真实 proto 文件：`common/src/main/proto/im/ws/v1/ws_protocol.proto`。前端用 protobufjs/ts-proto 生成类型，不要手写枚举。

### 5.3 鉴权与心跳

```proto
message AuthRequest { string access_token = 1; }

message AuthResult {
  bool success = 1;
  uint32 heartbeat_interval_ms = 2;
  ErrorInfo error = 3;
}

message Ping {}
message Pong { int64 server_timestamp = 1; }
```

- 连接后立即发 `AUTH`。
- `AUTH_RESULT.success=true` 后开始心跳；默认 30 秒发 `PING`，90 秒无任何帧服务端会关闭。
- 等待 `AUTH_RESULT` 超时 10 秒：关闭并重连。
- `AUTH_RESULT.error.code`：
  - `TOKEN_EXPIRED`：刷新 token 后重连。
  - `INVALID_TOKEN` / `MEMBER_DISABLED` / `ACCOUNT_DISABLED`：停止重连，跳登录或提示禁用。
  - `ALREADY_AUTHENTICATED`：忽略重复 AUTH。

### 5.4 发送消息

```proto
enum MessageType {
  MESSAGE_TYPE_UNSPECIFIED = 0;
  TEXT = 1;
  IMAGE = 2;
  FILE = 3;
  VOICE = 4;
}

message SendMessageRequest {
  string conversation_id = 1; // 必须是正整数字符串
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
  string message_id = 2; // DUPLICATE 时为空
  string conversation_id = 3;
  int64 seq = 4;         // DUPLICATE 时为 0
  int64 server_timestamp = 5;
  ErrorInfo error = 6;
}
```

规则：

- `TEXT`：`text` 非空、`file_id` 为空；正文上限 16 KB。
- `IMAGE/FILE/VOICE`：`file_id` 非空、`text` 为空。
- 单帧上限 64 KB。
- 发送频率 20 条/秒/连接，超限 `42901 RATE_LIMITED`，带 `retry_after_ms`。
- `SEND_ACK` 通过 envelope 的 `client_msg_id` 回显，payload 里没有这个字段。

### 5.5 接收消息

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

- 发送者的其他设备也会收到；用 `message_id` 和 `client_msg_id` 去重。
- 按 `conversation_id + seq` 排序。
- 附件消息 `text` 为空，读 `attachment`，再凭 `file_id` 申请下载 URL。

### 5.6 接收 ACK

```proto
message ClientAck {
  repeated AckItem items = 1;
  bool want_result = 2;
}

message AckItem {
  string message_id = 1;
  string conversation_id = 2;
  int64 seq = 3;
}

message ClientAckResult {
  uint32 accepted_count = 1;
  uint32 removed_count = 2;
  ErrorInfo error = 3;
}
```

- 单帧最多 200 条；`conversation_id` 正整数、`seq > 0`。
- `CLIENT_ACK` 表示“客户端已接收”，**不等于已读**，也不推进同步游标。
- `want_result=true` 时才回 `CLIENT_ACK_RESULT`；`removed_count` 可能小于 `accepted_count`，属正常。
- 失败返回 `50301`，可安全重试同一批 ACK。

### 5.7 已读上报（命令 17/18）

> 2026-12-08 起已读上报走长连接：客户端发 `READ_RECEIPT_BATCH`（17），Connect 校验后直投 MQ，投递完成回 `READ_RECEIPT_ACK`（18）。HTTP 批量接口仅过渡保留。

```proto
message ReadReceiptBatch {
  string conversation_id = 1;
  repeated ReadReceiptItem items = 2;
}

message ReadReceiptItem {
  string message_id = 1; // message_uuid
  uint64 sender_id = 2;  // 发送者成员 ID，取自服务端下发的消息载荷
  uint64 seq = 3;
}

message ReadReceiptAck {
  uint32 accepted_count = 1; // 已投递 MQ 的条数
}
```

- Envelope：`command=READ_RECEIPT_BATCH`，body 字段 21；服务端回 `command=READ_RECEIPT_ACK`，body 字段 22。
- 单帧 1~200 条；`conversation_id` 正整数，`message_id` 非空，`sender_id > 0`，`seq > 0`；非法项由 Connect 跳过，全部非法返回 `INVALID_ARGUMENT`。
- 只上报**对方发送的、已收到的**消息；`sender_id` 必须与消息真实发送者一致，否则 Message 消费端丢弃。
- `READ_RECEIPT_ACK.accepted_count` 只表示**已投递 MQ**，不代表已落库；超时或 `50301` 可整批重试，服务端幂等。
- 命令 14 的旧 `READ_RECEIPT` 已 reserved，禁止复用；收到按未知命令返回 `UNSUPPORTED_COMMAND`。

### 5.8 撤回推送（S → C）

```proto
message RecallPush {
  string message_id = 1;
  string conversation_id = 2;
  int64 seq = 3;
  string operator_member_id = 4;
  int64 recalled_at = 5; // epoch millis
}
```

- 命令号 `Command.MESSAGE_RECALLED = 16`，`WsEnvelope.recall_push` 字段 20。
- 只在消息被撤回时推送；不携带正文、附件、client_msg_id。
- `operator_member_id` 是实际执行撤回的成员：发送者自己撤回时等于发送者，群主/管理员撤回他人消息时是群主/管理员。
- 按 `message_id` 幂等处理；找不到消息就忽略，等消息同步或撤回补偿补齐。
- 未升级客户端忽略该命令即可，重新同步会通过 `recalled` 字段得到撤回状态。
- 实时推送可能失败；离线与推送不可达必须通过 §3.9 的撤回补偿接口补齐。

### 5.9 错误与踢下线

```proto
message ErrorInfo {
  uint32 code = 1;
  string message = 2;
  bool retryable = 3;
  uint32 retry_after_ms = 4;
}

message Kick {
  KickReason reason = 1;
}

enum KickReason {
  KICK_REASON_UNSPECIFIED = 0;
  TOKEN_REVOKED = 1;
  MEMBER_DISABLED = 2;
  SERVER_SHUTTING_DOWN = 3;
  CONNECTION_EXPIRED = 4;
}
```

KICK 处理：

| 原因 | 处理 |
| --- | --- |
| `TOKEN_REVOKED` | 清 token，跳登录 |
| `MEMBER_DISABLED` | 清 token，提示账号已禁用 |
| `SERVER_SHUTTING_DOWN` | 指数退避重连 |
| `CONNECTION_EXPIRED` | 立即重连（连接最大寿命 24h） |

### 5.10 重连策略

- 指数退避 + Full Jitter：1s、2s、4s、8s、16s，上限 30s。
- 网络恢复、页面重新可见时立即重连一次。
- 重连成功后：
  1. 发 `AUTH`。
  2. 重新拉 `/sync/conversations` 水位。
  3. 对落后的会话执行增量同步。
  4. 重发待发送队列中未确认的消息（复用原 `client_msg_id`）。
- access token 过期不会主动断开已认证连接；重连时必须使用刷新后的 token。

### 5.11 多标签页

服务端允许同一 `device_id` 多条连接，但 Presence 只保留最新注册的连接，**旧标签页可能收不到实时推送**。

推荐：

- 用 SharedWorker 或 BroadcastChannel 维护单条 WS，多个标签页共享。
- 如果暂时不做 SharedWorker，至少保证只有一个标签页建立 WS，其他标签页通过 BroadcastChannel 转发。
- 兜底：所有标签页都定期调用增量同步，实时推送只作为加速。

---

## 6. 消息发送状态机

### 6.1 本地消息状态

```ts
type OutgoingStatus = 'queued' | 'sending' | 'sent' | 'failed';

type OutgoingMessage = {
  clientMsgId: string;      // UUID v4，一次发送终生不变
  conversationId: string;
  type: 'TEXT' | 'IMAGE' | 'FILE' | 'VOICE';
  text?: string;
  fileId?: string;
  status: OutgoingStatus;
  retryCount: number;
  nextRetryAt?: number;
  serverMessageId?: string;
  seq?: number;
  errorCode?: number;
  errorMessage?: string;
  createdAt: number;
};
```

### 6.2 状态流转

```text
用户发送
  -> 生成 clientMsgId（UUID v4）
  -> 写入 IndexedDB 待发送队列
  -> status=queued
  -> 连接可用则发送 SEND_MESSAGE，status=sending
  -> 收到 SEND_ACK:
       OK         -> status=sent，写入 messageId/seq，从队列删除
       DUPLICATE  -> status=sent，但 messageId/seq 未知；等待 MESSAGE 推送或同步补齐
       RETRYABLE  -> 指数退避后重发，clientMsgId 不变
       REJECTED   -> status=failed，展示错误，允许手动重试（仍用原 ID）
  -> 超时/断线: status 保持 sending/queued，重连后重发原 ID
```

### 6.3 重试规则

- 只有 `RETRYABLE`、网络错误、超时才自动重试。
- `REJECTED` 不自动重试，展示 `error.message`。
- `RATE_LIMITED` 优先遵守 `retry_after_ms`。
- 退避：`min(30s, 1s * 2^retryCount)` + 随机抖动。
- 手动重试也必须复用原 `clientMsgId`。
- 用户删除/取消发送：仅允许在 `queued`/`failed` 状态；`sending` 状态不保证服务端没收到。

### 6.4 乐观 UI

- 发送时立即插入本地消息，状态“发送中”。
- `OK` 后用服务端 `messageId/seq` 替换本地临时消息。
- 收到 `MESSAGE` 推送时，如果 `clientMsgId` 与本地待发送消息匹配，合并为同一条，避免重复气泡。
- `DUPLICATE` 时不重复插入，标记为“已发送”，等待同步补齐。

---

## 7. 消息接收、去重与 ACK

### 7.1 去重

- 主键：`messageId`。
- 兜底：`clientMsgId + senderMemberId`。
- 本地消息表对 `messageId` 建唯一索引；`clientMsgId` 建索引用于合并乐观消息。

### 7.2 排序

- 同一会话内按 `seq` 升序。
- 本地待发送消息排在当前最大 `seq` 之后，按本地创建时间排序。
- 不同会话互不影响。

### 7.3 接收 ACK

- 消息写入 IndexedDB 并渲染后，批量上报 `CLIENT_ACK`。
- 每批最多 200 条，按会话分组。
- 建议 500ms 合并一次，避免每帧一条。
- `CLIENT_ACK` 只用于清理离线副本，不代表已读。
- 如果设置了 `want_result=true`，失败（`50301`）时重试同一批。

### 7.4 已读上报

- 已读上报改走 WS `READ_RECEIPT_BATCH`（命令 17），详见 §5.7 与 §9.1；HTTP 接口仅过渡保留。
- 用户停留在会话底部、页面可见、消息已渲染时批量上报。
- 只上报对方发送的消息。
- 每批最多 200 条，按会话分组。
- 本地记录已上报的 `messageId`，避免重复上报。
- 不要用 `CLIENT_ACK` 代替已读上报。

### 7.5 撤回事件处理

- 在线时可能收到 WS `MESSAGE_RECALLED`；离线时通过同步补偿接口补齐（见 §9.3）。
- 按 `messageId` 找到本地消息，标记 `recalled=true`，清空正文/附件引用，气泡替换为“消息已撤回”。
- 群主/管理员撤回他人消息时，`operatorMemberId` 与 `senderMemberId` 不同，可展示“群主/管理员撤回”提示。
- 不删除消息、不改变 `seq`、不插入新消息；会话内排序不变。
- 如果本地找不到该消息，忽略事件，等同步补齐后再应用。
- 重复收到同一撤回事件按 `messageId` 幂等处理。

---

## 8. 多端同步

### 8.1 游标模型

- 游标：`deviceId + conversationId -> lastSyncedSeq`。
- `deviceId` 来自登录时的稳定 UUID，与 token 中的 `device_id` 一致。
- 游标存 IndexedDB，服务端无状态。
- 必须先持久化本页消息，再推进游标；不能先推进后写库。

### 8.2 启动/重连同步流程

```text
GET /sync/conversations
  -> 得到每个会话的 lastSeq
  -> 对比本地游标
  -> 对 lastSeq > cursor 的会话循环：
       GET /sync/conversations/{id}/messages?afterSeq=cursor&limit=100
       -> 写入 IndexedDB（按 messageId 去重）
       -> 更新 cursor = scannedThroughSeq
       -> hasMore=true 继续，false 结束
  -> 刷新会话列表/未读 UI
```

规则：

- `seq` 允许跳号，**不要**因为不连续去补拉空洞。
- `scannedThroughSeq` 是服务端“已完整检查到的位置”，用它推进游标，不要用最后一条消息的 `seq`。
- `conversationLastSeq` 是会话当前水位，用于判断是否还有新消息。
- 同步结果包含自己发送的消息（其他设备的回声），按 `messageId` 去重。
- 分页默认 100、上限 200。

### 8.3 离线缓存预览

- `GET /sync/offline/conversations/{id}` 返回设备维度的离线副本，可能被裁剪、过期或写入失败。
- Redis 故障时返回空，不报错。
- 只用于打开会话时的快速预览，**不能**作为权威数据，也不能据此推进游标。
- 权威补齐仍然走 `/sync/conversations/{id}/messages`。

### 8.4 定时检查

- 应用启动、WS 重连、页面重新可见、每 30 秒，拉一次 `/sync/conversations` 水位。
- 多标签页时只让主标签页执行同步，其他标签页通过 BroadcastChannel 接收结果。

---

## 9. 已读回执与消息撤回

> 本章的已读上报已改为 WS 命令 17（HTTP 上报仅过渡保留）；已读查询、撤回与撤回补偿仍走 HTTP（2026-12-08）。

### 9.1 已读上报（WS 命令 17）

- 通道：WS `READ_RECEIPT_BATCH`（命令 17）；HTTP `POST /api/v1/conversations/{conversationId}/read-receipts` 仅过渡保留，新客户端不要再接入。
- 帧结构：`ReadReceiptBatch { conversation_id, items: [{ message_id, sender_id, seq }] }`，单帧 1–200 条；`sender_id` 必填，服务端据此做 MQ 分区与校验。
- 回执：`READ_RECEIPT_ACK { accepted_count }`；回 `ERROR 50301` 时可整批重发，服务端按 JSON 并集幂等。
- 触发条件：页面可见、消息已渲染、用户停留在会话底部；只上报对方发送的消息。
- 批量：建议 200ms 或积攒 50 条合并一次，按会话分组，发送前按 `message_id` 去重。
- 去重：本地维护 `reportedReadIds`，重复上报不会重复添加已读成员。
- 失败：不阻塞 UI，下一轮可见性检查时重试，复用同一批 `message_id`。
- 已读上报不推进设备同步游标，也不等同于 `CLIENT_ACK`；服务端受理后先推未读水位，再异步攒批落库。
- HTTP 过渡接口的旧响应 `{acceptedCount, recordedCount}` 仅供未升级客户端使用。

### 9.2 已读查询

- `GET /api/v1/messages/{messageId}/read-receipts`。
- 返回 `{readCount, memberIds}`；没有姓名头像，需要从会话成员/通讯录补全。
- 只展示“已读 N 人”和已读名单；**不要展示“未读名单”**，后端没有这个数据。
- 没有实时推送，可在打开已读详情时查询一次，或低频轮询。

### 9.3 消息撤回

发起撤回：

- 接口：`POST /api/v1/messages/{messageId}/recall`。
- 发送者本人可撤回自己的消息（默认 2 分钟）；群主/管理员可撤回群内他人消息（默认 24 小时）。前端按错误码提示，不自行判断。
- 成功后返回 `{ messageId, conversationId, recalledAt }`；重复撤回幂等，返回原 `recalledAt`。
- 不物理删除消息，不改变 `seq`；撤回后正文/附件引用不再展示。
- 群主/管理员撤回他人消息时，前端可展示“群主/管理员撤回”提示；`operatorMemberId` 是实际执行撤回的成员，不一定等于 `senderMemberId`。

撤回事件传播：

- 在线：WS `MESSAGE_RECALLED`（命令 16）推送：
  `{ message_id, conversation_id, seq, operator_member_id, recalled_at }`。
- 离线/补偿：`GET /api/v1/sync/conversations/{conversationId}/recalls?afterRecalledAt={epochMillis}&limit={n}`，
  返回 `{ conversationId, items: [{messageId, seq, recalledAt, operatorMemberId}], scannedThroughRecalledAt }`。
- 增量同步消息新增 `recalled: boolean`、`recalledAt: number | null`；已撤回消息不返回正文和附件引用。旧客户端忽略新字段即可。
- Dispatch 只推在线设备，不写离线撤回副本；离线期间的撤回必须靠补偿接口补齐。
- 补偿接口的 `scannedThroughRecalledAt` 之前已完整返回；同毫秒边界可能重复返回，前端按 `messageId` 幂等应用：标记撤回、清空正文/附件、保留 seq；找不到消息就忽略，等消息同步补齐。

撤回后的 UI：

- 自己的消息：在时限内展示“撤回”操作；群主/管理员可对他人的消息展示“撤回”，前端按本地群角色和窗口提示，最终以服务端校验结果为准。
- 他人的消息：只展示撤回占位，不展示原文和附件。
- 已读人数可以保留，但正文不再展示；具体以产品确认为准。
- 会话列表预览：如果后续后端提供最后消息预览，撤回后同步更新为“消息已撤回”；当前列表无预览，不受影响。

### 9.4 常见错误

- 给自己的消息上报已读：服务端忽略，前端也不要发。
- 非会话成员、跨会话消息：服务端拒绝或忽略。
- 已读上报不推进设备同步游标。
- 撤回超出时限、非发送者、消息不存在：按后端错误码提示，不要前端自行判断成功。
- 重复撤回、重复收到撤回事件：按幂等处理，不重复插入消息。

---

## 10. 附件

### 10.1 上传流程

```text
1. 选择文件，客户端校验大小（≤100MB）
2. POST /api/v1/attachments/upload-credentials
   body: { fileName, fileSize, contentType, checksum? }
3. 拿到 { fileId, uploadUrl, contentType, expiresAt }
4. PUT uploadUrl 直传对象存储
   - Content-Type 必须与申请时一致
   - 用 XMLHttpRequest/axios 获取上传进度
5. 上传成功后，通过 WS 发送消息：
   type=IMAGE/FILE/VOICE，file_id=fileId，text 必须为空
6. 收到 SEND_ACK OK 后，附件从 PENDING 变 BOUND
```

规则：

- 文件内容不经过 Gateway/Message/Connect。
- 一个 `fileId` 只能绑定一条消息；重复使用返回 `40905`。
- 上传凭证 15 分钟有效；过期重新申请。
- 单文件上限 100 MB。
- 消息发送失败时，可以用同一个 `fileId` 重试发送；如果返回 `40905`，说明已绑定，改用同步补齐。
- `fileSize` 是客户端声明值，服务端不强制校验。

### 10.2 下载流程

```text
GET /api/v1/attachments/{fileId}/download-url
  -> { downloadUrl, fileName, fileSize, contentType, expiresAt }
```

- 下载 URL 默认 10 分钟有效，每次使用前申请，不要长期缓存。
- 上传者始终可下载；消息绑定后会话成员可下载；PENDING 阶段仅上传者。
- 图片可以先用本地 object URL 预览，发送成功后用下载 URL。

### 10.3 图片/文件/语音 UI

- 图片：缩略图 + 点击查看大图；加载失败展示占位。
- 文件：文件名、大小、下载按钮、上传/下载进度。
- 语音：时长（后端当前没有时长字段，可先展示文件大小/占位，等后端扩展）。

---

## 11. UI/UX 规范

### 11.1 布局

推荐三栏：

```text
┌──────┬──────────────┬──────────────────────────────┬────────────┐
│ 导航 │ 会话列表      │ 聊天区（头部/消息/输入框）      │ 成员面板    │
└──────┴──────────────┴──────────────────────────────┴────────────┘
```

- 左侧导航：消息、通讯录。
- 会话列表：头像、标题、时间、最后消息（后端暂无，可先留空或用同步数据本地补）、未读数/红点（用服务端 `unreadCount / hasUnread`）。
- 聊天区：消息列表、日期分割、未读分割线、输入框、发送按钮。
- 右侧成员面板：群成员、角色、邀请/移除入口。

### 11.2 状态

每个数据区域必须覆盖：

- loading：骨架屏，不要空白。
- empty：图标 + 文案 + 主操作。
- error：错误文案 + 重试按钮 + 错误码（便于反馈）。
- offline：顶部条“网络已断开，正在重连”。
- reconnecting：顶部条“连接中断，正在重连（第 N 次）”。

### 11.3 消息列表

- 虚拟化渲染，支持动态高度。
- 按 `conversationId + seq` 排序。
- 日期分割：今天、昨天、更早。
- 新消息到达时，如果用户在底部则自动滚动；否则显示“有新消息”按钮。
- `seq` 跳号不显示“消息丢失”提示。
- 发送中、失败、已发送状态在气泡上有明确标识。
- 失败消息提供“重试”和“复制”操作。

### 11.4 输入框

- Enter 发送，Shift+Enter 换行。
- 处理中文输入法：`compositionstart` / `compositionend` 期间不触发发送。
- 文本上限 16 KB，超出提示。
- 发送频率限制 20 条/秒，前端做轻量节流。
- 附件按钮、表情按钮可预留，表情不在本期范围。

### 11.5 可访问性

- 所有图标按钮有 `aria-label`。
- 新消息用 `aria-live="polite"`。
- 键盘可完成登录、切换会话、发送、关闭弹窗。
- 颜色对比度符合 WCAG AA。
- 支持深浅色主题，颜色走设计 token。

### 11.6 设计 token

```css
:root {
  --color-bg: #f7f7f8;
  --color-surface: #ffffff;
  --color-text: #171717;
  --color-text-secondary: #52525b;
  --color-border: rgba(23, 23, 23, 0.12);
  --color-brand: #0fdc78;
  --color-brand-text: #004d26;
  --color-danger: #dc2626;
  --radius-card: 12px;
  --radius-control: 8px;
}
```

禁止在组件里写死颜色、字号、圆角；统一走 Tailwind theme 或 CSS 变量。

---

## 12. 状态管理

### 12.1 服务端状态（TanStack Query）

| Query Key | 数据 |
| --- | --- |
| `['me']` | 当前用户 |
| `['conversations']` | 会话列表 |
| `['conversation', id]` | 会话详情 |
| `['groups']` | 群列表 |
| `['group', id]` | 群详情 |
| `['directory', 'departments']` | 部门树 |
| `['directory', 'members', params]` | 成员搜索 |
| `['read-receipts', messageId]` | 已读名单 |

规则：

- 服务端数据不复制到 Zustand。
- 发消息成功/收到推送后，使用 `queryClient.setQueryData` 更新会话 `lastSeq`，或标记失效重新拉取。
- 同步结果写入 IndexedDB 后，再更新 UI。

### 12.2 客户端状态（Zustand）

- `sessionStore`：access token、refresh token、tenant、member、deviceId、roles。
- `wsStore`：连接状态、重连次数、最后心跳时间。
- `outboxStore`：待发送消息队列。
- `uiStore`：当前会话、右侧面板、主题、全局提示。

### 12.3 IndexedDB

建议表：

| 表 | 主键 | 索引 |
| --- | --- | --- |
| `messages` | `messageId` | `conversationId+seq`、`clientMsgId` |
| `conversations` | `conversationId` | `updatedAt` |
| `syncCursors` | `[deviceId+conversationId]` | 无 |
| `outbox` | `clientMsgId` | `status`、`nextRetryAt` |
| `readReported` | `messageId` | `conversationId` |

注意：

- 退出登录清理用户数据。
- 切换租户必须清空旧租户的 IndexedDB 数据，避免串租户。
- IndexedDB 写入用事务，消息和游标不要跨事务乱序。

---

## 13. 安全

- access token 只放内存；refresh token 放 sessionStorage/localStorage 时评估 XSS 风险。
- 禁止把 token、手机号、消息正文打印到控制台或上报平台。
- 禁止在 URL 中携带 token。
- 所有用户输入渲染前转义；如果支持 Markdown，使用白名单渲染并过滤 HTML。
- 附件下载 URL 是短期签名 URL，不要写入日志或长期缓存。
- 不请求 `/internal/**`、Core/Message/Connect 内部端口，浏览器只访问 Gateway 和 Connect WS。
- 不在请求体/查询参数中传 `tenant_id`、`member_id`、`device_id`。
- 生产环境启用 CSP，限制 `connect-src` 到 Gateway 和 Connect 域名。

---

## 14. 性能

- 路由级代码分割；聊天页单独 chunk。
- 消息列表虚拟化，避免一次渲染上千条。
- 图片懒加载 + 缩略图；附件按需申请下载 URL。
- WS 消息批量处理：每帧解析后放入队列，使用 `requestAnimationFrame` 或 50ms 合并刷新。
- 避免每条消息都触发全局 store 更新；按会话切片订阅。
- IndexedDB 批量写入，单事务写多页。
- 长会话同步分页，避免一次性拉全量。
- 生产构建开启 gzip/brotli，静态资源长缓存。

---

## 15. 可观测性

- 全局 Error Boundary，捕获渲染错误并展示兜底页。
- HTTP 请求记录 `X-Request-Id`，错误上报时带上。
- WS 指标：连接状态、重连次数、AUTH 失败、发送失败、ACK 超时、心跳延迟。
- 关键业务埋点：登录成功/失败、发送成功/失败、同步耗时、附件上传失败。
- 禁止上报消息正文、token、手机号。
- 可选接入 Sentry/自建日志平台，采样率可控。

---

## 16. 测试策略

### 16.1 单元测试

- 消息发送状态机：OK/DUPLICATE/RETRYABLE/REJECTED/超时/重连。
- 同步算法：水位比较、分页、`scannedThroughSeq`、seq 跳号。
- 去重与合并：messageId、clientMsgId。
- 错误码映射。
- 退避算法（固定随机种子）。

### 16.2 组件测试

- 登录表单、租户选择。
- 会话列表 loading/empty/error。
- 消息气泡状态（发送中/失败/已读）。
- 附件上传进度。

### 16.3 集成/E2E（Playwright）

必须覆盖：

1. 登录 → 租户选择 → 进入聊天。
2. 发送文本 → 收到 OK → 气泡变已发送。
3. 断网发送 → 重连 → 复用 clientMsgId 重发 → 只有一条消息。
4. 收到推送 → 去重 → 上报 CLIENT_ACK。
5. 刷新页面 → 增量同步 → 消息不丢不重。
6. 上传附件 → 发送图片消息 → 下载 URL 可打开。
7. 已读上报 → 查询已读名单。
8. KICK → 重连/跳登录。

### 16.4 契约测试

- 从 `common/src/main/proto/im/ws/v1/ws_protocol.proto` 生成类型，CI 检查生成物与后端 proto 一致。
- HTTP 类型与后端 DTO 字段对齐；字段变更先改文档再改代码。

---

## 17. 本地开发与联调

- Gateway：`http://192.168.10.105:8081`（或本地 `8081`）。
- Connect：`ws://192.168.10.107:8085/ws`（4 个 Connect 节点，当前没有 WS LB，开发环境固定一个节点即可）。
- Message：`8084`、Core：`8083` 只供 Gateway 调用，浏览器不要直连。
- 登录需要真实账号；当前开发库没有已知明文密码的测试账号，联调前先在后端准备测试账号。
- 本地没有 CORS 配置，必须用 Vite 代理访问 Gateway。
- 健康检查：`GET /api/v1/ping` 返回 `pong`。
- Gateway 限流：登录 10 次/分钟/IP，其他接口 100 次/秒/IP；触发时 429 + `Retry-After`。
- 附件需要对象存储（MinIO/S3）配置；未配置时附件接口返回 `50301`，文本链路不受影响。

---

## 18. 已知后端缺口与前端降级方案

| 缺口 | 影响 | 前端降级 |
| --- | --- | --- |
| 没有 `beforeSeq` 历史向前翻页 | 无法做“上滑加载更早消息” | 先按 `afterSeq=0` 分页加载到最新；或和后端约定新增接口，不要伪造参数 |
| 会话列表没有最后消息预览 | 列表无法显示预览 | 仅显示标题与时间；未读数/红点用服务端 `unreadCount / hasUnread`，Message 不可用时为 0/false |
| 没有已读实时推送 | 已读人数不实时 | 打开已读详情时查询；低频轮询 |
| 没有 HTTP 发消息 | 发送依赖 WS | 发送队列 + 重连重发 |
| 没有 CORS | 浏览器跨域失败 | Vite 代理；生产同域部署或后端加 CORS |
| 附件无时长/缩略图 | 语音/图片体验受限 | 语音显示文件大小；图片用原图或本地预览 |
| 多标签页只路由最新连接 | 旧标签页可能收不到推送 | SharedWorker 单连接 + BroadcastChannel，或定时同步兜底 |

发现新缺口时：先在文档/issue 里记录，不要在前端 mock 一个不存在的接口。

---

## 19. 验收清单（Definition of Done）

### 19.1 功能

- [ ] 登录、租户选择、刷新、退出全流程可用。
- [ ] 会话列表、单聊创建、群创建/加人/移除/改角色/退群/解散可用。
- [ ] 文本消息发送、接收、失败重试、断线重连可用。
- [ ] `clientMsgId` 在所有重试中复用，刷新/重连后不产生重复消息。
- [ ] `seq` 跳号不触发补拉，消息按 `conversationId + seq` 正确排序。
- [ ] 设备游标按 `deviceId + conversationId` 持久化，先落库再推进。
- [ ] 离线缓存只做预览，权威同步可补齐。
- [ ] 附件上传、发送、下载完整可用（对象存储配置正常时）。
- [ ] 已读 HTTP 上报与已读名单查询可用，且不展示未读名单。
- [ ] 会话列表展示未读数/红点，调用整会话标记已读后红点消失。
- [ ] 发送者可在时限内撤回自己的消息，群主/管理员可在管理窗口内撤回群内他人消息，撤回后气泡变为“消息已撤回”。
- [ ] 重复撤回幂等；其他端通过 WS/同步补偿看到撤回，不重复插入消息。
- [ ] 消息搜索支持关键词 + 会话 + 发送人 + 类型 + 附件 + 时间组合过滤，游标分页可连续翻页。
- [ ] 搜索只返回当前成员活跃会话内的消息，已撤回消息不出现；ES 不可用时展示降级提示。
- [ ] 附件搜索按文件名/类型过滤可用，文件内容不参与检索。
- [ ] KICK 各原因处理正确。

### 19.2 质量

- [ ] `tsc --noEmit`、ESLint、Prettier 全绿。
- [ ] 单元测试覆盖发送状态机、同步算法、去重、错误映射。
- [ ] Playwright 覆盖登录、发送、重连、同步、附件、已读、撤回。
- [ ] 无 `console.log` 遗留；无 token/正文日志。
- [ ] 关键页面有 loading/empty/error/offline 状态。
- [ ] 键盘可操作，颜色对比度达标。
- [ ] 深色模式可读。

### 19.3 性能

- [ ] 1000 条消息的会话滚动流畅（虚拟化）。
- [ ] 首屏 JS 体积可控，聊天页按需加载。
- [ ] 同步分页不阻塞 UI。

---

## 20. 给开发会话的启动指令（可直接复制）

```text
你负责 night-imServer 的聊天客户端前端开发，技术栈 React + TypeScript。

先阅读：
1. docs/frontend/frontend-development-guide.md（本文件，最高优先级）
2. docs/api/websocket-protocol.md
3. AGENTS.md
4. common/src/main/proto/im/ws/v1/ws_protocol.proto

约束：
- 只做聊天客户端，不做管理后台/运营后台。
- 不要修改后端代码、proto、SQL。
- 接口字段以文档和后端代码为准，不要臆造。
- 所有请求不要传 tenant_id/member_id/device_id。
- client_msg_id 一次发送终生复用；seq 跳号不补拉；CLIENT_ACK 不等于已读。
- 已读上报走 WS 命令 17（HTTP 仅过渡），撤回走 HTTP；撤回事件通过 WS 推送 + 同步补偿触达其他端。
- 消息搜索走 HTTP `POST /api/v1/search/messages`，不要用同步接口模拟全文检索。
- 本地开发用 Vite 代理 Gateway，WebSocket 直连 Connect。
- 发现后端缺口先报告，不要 mock 假接口；已读上报（WS 17）、已读查询、撤回与撤回补偿接口均已实现。

按里程碑推进，每个里程碑先给计划再写代码：
M1 工程脚手架、设计 token、登录/租户选择/token 刷新。
M2 应用外壳、会话列表、通讯录、单聊/建群。
M3 WebSocket 连接、AUTH、心跳、重连、文本发送/接收、发送状态机。
M4 增量同步、设备游标、离线预览、多标签页策略。
M5 附件上传/下载、已读 HTTP 上报/查询、消息撤回、消息/附件搜索、群成员管理。
M6 虚拟化、可访问性、深色模式、单测/E2E、验收清单。

每个里程碑结束运行：tsc --noEmit、lint、test、build，并说明未验证项。
```

---

## 附录 A：HTTP 接口总表

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/v1/auth/login` | 否 | 登录 |
| POST | `/api/v1/auth/select-tenant` | 否 | 选择租户 |
| POST | `/api/v1/auth/refresh` | 否 | 刷新 token（轮换） |
| POST | `/api/v1/auth/logout` | 否 | 退出 |
| GET | `/api/v1/auth/jwks` | 否 | JWKS |
| GET | `/api/v1/me` | 是 | 当前身份 |
| POST | `/api/v1/conversations/single` | 是 | 创建单聊 |
| GET | `/api/v1/conversations` | 是 | 会话列表 |
| GET | `/api/v1/conversations/{conversationId}` | 是 | 会话详情 |
| POST | `/api/v1/groups` | 是 | 建群 |
| GET | `/api/v1/groups` | 是 | 群列表 |
| GET | `/api/v1/groups/{groupId}` | 是 | 群详情 |
| POST | `/api/v1/groups/{groupId}/members` | 是 | 加人 |
| DELETE | `/api/v1/groups/{groupId}/members/{memberId}` | 是 | 移除成员 |
| PATCH | `/api/v1/groups/{groupId}/members/{memberId}/role` | 是 | 改角色 |
| POST | `/api/v1/groups/{groupId}/leave` | 是 | 退群 |
| DELETE | `/api/v1/groups/{groupId}` | 是 | 解散群 |
| GET | `/api/v1/directory/departments` | 是 | 部门树 |
| GET | `/api/v1/directory/departments/{departmentId}/members` | 是 | 部门成员 |
| GET | `/api/v1/directory/members` | 是 | 成员搜索 |
| GET | `/api/v1/sync/conversations` | 是 | 会话水位 |
| GET | `/api/v1/sync/conversations/{conversationId}/messages` | 是 | 增量同步 |
| GET | `/api/v1/sync/offline/conversations/{conversationId}` | 是 | 离线预览 |
| GET | `/api/v1/messages/{messageId}/read-receipts` | 是 | 已读名单 |
| POST | `/api/v1/conversations/{conversationId}/read-receipts` | 是 | 已读上报（过渡；新客户端走 WS 命令 17） |
| POST | `/api/v1/search/messages` | 是 | 消息/附件搜索 |
| POST | `/api/v1/messages/{messageId}/recall` | 是 | 撤回消息 |
| GET | `/api/v1/sync/conversations/{conversationId}/recalls` | 是 | 撤回补偿 |
| POST | `/api/v1/attachments/upload-credentials` | 是 | 上传凭证 |
| GET | `/api/v1/attachments/{fileId}/download-url` | 是 | 下载 URL |

## 附录 B：错误码

### B.1 HTTP 错误码

| code | 名称 | 含义 | 可重试 |
| ---: | --- | --- | --- |
| 40001 | `INVALID_ARGUMENT` | 参数非法 | 否 |
| 40002 | `PAYLOAD_TOO_LARGE` | 内容超限 | 否 |
| 40101 | `UNAUTHENTICATED` | 未认证 | 否 |
| 40102 | `TOKEN_EXPIRED` | token 过期 | 刷新后重试 |
| 40103 | `INVALID_TOKEN` | token 无效 | 否 |
| 40107 | `INVALID_CREDENTIALS` | 账号或密码错误 | 否 |
| 40108 | `SELECTION_TOKEN_INVALID` | 选择租户凭证无效 | 重新登录 |
| 40109 | `REFRESH_TOKEN_INVALID` | 刷新令牌无效 | 重新登录 |
| 40110 | `REFRESH_TOKEN_REUSED` | 刷新令牌已失效 | 重新登录 |
| 40301 | `FORBIDDEN` | 无权限 | 否 |
| 40302 | `NOT_CONVERSATION_MEMBER` | 不在会话成员范围 | 否 |
| 40304 | `ACCOUNT_DISABLED` | 账号已禁用 | 否 |
| 40305 | `NO_TENANT_MEMBERSHIP` / `ATTACHMENT_FORBIDDEN` | 无可用租户（认证域）/ 无权访问附件（附件域），同码不同域 | 否 |
| 40306 | `TENANT_NOT_ACCESSIBLE` | 无权进入租户 | 否 |
| 40307 | `MESSAGE_RECALL_FORBIDDEN` | 无权撤回该消息 | 否 |
| 40401 | `CONVERSATION_NOT_FOUND` | 会话不存在（Message 域） | 否 |
| 40402 | `TENANT_NOT_FOUND` / `MESSAGE_NOT_FOUND` | 租户不存在（Core 域）/ 消息不存在（Message 域） | 否 |
| 40403 | `USER_NOT_FOUND` | 用户不存在 | 否 |
| 40404 | `MEMBER_NOT_FOUND` | 成员不存在 | 否 |
| 40405 | `DEPARTMENT_NOT_FOUND` | 部门不存在 | 否 |
| 40406 | `GROUP_NOT_FOUND` | 群不存在 | 否 |
| 40407 | `CONVERSATION_NOT_FOUND` | 会话不存在（Core 域） | 否 |
| 40408 | `GROUP_MEMBER_NOT_FOUND` | 群成员不存在 | 否 |
| 40409 | `ATTACHMENT_NOT_FOUND` | 附件不存在 | 否 |
| 40901 | `CLIENT_MSG_ID_CONFLICT` | 幂等键冲突且身份不匹配 | 否 |
| 40902 | `MEMBER_STATUS_CONFLICT` | 成员状态不允许操作 | 否 |
| 40903 | `GROUP_MEMBER_LIMIT_EXCEEDED` | 群成员超限 | 否 |
| 40904 | `GROUP_OWNER_RESTRICTED` | 群主身份不允许操作 | 否 |
| 40905 | `ATTACHMENT_ALREADY_BOUND` | 附件已被使用 | 否 |
| 40906 | `MESSAGE_RECALL_EXPIRED` | 已超过撤回时间窗口 | 否 |
| 42901 | `RATE_LIMITED` | 限流 | 是，遵守 `Retry-After` |
| 50001 | `INTERNAL_ERROR` | 服务内部错误 | 是 |
| 50301 | `SERVICE_UNAVAILABLE` | 依赖不可用 | 是 |

### B.2 WebSocket 额外错误码

| code | 名称 | 含义 | 可重试 |
| ---: | --- | --- | --- |
| 40104 | `ALREADY_AUTHENTICATED` | 重复 AUTH | 否，忽略 |
| 40303 | `MEMBER_DISABLED` | 成员已禁用/离职 | 否 |
| 50302 | `SERVER_SHUTTING_DOWN` | 服务停机 | 是，退避重连 |

WebSocket 的 `ErrorInfo` 还带 `retryable` 和 `retry_after_ms`，以服务端返回为准。


## 附录 C：WebSocket 命令总表

| 命令 | 数值 | 方向 | 用途 |
| --- | ---: | --- | --- |
| `AUTH` | 1 | C→S | 首帧鉴权 |
| `AUTH_RESULT` | 2 | S→C | 鉴权结果 |
| `PING` | 3 | C→S | 心跳 |
| `PONG` | 4 | S→C | 心跳响应 |
| `SEND_MESSAGE` | 10 | C→S | 发送消息 |
| `SEND_ACK` | 11 | S→C | 持久化 ACK |
| `MESSAGE` | 12 | S→C | 消息推送 |
| `CLIENT_ACK` | 13 | C→S | 接收确认（批量） |
| ~~`READ_RECEIPT`~~ | 14 | — | 已 reserved，禁止使用 |
| `CLIENT_ACK_RESULT` | 15 | S→C | 接收确认结果（可选） |
| `MESSAGE_RECALLED` | 16 | S→C | 撤回推送 |
| `READ_RECEIPT_BATCH` | 17 | C→S | 已读上报（批量，1–200 条） |
| `READ_RECEIPT_ACK` | 18 | S→C | 已读上报受理结果 |
| `ERROR` | 90 | S→C | 非致命错误 |
| `KICK` | 91 | S→C | 踢下线 |

## 附录 D：反模式清单

- 重试时重新生成 `client_msg_id`。
- 用 `seq` 是否连续判断消息丢失。
- 先推进同步游标再写 IndexedDB。
- 把离线缓存当成权威消息。
- 用 `CLIENT_ACK` 当已读回执。
- 使用命令 14（已 reserved）上报已读；已读统一走 WS `READ_RECEIPT_BATCH`（命令 17）。
- 撤回时物理删除消息或改变 `seq`。
- 把撤回做成一条新消息。
- 前端自行判断撤回时限/权限，而不是按后端错误码处理。
- 收到撤回事件但本地找不到消息就直接丢弃、不等待同步补偿。
- 把 `DUPLICATE` 当失败并重试。
- 在 HTTP 请求里传 `tenant_id` / `member_id` / `device_id`。
- 浏览器直连 Core/Message/内部端口。
- token 放 URL 或打印到日志。
- 在会话列表里假设存在 `lastMessage` 字段（`unreadCount / hasUnread` 已提供，可用）。
- 用本地已读记录重算未读数覆盖服务端 `unreadCount`。
- 未读名单查询（后端不返回）。
- 上滑加载更早消息时传 `beforeSeq`（后端未实现）。
