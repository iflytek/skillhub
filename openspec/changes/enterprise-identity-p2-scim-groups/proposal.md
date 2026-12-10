# P2-A SCIM 群组与直接成员同步

## Why

P1 已经能接收目录用户的入职、资料更新和离职事件。外部目录现在还不能告诉 SkillHub 这些人属于哪些群组。P2-A 先把可追溯的群组和直接成员关系同步进来，为后续对账和 Namespace 授权提供数据基础。

## What Changes

- 在现有 Directory Connection 下增加入站 SCIM Groups，支持创建、查找、分页、改名、增减成员、替换及删除。
- 群组和成员关系按组织及目录连接隔离。删除群组只影响该群组，删除目录用户只清理该用户的目录群组关系。
- Groups 默认关闭，沿用 P1 的组织 allowlist 和凭证隔离，增加单独的 Groups 开关，方便单独验证和回退。
- P2-A 支持直接用户成员。部门树、嵌套组、全量对账、出站拉取和厂商 Connector 留待后续切片。群组到 Namespace 的角色映射属于 P3。

## Capabilities

### New Capabilities

- `enterprise-scim-group-lifecycle`：组织内由目录连接管理的 SCIM Group 和直接用户成员关系。

### Modified Capabilities

本批新增 Groups 能力，沿用已合并 P1 的 Users HTTP 契约。

## Impact

影响 SCIM 路由与发现文档、目录持久化、审计、部署配置和自动化验收。使用向前 Flyway 迁移。登录、平台账号、组织成员授权和 Namespace 角色仍使用各自已有入口。
