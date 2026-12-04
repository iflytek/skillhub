# 企业接入总览与员工工作台

## Why

组织详情目前提供成员和身份接入入口。管理员要跨区块核对 OIDC、目录来源、员工首登和 Namespace 授权，才能判断当前配置进度及下一步。#1204 合入后，SCIM 员工可以使用原成员记录完成 OIDC 首登，也有了可复用的预授权管理入口。

## What Changes

- 在组织详情的默认「概览」中增加企业接入状态列表和一条当前查看者可执行的下一步。各行跳转至原有管理区块。
- 分别展示登录连接配置与历史成功登录、SCIM 和飞书来源、员工首登登记、Namespace 映射与应用记录。每项使用对应业务数据判定。
- 新增组织级只读摘要，按组织、查看者和现有资源权限收敛结果。继续使用现有接口执行配置、密钥轮换、首登登记与撤销、目录应用和 Namespace 授权。
- 增加按目录成员定位的员工工作台，在一个页面查看目录供给状态、已有身份关联和可用的首登管理动作。
- 展示员工的目录群组、Namespace 映射、已应用的目录授权及可见的独立手工授权。沿用原有预览、应用、停用和所有权交接流程。
- 在隔离环境验证 Keycloak 与 Casdoor 的真实 OIDC 互操作及回退，交付真实企业灰度操作手册。企业灰度执行依赖已授权的试点组织、负责人、账号与观察窗口。

## Capabilities

### New Capabilities

- `enterprise-onboarding-overview` 提供组织级接入状态、按权限展示的下一步及原有管理区块的导航。
- `enterprise-member-onboarding` 提供目录成员的首登管理、授权来源追溯与可重复的 OIDC 接入验收。

### Modified Capabilities

本次变更消费已有登录、目录和 Namespace 授权契约。见 [企业身份实施路线图](../enterprise-identity-platform/rollout-plan.md)、[企业 OIDC 登录](../enterprise-identity-r1c-oidc-login/proposal.md)、[SCIM 用户生命周期](../enterprise-identity-p1-scim-users/proposal.md)、[飞书目录对账](../enterprise-identity-p2b-directory-reconciliation/proposal.md)与 [Namespace 授权](../enterprise-identity-p3-namespace-entitlements/proposal.md)。

## Impact

- Web 复用组织详情路由、页签、主题、现有组件和翻译体系。
- 服务端新增只读摘要及 OpenAPI 契约。既有写入端点、权限规则和审计路径沿用当前行为。
- 验收覆盖新组织、部分配置、完成接入、连接暂停、目录供给关闭、角色隔离和读取错误。浏览器验收使用隔离环境和 Windows Ego。
- [PR #1207](https://github.com/iflytek/skillhub/pull/1207) 统一承载总览、员工工作台、授权追溯、互操作验证和灰度手册。按依赖拆为可独立评审的提交，最终对同一候选运行集成验收。SAML、CAS、LDAP 登录及新增厂商目录连接器仍沿用路线图中的试点需求触发条件。
