# 消息与附件搜索接入说明（新增功能）

> 版本：v1.0（2026-12-03）
> 状态：后端已实现并在开发环境实测通过（重建索引、组合过滤、游标分页、权限收敛、撤回过滤、ES 故障降级）
> 适用：企业 IM 聊天客户端（PC Web，React + TypeScript）
> 关联文档：[前端开发参考文档](./frontend-development-guide.md) §3.11、[WebSocket 协议](../api/websocket-protocol.md)、[AGENTS.md](../../AGENTS.md) 阶段 14

---

## 1. 本次新增了什么

后端新增 **消息与附件搜索** 能力，数据来自 Elasticsearch 派生索引，权威数据仍在 MySQL `im_message`。

| 能力 | 说明 |
| --- | --- |
| 全文检索 | 搜消息正文（TEXT 消息） |
| 附件元数据检索 | 搜文件名（`IMAGE` / `FILE` / `VOICE` 消息），**不解析文件内容** |
| 多维组合过滤 | 关键词 + 会话 + 发送人 + 消息类型 + 是否有附件 + 时间范围 |
| 游标分页 | `search_after` 游标，稳定翻页，不支持页码 |
| 权限收敛 | 只返回当前成员仍在的**活跃会话**内的消息，租户由 token 决定 |
| 撤回过滤 | 已撤回消息不出现在搜索结果中 |

**本次没有做**：文件内容全文检索（PDF/Office 抽取）、搜索结果按相关度排序（当前按时间倒序）、搜索历史、搜索热词、搜索审计。

---

## 2. 快速接入

1. 正常登录拿到 `accessToken`（见开发参考文档 §4）。
2. 调用 `POST /api/v1/search/messages`，Header 带 `Authorization: Bearer <accessToken>`。
3. 用返回的 `items` 渲染结果列表；点击结果用 `messageId + conversationId` 定位本地消息。
4. 有 `nextCursor` 时原样传回 `cursor` 取下一页。

开发环境入口：`http://192.168.10.105:8081`（或 `http://192.168.10.106:8081`），生产以网关域名为准。

---

## 3. 接口契约

### 3.1 请求

| 方法 | 路径 | 鉴权 |
| --- | --- | --- |
| POST | `/api/v1/search/messages` | 是（Bearer access token） |

```ts
type MessageSearchRequest = {
  keyword?: string;              // 正文或文件名关键词，trim 后最多 200 字符
  conversationId?: number;       // 不传则在当前成员全部活跃会话内搜索
  senderMemberId?: number;       // 发送人成员 ID，必须为正整数
  msgType?: "TEXT" | "IMAGE" | "FILE" | "VOICE";
  hasAttachment?: boolean;       // true 只看附件消息，false 只看无附件消息
  startTime?: number;            // 消息创建时间下界，epoch millis
  endTime?: number;              // 消息创建时间上界，epoch millis
  limit?: number;                // 默认 20，最大 50
  cursor?: string;               // 上一页返回的 nextCursor，不透明字符串
};
```

约束（违反返回 `40001`）：

- **至少提供一个真正的过滤条件**：`keyword`（非空白）、`senderMemberId`、`msgType`、`hasAttachment`、`startTime`、`endTime`。只传 `conversationId` 不够。
- `keyword` 最多 200 字符；`limit` 必须在 1~50；`senderMemberId` / `conversationId` 必须为正整数。
- `startTime > endTime` 非法。
- `cursor` 只能使用服务端返回的 `nextCursor`，不要自行拼接或解码。

请求示例：

```json
{
  "keyword": "验收",
  "conversationId": 64,
  "limit": 20
}
```

### 3.2 响应

统一响应体（`code = 0` 表示成功）：

```ts
type ApiResponse<T> = {
  code: number;
  message: string;
  data: T | null;
  requestId: string | null;
};

type MessageSearchItem = {
  messageId: string;             // 消息 UUID，不是数据库数值 ID
  conversationId: number;
  conversationType: "SINGLE" | "GROUP";
  seq: number;
  senderMemberId: number;
  msgType: string;
  snippet: string;               // 命中片段，[[H]]...[[/H]] 是命中标记
  fileName: string | null;       // 附件消息才有
  fileSize: number | null;
  contentType: string | null;
  createdAt: number;             // epoch millis
};

type MessageSearchResponse = {
  items: MessageSearchItem[];
  nextCursor: string | null;     // null 表示没有下一页
};
```

响应示例：

```json
{
  "code": 0,
  "message": "OK",
  "data": {
    "items": [
      {
        "messageId": "6f1c2f4e-8f0a-4a3e-9d2b-0c1f5a7e9b11",
        "conversationId": 64,
        "conversationType": "GROUP",
        "seq": 87,
        "senderMemberId": 8,
        "msgType": "TEXT",
        "snippet": "服务端[[H]]同步[[/H]]接口我这边看日志是正常的。",
        "fileName": null,
        "fileSize": null,
        "contentType": null,
        "createdAt": 1796269000123
      }
    ],
    "nextCursor": "WzE3OTYyNjkwMDAxMjMsODcsIjZmMWMyZjRl... "
  },
  "requestId": "3f6c1b7e-2c1a-4f0e-9a2d-5b8c7e1f0a11"
}
```

说明：

- `nextCursor` 只在**本页返回条数等于 `limit`** 时非空；最后一页为 `null`。
- 空结果返回 `{"items": [], "nextCursor": null}`，不是错误。
- 结果按 `createdAt` 倒序，同毫秒按 `seq` 倒序；不做相关度排序。

---

## 4. 检索行为说明（影响前端预期）

| 场景 | 行为 |
| --- | --- |
| 中文关键词 | 按字切分匹配，同一字段内所有字都要出现。如搜「同步」能命中「服务端同步接口」，搜「服同」不会命中 |
| 英文/数字文件名 | 文件名按非字母数字切分为词。`验收清单-附件.pdf` 可用 `pdf`、`清单`、`验收` 命中；`report.pdf` 可用 `report` 或 `pdf` 命中 |
| 附件内容 | **不索引文件内容**，只索引文件名、`contentType`、`fileSize` |
| 索引延迟 | 新消息在事务提交后异步写索引，通常毫秒级、极端情况约 1 秒；刚发出的消息可能短暂搜不到属于正常 |
| 撤回 | 撤回后索引会清空正文与附件字段并标记 `recalled=true`，搜索结果不再返回；客户端以 WS `MESSAGE_RECALLED` / 同步结果为准更新界面 |
| 非本会话消息 | 搜索范围只包含当前成员仍在的活跃会话；被移出群、群解散后不再命中 |
| 已读/未读 | 搜索结果不包含已读状态，需要时用消息 ID 调已读查询接口 |

---

## 5. 分页与会话范围

- 翻页时**所有过滤条件必须与第一页一致**，只替换 `cursor`；条件变化后必须从第一页重新开始。
- 不要用页码、`offset` 或 `seq` 猜测下一页；`cursor` 是不透明串。
- `conversationId` 不传 = 在当前成员全部活跃会话内搜索（可能跨多个会话），前端需要展示会话来源（用 `conversationId` 关联本地会话列表）。
- 搜索结果里的 `seq` 只用于在会话内定位展示，不要当作全局排序号。

---

## 6. 权限与安全

- 租户与成员身份**只从 access token 取**，前端不要传 `tenantId` / `memberId`。
- 指定 `conversationId` 但当前成员不在该会话：`40302`。
- 指定会话不存在或已解散：`40401`。
- `snippet` 渲染前**必须先做 HTML 转义**，再把 `[[H]]` / `[[/H]]` 替换为 `<mark>` / `</mark>`；禁止直接 `dangerouslySetInnerHTML` 拼接原始片段。
- 日志与埋点不要上报完整 `snippet`（可能包含消息正文）。

---

## 7. 错误码

| code | 场景 | 前端处理 |
| --- | --- | --- |
| `0` | 成功 | 正常渲染 |
| `40001` | 参数非法（条件不足、limit 越界、cursor 非法、时间区间非法） | 修正请求；不要自动重试 |
| `40101` | 未登录或 token 失效 | 跳转登录 |
| `40302` | 不在指定会话成员范围 | 提示无权限并清理该会话入口 |
| `40401` | 会话不存在/已解散 | 从会话列表移除 |
| `42901` | 网关限流（搜索与其它 `/api/v1/**` 共享按 IP 限流） | 按 `Retry-After` 退避，输入场景必须 debounce |
| `50301` | 搜索服务不可用（ES 未启用或不可达） | 展示「搜索暂不可用」，保留本地消息，稍后重试；不要清空本地数据 |

---

## 8. 前端交互建议

1. **输入防抖**：关键词输入 300ms debounce；空输入且无其他过滤条件时禁止发请求。
2. **三态展示**：加载中（骨架屏）、空结果（「没有找到相关消息」）、错误（区分 50301 降级与其它错误）。
3. **结果点击**：用 `messageId + conversationId` 在本地消息缓存定位；本地没有时走增量同步补齐（开发参考文档 §8），不要为单条结果另拉全文接口。
4. **附件结果**：展示 `fileName` / `fileSize` / `contentType`；下载仍走附件下载接口 `GET /api/v1/attachments/{fileId}/download-url`（搜索结果不直接返回 `fileId`，可用消息同步拿到附件引用）。
5. **时间过滤**：`startTime` / `endTime` 用本地时间选择器转为 epoch millis，注意时区。
6. **不要轮询搜索接口**当作消息流；新消息、撤回走 WS 与同步链路，已读走 HTTP 上报。
7. **会话内搜索**：切换会话时重置关键词与 `cursor`，避免把上一会话的游标用到新会话。

---

## 9. 联调示例

```ts
async function searchMessages(token: string, body: MessageSearchRequest) {
  const resp = await fetch("/api/v1/search/messages", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify(body),
  });
  const json = await resp.json();
  if (json.code !== 0) {
    throw new Error(`search failed: ${json.code} ${json.message}`);
  }
  return json.data as MessageSearchResponse;
}
```

```bash
curl -X POST "http://192.168.10.105:8081/api/v1/search/messages" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer <accessToken>" \
  -d '{"keyword":"验收","conversationId":64,"limit":20}'
```

---

## 10. 验收清单

- [ ] 关键词能搜到正文消息，`snippet` 高亮标记被正确转义并渲染。
- [ ] `conversationId`、`senderMemberId`、`msgType`、`hasAttachment`、`startTime/endTime` 可任意组合过滤。
- [ ] 只传 `conversationId` 时前端不会发请求（或收到 40001 有明确提示）。
- [ ] 游标翻页连续、无重复无遗漏；最后一页 `nextCursor = null`。
- [ ] 附件消息可用文件名关键词与 `hasAttachment: true` 搜到。
- [ ] 非会话成员指定 `conversationId` 返回 40302 并有提示。
- [ ] 已撤回消息不出现在搜索结果中。
- [ ] ES 不可用时展示降级提示，本地消息与其它功能不受影响。
- [ ] 搜索输入有 debounce，不触发 42901。

---

## 11. 变更记录

| 版本 | 日期 | 内容 |
| --- | --- | --- |
| v1.0 | 2026-12-03 | 新增消息与附件搜索接入说明：接口契约、检索语义、分页、权限、错误码、验收清单 |
