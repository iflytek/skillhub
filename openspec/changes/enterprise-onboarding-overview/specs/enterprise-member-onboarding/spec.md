# 企业员工入职与权限追溯

## Purpose

组织管理员在员工上下文中处理目录成员的首登登记，核对调组和离职对 Namespace 访问的影响，并使用已验证的 OIDC 流程完成企业接入准备。

## ADDED Requirements

### Requirement: Authorized operators can manage a directory employee in one place

系统 SHALL 在组织范围内提供可定位到目录成员的工作台，分别展示来源和成员状态、企业账号关联及首登登记。入口和数据 SHALL 遵循查看者的现有组织角色、来源权限及字段可见范围。原有组织全员名单 SHALL 继续按其现有权限开放。

#### Scenario: An identity administrator opens a directory employee

- **WHEN** 本组织身份管理员从企业接入总览定位到一个目录成员
- **THEN** 工作台展示该成员的目录状态、账号关联和有权管理的首登登记。暂无关联、待首登、已关联以及暂停状态可区分

#### Scenario: A viewer follows an employee deep link outside their scope

- **WHEN** 查看者访问其他组织的成员地址，或无权查看该员工的某一业务区块
- **THEN** 系统分别拒绝组织越权或省略受限区块，响应无对应个人或授权数据

### Requirement: Employee first-login operations follow existing identity authority

系统 SHALL 在员工上下文提供有权执行的首登登记与撤销，并继续按活动连接 revision 校验登记。操作完成后 SHALL 刷新该员工和总览。目录生命周期 SHALL 按来源权威解释，展示当前可用入口。

#### Scenario: A registration is withdrawn after directory provisioning closes

- **WHEN** 目录供给关闭，员工仍有待用登记，且管理员具备撤销权限
- **THEN** 员工页显示现有登记及撤销入口。撤销完成后，员工页和总览同时反映结果

#### Scenario: A linked employee is suspended and resumed

- **WHEN** 上游暂停已绑定员工，随后恢复该员工
- **THEN** 工作台反映两次生命周期变化。员工恢复后在有效连接上以原平台账号和成员记录登录

### Requirement: Operators can trace employee access back to visible grants and mappings

系统 SHALL 对获准查看的员工与 Namespace 展示目录群组、映射、已应用授权及可见的独立手工来源。最新目录事实、待应用影响和已生效授权 SHALL 分别展示。执行变化 SHALL 使用现有映射预览、显式确认与审计。

#### Scenario: Directory revocation preserves independent grants

- **WHEN** 管理员查看员工移组的影响并应用相应映射，员工同时拥有独立手工授权
- **THEN** 工作台显示目录来源已撤回并保留独立授权。使用相同员工会话验证对应私有 Skill 的目录访问消失，独立访问保留

#### Scenario: Projection is stale or grant evidence is unavailable

- **WHEN** 映射预览已过期，或权限来源读取失败
- **THEN** 过期预览要求重新生成，读取失败的区块显示可重试状态。两种情形都不改变现有授权

### Requirement: Supported providers complete a repeatable enterprise onboarding acceptance

系统 SHALL 支持在隔离验收中用 Keycloak 和 Casdoor 分别完成标准 OIDC 企业登录，沿用现有身份关联、成员权限及会话规则。交付 SHALL 提供可复验的企业灰度操作、观察和回退步骤。

#### Scenario: The same onboarding workflow is exercised with two OIDC providers

- **WHEN** 使用各自已配置的客户端和 SCIM 提供的测试成员在 Keycloak 与 Casdoor 上完成首登、重复登录及连接暂停
- **THEN** 两套环境均用正确的发行方和 subject 关联原成员，重复登录使用原账号，连接暂停后拒绝企业登录
