# night-imServer Android 客户端开发指南

> 本文面向 Android 原生客户端（Kotlin + Jetpack Compose）。
> 后端契约以 [WebSocket 协议 v1](../api/websocket-protocol.md) 和 [前端开发参考文档](./frontend-development-guide.md) 为准；本文只写 Android 侧的落地方式、生命周期和本地存储，不重复完整字段定义。

## 0. 先回答：Web 文档能不能直接用

**能复用约 70%，不能整份照搬。**

| Web 文档内容 | Android 能否直接用 | 说明 |
| --- | --- | --- |
| HTTP 接口、字段、错误码 | ✅ 可以 | 与平台无关，原样遵守 |
| WebSocket 命令、Envelope、Protobuf | ✅ 可以 | 用同一份 `ws_protocol.proto` 生成 Java/Kotlin 类 |
| 发送状态机、ACK、同步游标语义 | ✅ 可以 | 语义完全一致 |
| IndexedDB / Zustand / TanStack Query | ❌ 不可用 | 换成 Room + ViewModel/StateFlow + Repository |
| 多标签页 / SharedWorker / BroadcastChannel | ❌ 不可用 | Android 单进程单连接，没有标签页概念 |
| Vite 代理 / CORS | ❌ 不需要 | Android 不受浏览器同源策略限制 |
| 页面可见性、`visibilitychange` | ❌ 不可用 | 换成 `ProcessLifecycleOwner` / `Lifecycle` |
| 浏览器文件选择、object URL | ❌ 不可用 | 换成 `ContentResolver`、`WorkManager` |
| 浏览器通知 | ❌ 不可用 | 需要 FCM/厂商推送，**当前后端还没有移动推送** |

结论：**协议层照 Web 文档，实现层按本文。**

---

## 1. 推荐技术栈

| 层 | 选型 | 说明 |
| --- | --- | --- |
| 语言/UI | Kotlin 2.x + Jetpack Compose | 单 Activity + Compose Navigation |
| 状态 | ViewModel + StateFlow | UI 只订阅 StateFlow，不直接碰网络 |
| 依赖注入 | Hilt | 便于替换 Fake WebSocket / Fake API |
| 网络 | OkHttp + kotlinx.serialization 或 Moshi | HTTP JSON；OkHttp 同时负责 WebSocket |
| WebSocket | OkHttp `WebSocket` | 二进制帧 + `im.v1.protobuf` 子协议 |
| Protobuf | `protobuf-javalite` + protobuf-gradle-plugin | 与后端 proto 保持一致 |
| 本地库 | Room | 消息、会话、游标、待发队列 |
| 偏好 | DataStore | deviceId、当前租户、轻量开关 |
| Token | EncryptedSharedPreferences / Keystore | 不要明文存 refresh token |
| 图片 | Coil | 下载 URL 每次现签，不长期缓存 |
| 后台任务 | WorkManager | 附件上传、周期性补偿同步；不承担长连接 |

最低建议 `minSdk 26`，`targetSdk 35`。

---

## 2. 工程结构

```text
app/
  src/main/java/com/example/im/
    App.kt
    di/                       # Hilt Module
    data/
      api/                    # HTTP Retrofit/OkHttp 接口
      ws/                     # WsClient、Envelope 编解码、重连
      db/                     # Room Entity/Dao/Database
      repository/             # AuthRepository、ChatRepository、SyncRepository
      model/                  # 领域模型
    feature/
      login/                  # 登录、租户选择
      conversations/          # 会话列表
      chat/                   # 聊天页、消息列表、输入框
      contacts/               # 通讯录、群成员
      search/                 # 消息/附件搜索
      settings/               # 退出、关于
    protocol/                 # proto 生成代码（或放到独立 module）
```

建议把 `protocol` 独立成 `:core:protocol` module，避免业务代码直接依赖生成的 `com.nightim.common.proto.*`。

---

## 3. 环境与地址

| 通道 | 开发地址 | 说明 |
| --- | --- | --- |
| HTTP | `http://192.168.10.105:8081` | Gateway；模拟器访问宿主机用 `10.0.2.2`，真机用局域网 IP |
| WebSocket | `ws://192.168.10.107:8085/ws` | Connect 节点；**当前没有 WS 负载均衡**，Dev 环境直连某个 Connect |

注意：

- Android 不受 CORS 限制，不需要代理。
- 开发环境是明文 `http/ws`，需要在 `network_security_config.xml` 里只对调试域名放开 `cleartextTrafficPermitted`；生产必须 `https/wss`。
- 客户端不要写死 Connect 节点；后续如果加 WS LB，只改配置。
- 模拟器访问本机后端用 `10.0.2.2`；访问 VM 用 VM 的局域网 IP。

---

## 4. Protobuf 接入

Android 只需要 WebSocket 协议文件：

```text
common/src/main/proto/im/ws/v1/ws_protocol.proto
```

`message_service.proto` / `push_service.proto` 是服务端内部 gRPC 契约，Android 不需要。

### 4.1 Gradle 配置

```kotlin
plugins {
    id("com.google.protobuf") version "0.9.4"
}

android {
    // ...
}

dependencies {
    implementation("com.google.protobuf:protobuf-javalite:3.25.3")
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.25.3"
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") {
                    option("lite")
                }
            }
        }
    }
}
```

把 `ws_protocol.proto` 放到 `app/src/main/proto/im/ws/v1/`，目录层级必须与 `package`/`import` 一致。

R8/ProGuard 保留生成类：

```proguard
-keep class com.nightim.common.proto.** { *; }
-dontwarn com.google.protobuf.**
```

### 4.2 握手与帧

- 子协议：`im.v1.protobuf`，必须放在 `Sec-WebSocket-Protocol`。
- 只发二进制帧，文本帧会被服务端 `ERROR` 并关闭。
- 每帧都是 `WsEnvelope`，用 `WsEnvelope.parseFrom(bytes)` 解析。

```kotlin
val request = Request.Builder()
    .url(wsUrl)
    .header("Sec-WebSocket-Protocol", "im.v1.protobuf")
    .build()

val webSocket = okHttpClient.newWebSocket(request, listener)

// 发送：只能是二进制
webSocket.send(ByteString.copyFrom(envelope.toByteArray()))
```

建议加一个契约测试：计算本地 proto 与后端 `common/src/main/proto` 的 SHA-256，不一致就让 CI 失败。

---

## 5. 认证

### 5.1 登录流程

```text
POST /api/v1/auth/login
  body: { username, password, deviceId, platform: "ANDROID" }

status=AUTHENTICATED            -> 保存 token，进入会话列表
status=TENANT_SELECTION_REQUIRED -> 展示 tenants
  POST /api/v1/auth/select-tenant
  body: { selectionToken, tenantId, deviceId, platform: "ANDROID" }
```

- `deviceId`：首次启动生成 UUID，存 DataStore，**卸载重装才换**；不要每次登录重新生成。
- `platform` 固定传 `ANDROID`（后端只校验非空）。
- access token 默认 30 分钟，refresh token 默认 7 天。
- **refresh token 会轮换**：刷新成功后旧 refresh token 立即失效，必须原子替换。
- refresh 要用单飞（Mutex/单线程）串行化，避免并发刷新触发 `40110 REFRESH_TOKEN_REUSED`，一旦出现只能重新登录。

### 5.2 Token 存储

- access token：内存 + 加密存储，进程重启可恢复。
- refresh token：EncryptedSharedPreferences 或 Keystore 加密后存 DataStore。
- 不要写日志、不要放 URL、不要放 WebSocket query。

```kotlin
// 刷新伪代码
suspend fun refreshIfNeeded(): String = mutex.withLock {
    val current = tokenStore.accessToken
    if (current != null && !tokenStore.isExpiring(current)) return current
    val response = api.refresh(tokenStore.refreshToken!!)
    tokenStore.save(response)
    response.accessToken!!
}
```

---

## 6. WebSocket 生命周期

### 6.1 建立连接

```text
OkHttp WebSocket 打开
  -> 10 秒内发送 AUTH（access_token 放 payload，不放 URL）
  -> 等 AUTH_RESULT
     success=true  -> 启动应用层心跳
     TOKEN_EXPIRED -> 刷新 token 后重连
     INVALID_TOKEN / MEMBER_DISABLED / ACCOUNT_DISABLED -> 停止重连，跳登录
```

- 心跳：默认每 30 秒发 `Command.PING`，等 `PONG`；90 秒没有任何帧服务端会断开。
- OkHttp 的 `pingInterval` 是 WS 控制帧，不能替代应用层 `PING`；Presence 续期依赖应用层心跳。
- 同一进程只保留一条 WebSocket；多设备由后端 Presence 区分，不需要客户端维护多个连接。

### 6.2 重连

- 指数退避 + Full Jitter：1s、2s、4s、8s、16s，上限 30s。
- 网络恢复（`ConnectivityManager` 回调）、App 回到前台时立即重连一次。
- 重连成功后固定顺序：
  1. 发 `AUTH`；
  2. `GET /api/v1/sync/conversations` 拉水位；
  3. 对落后会话做增量同步；
  4. 重发待发队列，**复用原 `clientMsgId`**。
- `KICK` 处理：
  - `TOKEN_REVOKED` / `MEMBER_DISABLED`：清 token，跳登录；
  - `SERVER_SHUTTING_DOWN`：退避重连；
  - `CONNECTION_EXPIRED`：立即重连。

### 6.3 Android 后台限制（重要）

当前后端只有 WebSocket 实时推送，**没有 FCM/厂商推送，也没有设备 push token 注册接口**。这意味着：

- App 进程被系统杀死后，收不到实时消息；只能等下次打开 App 走同步补齐。
- Doze、后台限制、省电模式都会导致长连接不稳定。
- 如果产品要求“后台也能收到消息”，需要后端新增移动推送能力（厂商推送/FCM + 设备 token 表），不能只靠客户端保活。
- 过渡方案：需要后台在线的场景使用前台服务（带常驻通知），并明确告知用户；不建议做无通知的“保活”。

---

## 7. 发送消息状态机

本地状态建议：

```text
SENDING -> SENT
SENDING -> FAILED
SENDING -> RETRYING -> SENT / FAILED
```

规则：

- 点击发送立即生成 `clientMsgId = UUID`，写入 Room `pending_messages`，UI 先展示“发送中”。
- 所有重试（断线重发、超时重发）必须复用同一个 `clientMsgId`。
- 只有 `SEND_ACK.status=OK` 才算持久化成功，更新本地 `messageId`、`seq`、`serverTimestamp`。
- `DUPLICATE`：说明服务端已持久化，但不返回 `message_id/seq`；不要重复插入，触发一次该会话增量同步来补齐。
- `RETRYABLE`：按 `retry_after_ms` 退避重试。
- `REJECTED`：置为失败，展示错误，不自动重试。
- 发送频率 20 条/秒/连接；超限 `42901 RATE_LIMITED`，按 `retry_after_ms` 等待。
- 单帧上限 64 KB，文本正文上限 16 KB。

Room 待发表：

```kotlin
@Entity(tableName = "pending_messages")
data class PendingMessage(
    @PrimaryKey val clientMsgId: String,
    val conversationId: Long,
    val msgType: String,
    val text: String?,
    val fileId: String?,
    val createdAt: Long,
    val state: String // SENDING / RETRYING / FAILED
)
```

---

## 8. 接收、去重与 ACK

收到 `MESSAGE` 后：

1. 按 `messageId` 去重；自己其他设备的回声也按 `messageId` / `clientMsgId` 去重。
2. 写入 Room，更新会话 `lastSeq`。
3. 按 `conversationId + seq` 排序展示；`seq` 允许跳号，不要补空洞。
4. 批量回 `CLIENT_ACK`：建议 200ms 或积攒 50 条发一次，单帧最多 200 条。
5. `CLIENT_ACK` 只表示“客户端已接收”，**不等于已读**，也不推进同步游标。

```kotlin
val ack = ClientAck.newBuilder()
    .addAllItems(received.map {
        AckItem.newBuilder()
            .setMessageId(it.messageId)
            .setConversationId(it.conversationId.toString())
            .setSeq(it.seq)
            .build()
    })
    .setWantResult(false)
    .build()
```

`CLIENT_ACK_RESULT.removedCount` 可能小于 `acceptedCount`，属正常；ACK 失败可安全重试同一批。

撤回推送 `MESSAGE_RECALLED`（命令 16）：

- 按 `messageId` 幂等更新本地消息：`recalled=true`、`recalledAt=...`，清空正文/附件引用；
- 本地找不到就忽略，等增量同步或撤回补偿补齐；
- 不要为撤回推送单独拉全文。

---

## 9. 同步与 Room

### 9.1 本地表

| 表 | 关键字段 | 说明 |
| --- | --- | --- |
| `conversations` | `conversationId` PK、type、title、lastSeq、unreadCount、hasUnread、updatedAt | 会话列表；未读字段来自服务端 |
| `messages` | `messageId` PK、conversationId、seq、senderMemberId、clientMsgId、type、text、fileId...、recalled、recalledAt | 权威消息的本地副本 |
| `sync_cursors` | `(deviceId, conversationId)` PK、lastSyncedSeq | 游标必须落库 |
| `pending_messages` | `clientMsgId` PK、state | 待发送队列 |
| `read_receipts` | `messageId` PK、memberIds | 可选缓存 |
| `recall_cursors` | `conversationId` PK、afterRecalledAt | 撤回补偿游标 |

### 9.2 同步流程

```text
GET /api/v1/sync/conversations
  -> 每个会话的 lastSeq
  -> 对比 Room 里的 lastSyncedSeq
  -> lastSeq > cursor 的会话循环：
       GET /api/v1/sync/conversations/{id}/messages?afterSeq=cursor&limit=100
       -> Room 事务：
            1) upsert messages（messageId 去重）
            2) 更新会话 lastSeq
            3) cursor = scannedThroughSeq
       -> hasMore=true 继续
```

关键规则：

- 用 `scannedThroughSeq` 推进游标，**不要用最后一条消息的 seq**。
- 必须先写库、再推进游标，两步放在同一个 Room 事务里。
- `seq` 跳号是正常的，不要因为不连续去补拉。
- 同步结果包含自己发送的消息（其他设备回声），按 `messageId` 去重。
- 分页默认 100、上限 200。
- 触发时机：App 启动、WS 重连成功、回到前台、前台期间每 30 秒。

### 9.3 离线预览

`GET /api/v1/sync/offline/conversations/{id}` 只是 Redis 快速预览：

- 可能被裁剪、过期或写入失败；
- Redis 故障返回空，不报错；
- 不能作为权威数据，不能据此推进游标；
- 打开会话时可以先展示，随后仍走增量同步补齐。

---

## 10. 已读与撤回

### 10.1 已读

- 上报：WS `READ_RECEIPT_BATCH`（命令 17），单帧 1–200 条；每帧 `conversation_id` + `items[{message_id, sender_id, seq}]`，服务端回 `READ_RECEIPT_ACK`（命令 18，`accepted_count`）。失败（如 `50301`）可整批重发，服务端幂等。
- 攒批建议：200ms 或积攒 50 条发一次，发送前按 `message_id` 去重。
- HTTP `POST /api/v1/conversations/{conversationId}/read-receipts` **仅过渡保留**，新客户端不要再接入。
- 只上报对方发送的消息；重复上报幂等，不重复添加成员。
- 已读上报**不推进**同步游标，但会推进服务端未读水位。
- 整会话标记已读：`POST /api/v1/conversations/{conversationId}/read`，返回 `{conversationId, lastReadSeq}`，把水位推进到当前 `lastSeq`；之后到达的消息仍算未读。
- 查询：`GET /api/v1/messages/{messageId}/read-receipts`，返回 `{readCount, memberIds}`；没有未读名单，也没有实时推送。

### 10.2 撤回

- 撤回：`POST /api/v1/messages/{messageId}/recall`。
- 时间窗口由后端判断：发送者默认 2 分钟，群主/管理员默认 24 小时；客户端只按错误码提示。
- 成功后本地立即置为撤回状态；其他端通过 WS `MESSAGE_RECALLED` 或补偿接口获知。
- 补偿：`GET /api/v1/sync/conversations/{conversationId}/recalls?afterRecalledAt=&limit=`，按 `messageId` 幂等处理。
- 撤回不物理删除，`message_id` 和 `seq` 保留。

---

## 11. 附件

### 11.1 上传

```text
1. ContentResolver 读取文件，校验 ≤ 100MB
2. POST /api/v1/attachments/upload-credentials
   { fileName, fileSize, contentType, checksum? }
3. 拿到 { fileId, uploadUrl, contentType, expiresAt }
4. OkHttp PUT uploadUrl（Content-Type 必须一致，可带进度）
5. WS 发送 IMAGE/FILE/VOICE，fileId=fileId，text 必须为空
6. SEND_ACK OK -> 后端把附件从 PENDING 绑定为 BOUND
```

Android 注意：

- 大文件上传建议放 WorkManager + 前台通知，避免切后台被杀。
- `fileId` 只能绑定一条消息；发送失败可复用同一个 `fileId` 重试，返回 `40905` 说明已绑定，改走同步。
- 上传凭证 15 分钟有效，过期重新申请。
- 文件内容不经过 Gateway/Message/Connect，直传对象存储。

### 11.2 下载

`GET /api/v1/attachments/{fileId}/download-url`：

- URL 默认 10 分钟有效，每次使用前重新申请，不要长期缓存；
- 上传者始终可下载，绑定后会话成员可下载；
- 图片用 Coil 加载签名 URL；文件下载到 App 缓存目录，再用 `FileProvider` 打开。

---

## 12. 搜索

`POST /api/v1/search/messages`：

- 请求字段与 Web 文档 §3.11 一致：`keyword / conversationId / senderMemberId / msgType / hasAttachment / startTime / endTime / limit / cursor`。
- 分页把上一页 `nextCursor` 原样传回 `cursor`，不要用页码。
- 权限由后端收敛：只搜当前成员仍在的活跃会话，已撤回消息不返回。
- 附件搜索匹配文件名/元数据，**不解析文件内容**。
- `snippet` 里的 `[[H]]...[[/H]]` 是命中标记，渲染前先转义再替换样式。
- 索引有约 1 秒延迟；ES 不可用返回 `50301`，展示“搜索暂不可用”，不要清空本地消息。
- 点击结果：优先按 `messageId + conversationId` 在 Room 定位；本地没有时触发该会话增量同步补齐。

---

## 13. UI / Compose 建议

页面：

```text
LoginScreen
TenantSelectScreen
ConversationListScreen
ChatScreen
ContactsScreen / DepartmentMembersScreen
GroupDetailScreen
MessageSearchScreen
SettingsScreen
```

聊天页：

- `LazyColumn(reverseLayout = true)`，key 用 `messageId`，避免 seq 跳号导致重组错位。
- 消息状态：发送中转圈、失败重试、已撤回占位。
- 输入框支持文本、图片、文件、语音；发送按钮在空内容时禁用。
- 用 `collectAsStateWithLifecycle()` 订阅 ViewModel StateFlow。
- 会话列表没有最后一条消息预览；未读数/红点直接使用 `GET /api/v1/conversations` 返回的 `unreadCount / hasUnread`，后端不可用时降级为 `0/false`，不要本地假装有权威未读。

---

## 14. 安全

- Token 不进日志、不进崩溃上报、不进 URL。
- `android:allowBackup="false"`，或从备份规则中排除 token 文件。
- 生产禁用明文流量；开发用 `network_security_config.xml` 限定调试域名。
- R8 保留 protobuf 生成类；不要混淆 proto 字段。
- 可选证书固定（certificate pinning），但要考虑证书轮换风险。
- 消息正文、文件名、手机号不要打印日志。

---

## 15. 测试

| 层 | 方式 |
| --- | --- |
| 状态机/游标 | 纯 JVM 单测：发送重试、DUPLICATE、seq 跳号、游标事务 |
| Room | `Room.inMemoryDatabaseBuilder` 测试 upsert、去重、事务回滚 |
| HTTP | OkHttp `MockWebServer` |
| WebSocket | `MockWebServer` 的 `withWebSocketUpgrade` 模拟 AUTH/SEND_ACK/MESSAGE |
| 契约 | 本地 proto 与后端 proto 哈希比对 |
| 联调 | 真实 Gateway + Connect + 开发 MySQL/Redis/MQ/ES |

重点用例：

- 断线重连后用同一 `clientMsgId` 重发，不产生重复消息；
- `DUPLICATE` 后通过同步补齐 `messageId/seq`；
- 接收重复 `MESSAGE` 只入库一次；
- 同步中途失败不推进游标；
- 撤回推送与补偿接口幂等；
- 附件上传成功但发送失败，复用 `fileId` 重试。

---

## 16. 验收清单

- [ ] 登录、租户选择、刷新、退出全流程可用
- [ ] access token 过期自动刷新；`40110` 强制重新登录
- [ ] WS 首帧 AUTH、心跳、断线重连、KICK 处理正确
- [ ] 文本/图片/文件/语音发送，`SEND_ACK` 状态处理正确
- [ ] 接收、去重、按 seq 排序、批量 `CLIENT_ACK`
- [ ] 冷启动/重连/回前台增量同步，游标持久化
- [ ] 离线预览可用，且不会被当成权威数据
- [ ] 已读上报与已读名单查询
- [ ] 会话列表未读数/红点展示，整会话标记已读后红点消失
- [ ] 撤回、撤回推送、撤回补偿
- [ ] 附件上传/下载、`fileId` 绑定与 40905 处理
- [ ] 搜索分页、权限、ES 50301 降级
- [ ] 弱网、切网、后台/前台切换不丢消息
- [ ] 杀死进程后重启，同步能补齐

---

## 17. 已知后端缺口（Android 影响）

| 缺口 | Android 影响 | 建议 |
| --- | --- | --- |
| 没有移动推送 | 进程被杀后收不到实时消息 | 后端补 FCM/厂商推送 + 设备 token 表；短期用前台服务并明确告知 |
| 没有 `beforeSeq` | 不能向上翻历史；冷启动只能从 `afterSeq=0` 拉 | 先缓存已同步消息；后续和后端约定历史接口 |
| 会话列表无最后消息预览 | 列表无最后一条消息摘要 | 先只显示标题与未读数，后端补预览字段后再展示 |
| 未读数是水位近似值 | seq 跳号时未读数可能与实际略偏 | 直接使用服务端 `unreadCount/hasUnread`，不要本地二次计算覆盖 |
| 没有实时已读推送 | 已读人数不实时 | 打开详情时查询，低频轮询 |
| 附件无时长/缩略图 | 语音/图片体验受限 | 先展示文件大小/原图，等后端扩展 |
| WS 没有负载均衡 | 只能直连某个 Connect 节点 | 后续加 WS LB 或网关代理 |

---

## 附录 A：WebSocket 命令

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

## 附录 B：主要 HTTP 接口

| 方法 | 路径 | 用途 |
| --- | --- | --- |
| POST | `/api/v1/auth/login` | 登录 |
| POST | `/api/v1/auth/select-tenant` | 选择租户 |
| POST | `/api/v1/auth/refresh` | 刷新 token（轮换） |
| POST | `/api/v1/auth/logout` | 退出 |
| GET | `/api/v1/me` | 当前身份 |
| GET | `/api/v1/conversations` | 会话列表 |
| POST | `/api/v1/conversations/single` | 创建单聊 |
| GET | `/api/v1/conversations/{conversationId}` | 会话详情 |
| GET | `/api/v1/groups` | 群列表 |
| GET | `/api/v1/groups/{groupId}` | 群详情 |
| POST | `/api/v1/groups` | 建群 |
| POST | `/api/v1/groups/{groupId}/members` | 加人 |
| DELETE | `/api/v1/groups/{groupId}/members/{memberId}` | 移除成员 |
| GET | `/api/v1/directory/departments` | 部门树 |
| GET | `/api/v1/directory/members` | 成员搜索 |
| GET | `/api/v1/sync/conversations` | 会话水位 |
| GET | `/api/v1/sync/conversations/{id}/messages` | 增量同步 |
| GET | `/api/v1/sync/offline/conversations/{id}` | 离线预览 |
| POST | `/api/v1/conversations/{id}/read-receipts` | 已读上报（过渡；新客户端走 WS 命令 17） |
| POST | `/api/v1/conversations/{id}/read` | 整会话标记已读 |
| GET | `/api/v1/messages/{id}/read-receipts` | 已读名单 |
| POST | `/api/v1/search/messages` | 消息/附件搜索 |
| POST | `/api/v1/messages/{id}/recall` | 撤回 |
| GET | `/api/v1/sync/conversations/{id}/recalls` | 撤回补偿 |
| POST | `/api/v1/attachments/upload-credentials` | 上传凭证 |
| GET | `/api/v1/attachments/{fileId}/download-url` | 下载 URL |

## 附录 C：关键错误码

| code | 名称 | Android 处理 |
| ---: | --- | --- |
| 40001 | `INVALID_ARGUMENT` | 提示参数错误，不重试 |
| 40101 | `UNAUTHENTICATED` | 清 token，跳登录 |
| 40102 | `TOKEN_EXPIRED` | 刷新 token 后重试 |
| 40110 | `REFRESH_TOKEN_REUSED` | 强制重新登录 |
| 40302 | `NOT_CONVERSATION_MEMBER` | 退出会话，提示无权限 |
| 40305 | `ATTACHMENT_FORBIDDEN` | 提示无权限下载 |
| 40307 | `MESSAGE_RECALL_FORBIDDEN` | 提示无权撤回 |
| 40905 | `ATTACHMENT_ALREADY_BOUND` | 不要重复发送，走同步 |
| 40906 | `MESSAGE_RECALL_EXPIRED` | 提示超出撤回时间 |
| 42901 | `RATE_LIMITED` | 按 `Retry-After` 退避 |
| 50301 | `SERVICE_UNAVAILABLE` | 搜索/附件降级，可重试 |
