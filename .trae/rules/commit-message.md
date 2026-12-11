---
alwaysApply: true
---

# 提交信息

格式：`<type>(<module>): <简述>`

- `type`：`feat | fix | refactor | test | docs | perf`
- `<module>`：目录名 `gateway | core | message | dispatch | connect | common`
- 简述用中文，不超过 50 字，结尾不加句号
- 一个提交只做一件事；涉及消息链路或表结构时，正文补一行“验证方式”

CI 会校验最后一次提交的主题行；`Merge` 开头的合并提交跳过。
