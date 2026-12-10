# P1 SCIM 用户生命周期设计

## 边界

```text
DirectoryConnection (provisioning)
  -> SCIM bearer credential
  -> SCIM User resource mapper
  -> DirectoryMembershipService
  -> OrganizationMembership(source=DIRECTORY)
  -> optional later identity correlation

LoginConnection (authentication)
  -> protocol Adapter
  -> IdentityAssertion
  -> unified identity core
  -> session
```

SCIM 不调用登录 Adapter、不创建公共 OAuth binding、不读取 LoginConnection secret，也不授予 Namespace 权限。

## 标识与状态

- Directory resource key：`(directoryConnectionId, externalResourceId)`。
- `externalResourceId` 优先使用 SCIM `id`，没有时使用经校验的 `externalId`；两者都缺失拒绝创建。
- `userName`、primary email、displayName、department、employeeNumber 和 active 是可同步 profile/status 字段。
- `MembershipSourceType.DIRECTORY` 表示目录来源。初次创建为 `PROVISIONED`；`active=false` 映射为 `SUSPENDED`，DELETE 映射为 `DEPROVISIONED`。
- `OrganizationMembership.userId` 可以为空，企业登录时再由统一身份核心按 typed subject/预授权策略激活。

## HTTP 契约

Base path：`/api/v1/organizations/{organizationId}/directory-connections/{connectionId}/scim/v2`。

P1 支持：

- `/ServiceProviderConfig`
- `/ResourceTypes`
- `/Schemas`
- `/Users`
- `/Users/{id}`

Users 列表必须分页、稳定排序并限制最大 `count`；支持安全的 `externalId`/`userName` filter。POST/PUT/PATCH/DELETE 必须幂等或返回标准冲突；跨 Organization 资源不泄漏存在性。

## 安全与回滚

- secret 使用 envelope 加密和只写轮换；response、日志、审计和错误不包含 secret/token/password/raw body。
- 连接默认关闭，先测试再激活；请求受到 body、filter、分页、速率和并发限制。
- 出错先移除 allowlist、暂停 Directory Connection；保留目录事实和审计，不执行 down migration，不影响 R1-C OIDC。

## Casdoor SCIM 参考点与不采用项

参考版本：本机 Casdoor checkout `45d3e714`（2026-11-23）。对照文件：
`routers/router.go`（`/scim/*`）、`controllers/scim.go`（`HandleScim`）、
`controllers/util.go`（`RequireAdmin`）、`scim/server.go`（schema 与资源字段）、
`scim/filter.go`（filter 到数据库条件）、`scim/user_handler.go`、`scim/group_handler.go`。

| 维度 | Casdoor | 本实现 | 取舍与理由 |
|---|---|---|---|
| 入口 | `web.Router("/scim/*", …HandleScim)`，挂在 Casdoor Web 应用下 | `/api/v1/organizations/{organizationId}/directory-connections/{connectionId}/scim/v2` | 采纳「标准 SCIM 2.0 端点」；不采纳与登录页同一路由前缀，避免 IdP 与浏览器会话共享入口 |
| 鉴权 | `RequireAdmin()`：要求已登录的 Casdoor 会话，且为组织管理员；built-in 用户跨组织 | 每条 Directory Connection 独立的 bearer credential，连接级暂停/轮换 | 不采纳会话管理员鉴权：IdP 侧无法持有浏览器会话，也无法按连接暂停。连接级 token 才能表达「这条目录同步被暂停」 |
| 组织范围 | 由管理员所属组织推导，无独立连接概念；全局管理员可跨组织 | `organizationId + connectionId` 双重范围；跨组织资源表现为不存在 | 采纳「不泄漏存在性」；不采纳全局管理员隐式跨组织，平台角色不应绕过目录连接边界 |
| 资源与 schema | 依赖 `github.com/elimity-com/scim`，支持 Users、Groups 的 CRUD/PATCH | P1 仅 Users（含 ServiceProviderConfig/ResourceTypes/Schemas）；Groups 在 P2-A 独立交付 | 采纳标准 schema 与 PATCH 形状；不采纳 P1 同时开放 Groups，群组涉及组织关系语义，已由 `enterprise-identity-p2-scim-groups` 单独设计 |
| filter | 白名单属性（`externalId`、`userName`、`displayName`、`emails(.value)`、`organization` 等），翻译为数据库条件，count 与分页一致；支持 eq/ne/co/sw/ew/gt/ge/lt/le | 仅 `externalId`/`userName` 的等值 filter，分页有上限 | 采纳「filter 下推到查询，count 与页一致」和「白名单外返回 invalidFilter」；不采纳广泛属性与排序比较，用户名/邮箱的字典序语义没有产品承诺，缩小面更容易证明安全 |
| DELETE 语义 | `object.DeleteUser` 直接删除用户 | 映射为成员 `DEPROVISIONED`，保留目录事实与审计 | 不采纳物理删除：目录撤回必须可审计、可恢复，且可能仍需保留账号绑定 |
| PATCH 字段 | 包含 `password`，写入 Casdoor 用户密码 | 只接受 profile/status 白名单字段，拒绝密码 | 不采纳密码下发：目录同步不是凭据通道，密码进入同步面会扩大泄露与重置语义 |
| 组织归属 | 复用 Casdoor 用户表 `owner` 列表达组织 | `OrganizationMembership(source=DIRECTORY)`，`user_id` 可为空 | 不采纳复用平台账号表：目录先于登录存在，成员需要独立来源、生命周期与 authority version |
| 冲突与重放 | 依赖库与数据库约束 | `(connectionId, externalResourceId)` 幂等键、ETag/If-Match、重复事件重放 | 采纳显式幂等键（Casdoor 未单独定义）；本实现需要可证明的重放语义 |

以上仅为实现对照，不改变 P1 契约；若后续升级 Casdoor 参考版本，应重新核对 `scim/` 目录并更新本节。
