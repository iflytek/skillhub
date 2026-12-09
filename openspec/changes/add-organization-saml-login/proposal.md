## Why

只提供 SAML 2.0 的企业需要让员工使用既有 IdP 访问 SkillHub。管理员应能在企业接入总览完成配置、试登和换证。对已经通过 OIDC 使用 SkillHub 的员工，成功标准是回到同一平台账号、同一成员和原来获准访问的资源。

## What Changes

- SkillHub 作为服务提供方（SP），在组织内增加可独立配置和撤权的 SAML 登录连接。首期使用 SP 发起的 Web Browser SSO；企业门户可收藏组织登录链接。
- 管理员导入 IdP 元数据、交换 SP 元数据、选择稳定主体标识、以草稿试登，再显式启用。支持 SP 签名登录请求、IdP 签名响应或断言、签名证书轮换及 SkillHub 本地退出。
- 新员工凭预登记的稳定标识确认首登。已有员工重验本地密码，或通过原已绑定的组织 OIDC 身份完成新鲜认证，再验证 SAML 身份并确认绑定。纯 OIDC 员工无需先设置本地密码。
- 复用组织链接、邮箱域发现、私有资源回跳与既有成员授权。首期排除 IdP 主动投递、加密断言、SAML 单点退出、元数据 URL 自动刷新和 SAML 自动建号入会。

## Capabilities

### New Capabilities
- `enterprise-saml-login`：组织级 SAML 接入、员工首登与本人绑定、连接生命周期和互操作验收。

### Modified Capabilities

沿用现有身份关联、登录发现、成员准入和资源授权契约。新增登录方式及仅用于本人绑定的 OIDC 重验用途，其增量行为集中在本变更。

## Impact

涉及组织连接和修订、密钥管理、身份适配器、跨节点浏览器事务、OIDC 重验、会话撤权、企业接入总览、登录页、国际化、生成的 API 类型和部署手册。功能默认关闭，可分组织试点。[行为规范](./specs/enterprise-saml-login/spec.md) · [设计与参考](./design.md) · [交付与验收](./tasks.md)
