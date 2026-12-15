# 让 LDAP / AD 员工和团队进入组织目录

## Why

企业今天能用 LDAP 登录，但为数百名员工逐人登记、调组和核对离职仍依赖人工。#1258 也证明了登录、搜索一个员工和完整读取目录是三种不同的能力，企业需要在开通前看清可用范围。

## What Changes

- 用内置模板和受控自定义配置覆盖更多 LDAP 实现。分别报告登录、人员同步、直接组关系、明确禁用信号的实测结果。保留已有登录连接和其稳定标识语义。
- 在组织「目录来源」新增独立的只读 LDAP / AD 连接。手动或定时读取指定范围的完整分页结果，只应用审批过的差异。首次同步先生成待首登成员。
- 明确禁用可由管理员为单个来源选择自动暂停，默认关闭。缺失、移组、范围缩小和读取故障分开处理。仅管理本来源拥有的成员，已有成员经精确绑定核对和人工确认后可以参与组同步，保留原管理来源。
- 单独提供同组织同身份域的批量首登登记。员工仍须本人登录。沿用独立的 Namespace 授权预览和确认，不因导入而授予团队角色。

## Capabilities

### New Capabilities

- [enterprise-ldap-profiles](specs/enterprise-ldap-profiles/spec.md) 目录模板、受控映射、连接隔离和兼容性检查。
- [enterprise-ldap-directory-sync](specs/enterprise-ldap-directory-sync/spec.md) 分页对账、成员归属、直接组关系、暂停、恢复和管理体验。
- [enterprise-ldap-batch-registration](specs/enterprise-ldap-batch-registration/spec.md) 导入后的批量登记、实际首登和团队授权衔接。

### Modified Capabilities

无已归档能力变更。沿用[LDAP 登录](../add-enterprise-ldap-login/proposal.md)、[企业身份边界](../enterprise-identity-platform/rollout-plan.md)、[目录对账](../enterprise-identity-p2b-directory-reconciliation/design.md)与[授权映射](../enterprise-identity-p3-namespace-entitlements/design.md)的既有契约。本批仅新增 LDAP 目录路径，既有单人登记、SCIM 和飞书行为不变。

## Impact

涉及组织控制台、目录与登录管理 API、生成类型、身份关联、会话与团队授权、审计、数据库迁移、定时调度、部署配置和中英文手册。默认关闭，先用隔离组织试点。参见[设计](design.md)、行为规范与[实施及验收记录](tasks.md)。

不写回目录、不管理员工密码、不按邮箱合并账号、不自动接管已有成员、不递归展开嵌套组、不实现供应商增量游标。后续方向见设计末节。
