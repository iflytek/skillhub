# 企业接入总览

## Why

组织详情目前提供成员和身份接入入口。管理员要跨区块核对 OIDC、目录来源、员工首登和 Namespace 授权，才能判断当前配置进度及下一步。#1204 合入后，SCIM 员工可以使用原成员记录完成 OIDC 首登，也有了可复用的预授权管理入口。

## What Changes

- 在组织详情的默认「概览」中增加企业接入状态列表和一条当前查看者可执行的下一步。各行跳转至原有管理区块。
- 分别展示登录连接配置与历史成功登录、SCIM 和飞书来源、员工首登登记、Namespace 映射与应用记录。每项使用对应业务数据判定。
- 新增组织级只读摘要，按组织、查看者和现有资源权限收敛结果。继续使用现有接口执行配置、密钥轮换、首登登记与撤销、目录应用和 Namespace 授权。
- 后续批次承接逐人入职工作台、授权来源追溯、新协议及真实企业灰度。

## Capabilities

### New Capabilities

- `enterprise-onboarding-overview` 提供组织级接入状态、按权限展示的下一步及原有管理区块的导航。

### Modified Capabilities

本次变更消费已有登录、目录和 Namespace 授权契约。见 [企业身份实施路线图](../enterprise-identity-platform/rollout-plan.md)、[企业 OIDC 登录](../enterprise-identity-r1c-oidc-login/proposal.md)、[SCIM 用户生命周期](../enterprise-identity-p1-scim-users/proposal.md)、[飞书目录对账](../enterprise-identity-p2b-directory-reconciliation/proposal.md)与 [Namespace 授权](../enterprise-identity-p3-namespace-entitlements/proposal.md)。

## Impact

- Web 复用组织详情路由、页签、主题、现有组件和翻译体系。
- 服务端新增只读摘要及 OpenAPI 契约。既有写入端点、权限规则和审计路径沿用当前行为。
- 验收覆盖新组织、部分配置、完成接入、连接暂停、目录供给关闭、角色隔离和读取错误。浏览器验收使用隔离环境和 Windows Ego。
