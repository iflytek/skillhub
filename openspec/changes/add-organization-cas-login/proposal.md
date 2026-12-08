## Why

使用 Apereo CAS 或 Casdoor CAS 服务的企业需要让员工直接使用已有的 CAS 单点登录。#456 的早期实现 #657 已合入 `big-main`，当前 `main` 的企业接入统一使用组织级登录连接。本变更将标准 CAS 2.0/3.0 接入这一模型，使企业可以独立配置、试点和撤销本组织的 CAS 登录。

## What Changes

- 增加默认关闭的组织 CAS 登录连接。身份管理员在现有身份接入页面管理不可变修订、探测、激活、暂停及恢复。部署方核准组织、CAS Server 和 Service 回调边界。
- 员工按组织标识选择 CAS 并跳转到 CAS Server。CAS 2.0 使用 XML，CAS 3.0 优先使用 JSON，并接受同一次校验返回的合规 XML。SkillHub 验证一次性 Service Ticket、精确 Service URL 和发起登录的浏览器事务。
- 统一身份核心根据经验证的稳定 subject、有效绑定和精确首登预授权决定是否建立企业会话。已有平台账号由本人重新证明后确认绑定。保留 SkillHub 组织权限、审计及会话撤权规则。
- 沿用现有本地退出和通过组织、成员、连接或绑定状态施行的撤权能力。本批范围限于 CAS 客户端的浏览器登录与本人绑定。CAS Server、CAS 1.0、Proxy Ticket、跨应用 Single Logout、平台级全局 CAS Provider 和其他协议分别立项。

## Capabilities

### New Capabilities

- `enterprise-cas-login` — 组织级 CAS 连接治理、浏览器票据验证、企业身份关联、会话与回退。

### Modified Capabilities

已有 OIDC、LDAP、SCIM、公共登录、CLI 和 API Token 保持现有契约。CAS 认证与绑定不产生 #955 的 OIDC 默认团队入会资格。

## Impact

- 影响 `skillhub-auth` 的协议适配和企业 Session Origin，`skillhub-app` 的连接管理、匿名发现、回调和关联流程，以及 Web 的组织登录和管理界面。
- 在现有 `LoginConnectionRevision` 持久化中增加 CAS 专属配置和兼容迁移。更新 OpenAPI、生成的 Web 类型以及发布配置与部署说明。
- 本地验收使用真实 Apereo CAS 和固定版本 Casdoor，采用隔离组织及账号，并以 Windows Ego 核对发布镜像的浏览器流程。
- 需求和参考 [#456](https://github.com/iflytek/skillhub/issues/456) · [旧 CAS 实现 #657](https://github.com/iflytek/skillhub/pull/657) · [Apereo CAS 规范](https://apereo.github.io/cas/development/protocol/CAS-Protocol-Specification.html)。
