# Proposal

## Why

管理员需要让同一名员工从企业入口进入正确团队，并能判断停用后哪些访问仍然有效。现有协议、目录对账和授权分别有验收记录，但厂商覆盖、同步延迟、账号合并边界和跨节点回归仍有缺口，见 [#628](https://github.com/iflytek/skillhub/issues/628)。

## What Changes

- 为组织增加钉钉和企业微信登录。管理员配置、试登、启用，员工从组织链接、邮箱发现或私有资源进入，可关联已有账号。
- 为身份代理提供标准 OIDC 接入指引，增加按组织受控的签名网关断言接入。公共 OAuth 继续使用独立入口和凭证。
- 让 LDAP、AD、钉钉和企业微信通过只读连接读取目录。现有飞书和新增来源可定时生成差异、显示延迟、告警和重试。管理员确认才写入目录，授权映射独立确认。SCIM 推送保持现状。
- **BREAKING** 自助合并 API 对任一方涉及企业身份、组织成员或目录授权的请求返回冲突，界面引导原账号重验和显式绑定。普通账号继续双方确认。评估公共 OAuth V2 写入切换，保留现有写入权威。
- 以可重复的公共厂商登录、员工生命周期和两节点撤权验证上述行为。独立记录真实读屏器、厂商和企业试点证据，按原验收标准核对 #628。

## Capabilities

### New Capabilities

- `organization-workplace-login` 覆盖钉钉和企业微信登录、预登记、绑定以及恢复。
- `trusted-gateway-login` 定义身份代理与签名断言的信任边界。
- `directory-source-monitoring` 覆盖多来源读取、定时预览、失败处理和人工确认。
- `account-consolidation` 定义企业身份保护和普通账号合并的一致性要求。
- `identity-access-continuity` 定义不同入口、人员状态和节点下的实际资源访问结果。

### Modified Capabilities

无已归档能力需要改写。现有活动变更中的[公共登录兼容约定](../enterprise-identity-platform/specs/federated-authentication/spec.md)、[飞书对账](../enterprise-identity-p2b-directory-reconciliation/specs/enterprise-directory-reconciliation/spec.md)和[授权映射](../enterprise-identity-p3-namespace-entitlements/design.md)继续适用。

## Impact

影响 Java 认证、应用、领域和持久化模块，组织管理、登录和账号页面，API 与生成类型，配置及部署预检、CI 和运维文档。共享注册中心继续以 Namespace 为资源隔离边界。新增入口和调度默认关闭，保留旧连接和历史审计。本变更不发布版本、不进行稳定版升级、不操作生产目录，不修改云端镜像或 OSS。真实企业试点需要有权组织提供环境，缺少条件时保留未验收状态。
