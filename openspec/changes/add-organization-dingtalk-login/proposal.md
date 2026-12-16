## Why

已有企业客户以钉钉作为员工身份源，希望员工直接用钉钉账号登录 SkillHub，并进入所属组织、沿用既有成员与 Skill 权限。现有钉钉登录（公共 Provider）只建立平台会话，不携带 Organization/LoginConnection 上下文，无法按组织启用、暂停、撤权或审计，也不能把公共登录语义扩散到企业目录存取。

本变更先交付**企业钉钉登录连接**；钉钉通讯录与部门同步（目录连接器）、群组到 Namespace 的授权映射不在本变更内。参考本地 Casdoor `idp/dingtalk.go` 与 `object/syncer_dingtalk.go`（checkout `45d3e714`）的实现取舍，沿用 SkillHub 已有组织登录连接、统一身份核心和会话撤权模型。

## What Changes

- 组织内新增可独立配置、探测、启用、暂停、恢复和停用的钉钉登录连接。管理员填写企业内部应用的 `appKey` 与 `appSecret`，以草稿完成一次真实登录探测后显式启用；`appSecret` 只进入密钥信封。
- 员工从组织链接、邮箱域发现或私有资源登录页进入，经钉钉授权码回调建立会话；首登要求预登记的稳定主体（`unionId`），已有账号须以本地密码或原绑定组织 OIDC 完成新鲜验证后显式绑定。
- 登录时使用应用凭据获取钉钉企业访问令牌，并通过企业成员查询确认该 `unionId` 属于本企业；非企业成员、缺失 `unionId`、租户/企业不匹配或上游失败均拒绝，不以 `openId` 或 `userId` 回退。
- 复用现有企业身份关联、成员准入、会话来源守卫与审计；钉钉邮箱和手机号视为未验证，不用于账号自动合并或接管。
- 功能默认关闭，复用组织 OIDC 企业登录开关、组织白名单和回调基址（与飞书企业连接一致）；提供参考服务完成无真实厂商凭证的端到端验收，真实企业内部应用凭据和真实企业（corp）成员范围作为发布门禁。

## Capabilities

### New Capabilities

- `enterprise-dingtalk-login`：组织级钉钉登录连接的配置、授权码登录、员工首登与本人绑定、会话生命周期和验收。

### Modified Capabilities

沿用统一身份核心、组织登录发现、成员准入与 Namespace 授权契约；新增 `dingtalk` 登录适配器键与 `dingtalk` 主体类型，不改变现有 OIDC/LDAP/CAS/SAML/飞书企业登录、公共钉钉登录和 SCIM 目录同步的行为。

## Impact

- 影响 `skillhub-auth` 的钉钉协议客户端与企业会话来源，`skillhub-app` 的连接管理、登录发现、回调、首登登记与本人绑定服务，以及 Web 的组织接入控制台和登录/确认页。
- 在现有 `LoginConnectionRevision` 持久化中新增钉钉专属配置列与加法迁移，扩展配置互斥约束；更新 OpenAPI 与生成的 Web 类型。
- 更新中英文部署手册与发布配置说明；`SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED`、`SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST`、`SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI` 与 Web 企业登录开关需包含钉钉连接。
- 本地验收使用隔离组织、测试账号、参考服务和 Windows Ego；真实企业内部应用验收另行记录，不以模拟通过代替真实接入通过。
