# core/ — 租户、账号、组织、群与会话

> 仅在本目录生效。设计依据：§3、§5.2、§6。第一阶段 Core 是独立代码边界，**不强制独立部署**。

## 领域模块

`tenant` / `user` / `tenant-member` / `department` / `organization` / `group` / `conversation` / `membership` / `admin`

## 职责

- 租户与企业基础资料、全局账号与租户成员关系。
- 员工资料、状态、组织关系；部门树与多部门成员关系；通讯录查询。
- 群组创建、解散、成员管理；会话创建与会话成员关系；会话列表所需的业务元数据。
- 群权限与成员权限校验。

## 业务不变量

- 一个全局账号（User）与租户成员（Tenant Member）**分开建模**，不要把"登录账号"和"员工身份"混成一张表。
- 单聊由通讯录驱动，**没有好友申请 / 好友关系**；发起前校验同租户、状态有效、允许互联系。
- 部门是**多对多**：一个成员可属于多个部门，部门是树形结构。
- 组织调整、部门变动、成员离职**不删除历史会话和历史消息**；保留发送者身份快照。
- 离职 / 禁用只收回访问权，历史数据与审计关联保留。
- 群规模：普通群 ≤100、大群 101–500、超大群 501–1000；**1000 人按普通群处理**。
- 禁止跨租户建群、邀请、私聊；所有查询带 `tenant_id`。

## 不做

- 不做消息权威写入、seq 分配、副本展开（归 Message）。
- 不解析群成员结构来做投递（归 Message 群模块）。
- 不做群成员缓存的增量维护 / 版本号 / `join_seq` / `leave_seq`；缓存由 Message 读路径维护，Core 只负责变更后整体失效。

## 群成员缓存失效

- `im_conversation_member` 的加人、移除、退群、解散统一登记 `GroupMemberCacheEvictor`，**事务提交后**删除 `nightim:cache:group-members:v1:{tenant}:{conversation}`；回滚不删。
- 事务内不发起 Redis 调用；删除失败只告警，Message 侧 60 秒 TTL 兜底。
- 不做增量维护，变更后整体删除，由 Message 下次展开时回源重建。
- 当前覆盖：`GroupMemberCacheEvictorTest` 3 例、`GroupMemberCacheEvictorIT` 2 例（真实 Redis：提交后删除、回滚保留）。

## 验收

- 建群 / 邀请 / 单聊发起都有"跨租户必失败"的用例。
- 离职成员用例：访问被拒，历史消息仍可查、发送者快照完整。
- 群成员变更后缓存 Key 必须删除；缓存失效失败不得阻断群成员变更事务。

## 已知边界

- Message 撤回逻辑会直接读 `im_group_member.role_code` 判断群主/管理员；修改角色语义时需与 Message 同步评估。
- 第一阶段 Core 与 Message 共库，`im_conversation.last_seq` 实际由 Message 更新；改表结构需跨模块协调。
