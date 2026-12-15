# gateway/ — 登录、认证与 HTTP 入口

> 仅在本目录生效。设计依据：§5.1、§15。

## 必须
- `tenant_id` 只从解析出的身份上下文取，**绝不信任请求里带的 tenant_id**。
- 限流、鉴权失败、越权访问（token 租户与请求租户不一致）必须记审计：`tenant_id`、`member_id`、IP、UA。
- 不把异常栈、内部错误细节透给客户端。
- 不是反向代理：TLS 卸载与初步分流由 Nginx / 云 LB 完成，WebSocket 从 LB 直连 Connect，不经过 Gateway。
- 网关不直接读写消息/会话表、不访问对象存储；身份以 `X-Actor-Member-Id` / `X-Device-Id` 传给 Message（已由 `RepositoryGuardTest` 拦截依赖方向）。

## 已知限制
- `trusted-proxies` 只在单测/本地验证，未在真实 LB 地址下验证。
- 审计只落日志，`operation_audit_log` 表未建。
- 限流只按 IP，暂无租户/用户维度配额。
