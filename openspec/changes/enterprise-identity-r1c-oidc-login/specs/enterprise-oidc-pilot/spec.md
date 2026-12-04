## ADDED Requirements

### Requirement: Organization employees can start an explicit OIDC sign-in

系统 SHALL 允许员工使用明确的组织标识查找已启用的 OIDC 登录方式，并由服务器生成不透明连接句柄。只在组织为有效试点、数据面开关开启、身份核心与有效连接均满足条件时展示并执行登录。

#### Scenario: Organization and connection are ready

- **WHEN** 员工从组织登录入口选择已启用的 OIDC 连接
- **THEN** 系统绑定该组织和生效版本，安全跳转企业身份源，认证成功后进入账号确认，确认成功后返回原站内目标或首页

#### Scenario: Organization sign-in is unavailable

- **WHEN** 开关关闭、组织不在试点名单、标识未知或连接不可用
- **THEN** 系统不给出该组织的登录连接或内部信息，公共登录保持可用

#### Scenario: Recovery after an unavailable sign-in

- **WHEN** 组织登录跳转或回调未能完成并返回 SkillHub 登录页
- **THEN** 登录页给出通用重试提示。组织登录已启用时，直接显示组织登录表单。用户仍可切换到其他已启用的登录方式。

### Requirement: The authorization transaction is used once by the initiating browser

系统 SHALL 使用固定回调 origin、state、nonce、PKCE 和短期浏览器绑定校验回调，在通过事务绑定检查后原子消费事务。OIDC adapter SHALL 完成规定的授权码交换、出站安全和身份令牌校验。

#### Scenario: The callback arrives with a valid transaction

- **WHEN** 同一浏览器携带匹配的一次性事务，且交换的令牌来自绑定的 OIDC 连接并通过验证
- **THEN** 系统保存同一组织与连接的可信身份事实，进入账号确认

#### Scenario: The callback cannot be accepted

- **WHEN** 浏览器绑定或协议验证失败、事务过期或重放，或者连接已失效
- **THEN** 系统拒绝登录，不建立会话或建立身份关联，且不在日志中记录凭证和敏感参数

### Requirement: The pilot uses known subjects and current organization authority

系统 SHALL 基于同一组织、连接、issuer 和不可变 subject 的有效绑定或预授权记录决定企业身份；在 Session 提交前及后续企业资源访问重新检查相关授权状态。

#### Scenario: An identity administrator pre-authorizes a directory member

- **WHEN** 本组织身份管理员选择未绑定的有效 SCIM 预配成员及启用的 OIDC 连接，登记身份源为该客户端签发的精确 subject
- **THEN** 系统按所选连接的有效 issuer 保存预授权，审计操作且不回显原始 subject。该员工确认首登后激活同一成员记录，现有目录群组关系可参与 Namespace 授权预览与应用。

登记请求 SHALL 绑定管理员核对发行方和客户端时选中的活动连接版本。提交时活动版本发生变化，服务端 SHALL 拒绝写入并要求重新核对。

#### Scenario: An unused registration is withdrawn

- **WHEN** 身份管理员在员工完成首次登录前撤销登记
- **THEN** 该登记失效并留下审计记录。使用已失效登记的身份不能据此完成首登，撤销操作也不能解除已建立的账号绑定。

成员暂停或移除、目录供给关闭后，仍具该组织身份管理权限的管理员 SHALL 能查阅并撤销该组织尚未使用的目录首登登记。关闭新登记入口时，只展示可撤销的登记。

#### Scenario: Pre-authorized employee signs in repeatedly

- **WHEN** 员工使用符合预授权坐标的企业账号首登，随后再次登录
- **THEN** 系统收敛到同一个 Platform Account、Membership 和 External Identity，不重复授权

SCIM 暂停后恢复已绑定成员时，企业登录 SHALL 复用原账号和成员，原有组织和账号限制仍然适用。未绑定成员恢复后仍需首登关联。

#### Scenario: The verified identity is unknown or its authorization changes

- **WHEN** 没有有效绑定或明确预授权，或管理员暂停组织、成员或连接
- **THEN** 系统拒绝新增企业会话或后续企业资源访问，不按邮箱关联、不创建替代成员

### Requirement: Organization OIDC sign-in requires account confirmation

系统 SHALL 在 OIDC 认证通过后、写入账号关联和建立 SkillHub 会话前展示组织及可用的账号显示名。待确认记录 SHALL 短期有效、绑定发起浏览器，每次只能执行一个动作。页面及接口不得回显授权码、token 或原始 subject。

#### Scenario: Employee continues with the displayed account

- **WHEN** 同一浏览器的员工确认继续登录
- **THEN** 系统重新校验组织、连接及成员授权，按已验证身份完成会话并回到可信站内目标。

#### Scenario: Employee cancels or chooses another account

- **WHEN** 员工取消确认或选择换个账号
- **THEN** 当前待确认记录作废，不创建身份绑定、不消耗首登预授权且不建立会话。换账号发起保持组织、连接及站内回跳的新认证并请求身份源重新认证。

#### Scenario: The confirmation can no longer be completed

- **WHEN** 记录过期、被重放、来自其他浏览器或确认前的连接／授权条件失效
- **THEN** 系统拒绝登录，不创建会话，并能重新发起组织登录。


### Requirement: Active organization members can link their own account

系统 SHALL 在默认关闭的组织 OIDC 自助绑定入口内，要求员工持有有效的 SkillHub 浏览器会话、当前组织有效成员资格，并在同一短期事务内重新验证自己的既有本地密码和组织连接上的外部身份。系统 SHALL 通过确认页收集明确同意后写入绑定。

#### Scenario: The member has no eligible self-link connection

- **WHEN** the self-link rollout is disabled or the current member has no usable local password or active organization OIDC connection
- **THEN** the organization list omits the self-link action. Existing organization sign-in continues to follow its own rollout.

#### Scenario: The member returns after binding

- **WHEN** a member views the organization list with a persisted active OIDC binding
- **THEN** the organization shows a linked status after navigation and reload. The action for binding another account is shown only if another eligible connection is available, and already-linked connections are omitted from its choices.

#### Scenario: Employee confirms a valid first link

- **WHEN** 同一员工完成两项认证并从发起会话确认，且组织、成员、连接和生效版本保持有效
- **THEN** 系统将该外部身份绑定到发起员工的现有平台账号，保留原会话，重复同一绑定不会产生第二条记录，后续组织登录可使用该绑定。

#### Scenario: Wrong proof, invalid authority or conflicting identity

- **WHEN** 绑定未开启、请求来自其他会话、账号或成员已不可用、连接版本变更、证明过期或重放，或者外部身份已有冲突归属
- **THEN** 系统拒绝绑定，保持既有账号、绑定、角色及 Namespace 权限。

#### Scenario: Employee cancels or wants to use a different provider account

- **WHEN** 员工选择取消或换个企业账号
- **THEN** 系统作废本轮绑定，保留当前平台会话。换账号回到组织页发起新的绑定，重新完成两项认证。
