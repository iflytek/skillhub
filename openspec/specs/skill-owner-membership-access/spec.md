# skill-owner-membership-access Specification

## Purpose
Reading and writing a Skill depends on current namespace membership rather than on historical ownership. The capability states what a removed owner keeps (public published content only), what they lose (internal reads and every write), how disabled accounts and rejoining behave, and which administrator authority stays separate.

## Requirements

### Requirement: REQ-OWN-01 成员移除 SHALL 保留技能归属和内容

> **Superseded in part:** for removals after the feature is enabled, "owner unchanged" is replaced by REQ-DEP-02. Content, address and history are still kept.

移除 TEAM 空间成员时，系统 SHALL 保留其技能的空间、地址、当前所有者、版本、文件和历史记录，不因成员移除自动删除、迁移、转让或下架。此规则不限制既有管理员另行执行有权限的治理操作，不新增技能交接能力。

#### Scenario: 移除拥有已发布技能的成员
- **WHEN** 管理员按现有流程移除一位拥有技能的成员
- **THEN** 技能仍留在原空间，所有者不变，原有版本及可见范围不因移除而改变
- **AND** 其他用户仍按既有可见性和治理状态访问内容

### Requirement: REQ-OWN-02 被移除的当前所有者 SHALL 保留只读访问

> **Superseded:** replaced in full by REQ-DEP-01.

账号正常但已不是目标 TEAM 空间成员的当前技能所有者 SHALL 能通过受控接口查看和下载自己的技能，包括私有内容、团队可见内容、历史版本、草稿及被拒绝版本。读取授权基于当前所有者，不基于历史提交者。原有文件安全、治理和账号限制继续适用，读取例外不得公开私有文件或开放其他所有者的内部内容。

#### Scenario: 查看自己的团队可见及私有技能
- **WHEN** 被移除的当前所有者查看自己的 NAMESPACE_ONLY 或 PRIVATE 技能
- **THEN** 可以查看技能和自己有权读取的历史内容，并通过受控接口下载
- **AND** 不要求为其恢复空间成员身份

#### Scenario: 尝试查看其他人的内部技能
- **WHEN** 同一用户请求其他所有者的内部技能或未发布内容，且无其他现有授权
- **THEN** 系统按既有访问规则拒绝，不因其拥有本空间另一条技能而放行

#### Scenario: 用户只是历史作者
- **WHEN** 用户不是当前技能所有者，仅有历史提交记录
- **THEN** 系统按当前成员身份、可见性及其他原有角色授权读取，不授予所有者只读例外

### Requirement: REQ-OWN-03 非成员所有者 SHALL 不得凭所有者身份写入技能

被移除的当前技能所有者 SHALL NOT 凭所有者身份更新内容、发布或重新发布版本、确认发布、提交或撤回申请、修改可见范围、变更头像、修改技能标签／版本标签、归档／恢复、撤下或删除内容、发起提升或撤销全局发布等技能写操作。管理员原有授权按 REQ-OWN-06 处理。本条不重新定义收藏、评分等个人操作的既有授权。

同一边界 SHALL 覆盖相关 Session、API Token 与客户端入口，不只隐藏页面按钮。Token scope、CSRF 和其他原有校验继续生效，具备 scope 不等于仍具有空间所有者维护权。拒绝请求不得改变技能、申请、版本、文件引用或发布指针。

#### Scenario: 旧页面发起历史版本重新发布
- **WHEN** 用户被移除后，使用旧页面或直接请求重新发布历史版本
- **THEN** 请求被拒绝，不生成新版、不改变已发布指针

#### Scenario: 具有 scope 的 Token 尝试修改
- **WHEN** 被移除的普通所有者使用仍有效且具有相关 scope 的 Token 修改该技能
- **THEN** 请求仍因缺少当前空间成员身份被拒绝

#### Scenario: 修改操作覆盖
- **WHEN** 被移除的普通所有者尝试头像、可见范围、归档、删除、标签或申请写操作
- **THEN** 各入口执行同一成员边界，无部分修改或通过旧旁路生效

### Requirement: REQ-OWN-04 停用和重新加入 SHALL 服从现有账号与成员状态

> **Superseded in part:** regaining maintenance on rejoin applies only while the user is still the owner (REQ-DEP-04, REQ-DEP-02). The removed owner stays without access, not read-only, until they rejoin (REQ-DEP-01).

停用账号 SHALL 不获得所有者读取例外，继续按既有认证规则拒绝身份请求；公开内容按既有匿名访问规则处理。重新启用不自动恢复已移除的空间成员关系。账号正常、重新加入且仍是当前所有者时，系统 SHALL 按既有成员规则恢复维护能力；若已不是当前所有者，不因重新加入自动取得技能。不得新增永久注销或修改现有 Token 撤销／有效期策略。

#### Scenario: 停用账号尝试读取自己的私有技能
- **WHEN** 停用账号使用其 Session 或 Token 请求自己的私有内容
- **THEN** 账号认证规则拒绝请求，不以 owner 匹配放行

#### Scenario: 重新启用但尚未重新加入
- **WHEN** 被移除者的账号重新启用，但仍不是目标空间成员
- **THEN** 当前所有者保持只读，不恢复写权限

#### Scenario: 正常账号重新加入
- **WHEN** 账号正常的用户重新加入目标空间，且仍是技能当前所有者
- **THEN** 按原有状态、扫描和审核规则恢复维护能力，不移动或重建技能

### Requirement: REQ-OWN-05 已提交申请 SHALL 继续既有审核流程

停用或移除前提交的待审核申请 SHALL 保留，不因停用／移除自动通过或撤回。现有审核人继续按原有审核、安全和状态规则处理；受限所有者不能再修改或撤回申请。此规则不授权跳过扫描或其他独立治理条件，也不将异步审核人的合法决策误当成受限所有者的新请求。

#### Scenario: 原所有者被移除后审核
- **WHEN** 原所有者被移除，但此前已提交技能或头像审核申请
- **THEN** 申请不因移除自动消失或获批，仍可由原有有权审核人按现有流程处理
- **AND** 原所有者不能继续编辑或撤回申请

### Requirement: REQ-OWN-06 管理员及其他空间的既有授权 SHALL 保持不变

> **Superseded in part:** "no Maintainer or ownership transfer" is replaced by `skill-ownership-model` and `skill-handover`. Existing admin rights are otherwise unchanged.

本期 SHALL 不新增或收紧空间／平台管理员原有治理和审核权限，不新增成员覆盖开关、Maintainer 或所有权转让。用户另有有效平台管理员授权时，继续按原管理员路径处理；普通所有者不能仅凭 owner 身份绕过成员限制。移除某 TEAM 成员不得导致用户在其他空间的正常权限或公开读取能力一并丢失；GLOBAL 及不可变成员规则保持现状。

#### Scenario: 原有管理员治理
- **WHEN** 具备现有有效权限的管理员执行治理或审核
- **THEN** 按原权限和审核规则处理，不因本轮普通所有者只读限制而被整体禁止

#### Scenario: 用户仍在另一个空间
- **WHEN** 用户被空间 A 移除，但仍有空间 B 的正常成员与技能所有者身份
- **THEN** 空间 A 的只读边界不影响其维护空间 B 的技能

### Requirement: REQ-OWN-07 管理页面 SHALL 明确只读状态

> **Superseded:** the read-only message is replaced by REQ-DEP-06.

我的技能与详情等管理入口 SHALL 明确提示当前所有者“已不在该空间，只能查看和下载”，保留查看与下载入口，并依据服务端权限隐藏或禁用相关写动作。旧页面或缓存不得成为绕过服务端校验的依据。页面不新增自助加入、交接或管理员代传承诺，不把文档讨论记录展示成产品功能。

#### Scenario: 被移除者重新打开我的技能
- **WHEN** 被移除的当前所有者打开自己的技能管理页面
- **THEN** 能找到并读取自己的技能，看到只读原因，没有可用的维护入口

#### Scenario: 页面打开后成员被移除
- **WHEN** 用户页面仍显示旧权限，但服务端已完成成员移除
- **THEN** 后续写请求被拒绝，页面更新权限和提示，不假报修改成功
