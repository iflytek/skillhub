# 企业域名验证与邮箱找组织

## Why

员工已有企业邮箱，但不知道组织短名或没有收到分享链接时，无法自行找到 SkillHub 的企业登录入口。组织身份管理员也缺少验证域名归属和控制该入口是否公开的工作台。

## What Changes

- 在「我的组织 → 企业接入总览」提供「企业域名」。有 `MANAGE_DOMAINS` 权限的身份管理员可添加域名、按 DNS TXT 指引验证归属、开启或关闭邮箱发现，以及停用域名。
- 在企业登录页提供「用企业邮箱找组织」。浏览器只提交邮箱域名。命中已验证且明确公开的域名时，展示组织及当前可用的登录方式，员工选择后沿用现有流程。
- 域名精确匹配，一个域名同时最多由一个组织验证。已有域名和新验证域名均默认关闭邮箱发现。组织短名、分享链接及既有登录流程继续可用。
- 本批交付邮箱到登录入口的导航。邮箱所有权、账号绑定、首次登录自动入会、目录同步与资源授权沿用各自的规则。
- 首版采用公司统一登录、团队分别授权的组织结构。研发和销售可共用一个组织入口，在各自 Namespace 中取得已批准的资源权限。共享域名的独立组织继续使用自己的组织链接。

## Capabilities

### New Capabilities

- `enterprise-domain-discovery` 提供组织域名验证管理与员工邮箱发现，落实[企业组织的域名归属约束](../enterprise-identity-platform/specs/enterprise-organizations/spec.md#requirement-organization-domains-have-verified-ownership-lifecycle)，复用[企业登录交付](../enterprise-sign-in-handoff/specs/enterprise-sign-in-handoff/spec.md)的连接可见性和回跳行为。

### Modified Capabilities

- 无独立的破坏性契约变更。已有按组织短名发现的请求和响应继续受支持。

## Impact

- 组织管理 API、组织域名记录、审计、匿名登录发现 API、Web 登录与组织页面、生成 API 类型及部署操作说明。
- 用本地 DNS、真实 PostgreSQL、隔离身份源和 Windows Ego 验证功能。#628 继续跟踪统一身份整体架构。
