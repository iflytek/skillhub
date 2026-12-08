## ADDED Requirements

### Requirement: Organization overview shows current readiness across supported sign-in protocols

系统 SHALL 在现有组织接入总览中，按现有权限展示 OIDC、LDAP/AD、CAS 的登录连接、活动修订、探测结果和当前可发现状态。系统 SHALL 分别展示当前修订已观察到的成功登录和连接级历史，且以已成功建立的企业会话为依据。

#### Scenario: An organization uses only LDAP or only CAS

- **WHEN** 有权查看的管理员打开只配置 LDAP/AD 或 CAS 的组织总览
- **THEN** 总览显示该连接及对应协议、状态和探测结果，并能打开原连接管理区块

#### Scenario: The active revision passes a probe before any employee signs in

- **WHEN** 管理员激活已通过探测的修订，该修订还没有成功企业会话记录
- **THEN** 页面分别显示探测通过和等待员工试登。目录同步进度、旧修订的员工会话和账号自助关联均不改变当前修订试登状态

#### Scenario: An employee signs in and the login revision changes

- **WHEN** 一名已获准的员工完成登录，随后管理员启用另一条修订或暂停连接
- **THEN** 当前修订只显示与自身对应的成功会话。仍可展示连接级历史，暂停时显示当前不可登录。旧的无修订记录只用于连接级历史

#### Scenario: A read-only viewer or an unauthorized viewer opens the overview

- **WHEN** 只读成员或无权用户请求总览
- **THEN** 只读成员仅见其授权的摘要和导航。无权访问组织或区块的用户得不到对应数据或操作。单个区块读取失败时保留其余可用信息

### Requirement: Administrators can hand off a stable organization sign-in entry

系统 SHALL 为有连接管理权限且存在可发现连接的组织提供员工入口和复制动作。组织链接只定位组织。员工打开链接时 SHALL 基于当时的部署状态、组织和连接配置发现可用的登录方式，并使用现有的认证与准入流程。

#### Scenario: An administrator tries and shares the employee entry

- **WHEN** 管理员从总览打开员工入口或复制链接，员工在独立浏览器会话打开链接
- **THEN** 员工直接看到已定位的组织和可用方式，可显式启动已选方式。链接不含密钥、尝试 ID、登录票据或预授权信息

#### Scenario: A connection is paused after a link is shared

- **WHEN** 员工打开曾分享的链接，但该组织连接已暂停、关闭或不再允许访问
- **THEN** 页面依据当前状态展示可用替代入口或通用不可用指引，无旧回调或旧连接可以由分享链接恢复

#### Scenario: An employee has an existing platform session

- **WHEN** 已登录的用户打开组织入口
- **THEN** 页面明确当前会话与继续使用或退出后切换的选择，员工须显式操作才会切换身份

### Requirement: Employees can resume sign-in and return to the resource safely

系统 SHALL 在企业登录及失败恢复中保留已验证的组织提示和安全站内目的地。系统 SHALL 将旧尝试与新的重试分离，沿用协议、组织和资源的身份及授权检查。

#### Scenario: An employee starts at a private skill

- **WHEN** 员工从需要登录的 Skill 页面开始企业登录，随后通过协议认证和所需确认
- **THEN** 回到发起的站内页面，资源 API 重新检查权限。站点部署在 Web 子路径时落在该子路径下，且路径前缀只应用一次

#### Scenario: An employee cancels or cannot finish account confirmation

- **WHEN** 登录被取消、确认过期或无法完成，且浏览器仍持有可验证的恢复上下文
- **THEN** 提供重新开始或换账号等当前协议适用的动作，保留原组织与目的地。任何新操作均启动新的尝试，旧尝试无法继续消费

#### Scenario: Sign-in context is missing or cannot be trusted

- **WHEN** 登录恢复上下文缺失、无效，或目的地超出安全站内范围
- **THEN** 员工可从普通组织登录入口重新开始或返回默认站内页面。错误提示不泄露成员存在、组织受限配置、凭证或上游内部错误

### Requirement: Employees understand resource access and operators can explain it

系统 SHALL 在员工无法打开私有 Skill 时给出符合登录状态的下一步。系统 SHALL 沿用现有员工工作台、目录授权和 Namespace 有效角色解释访问状态。

#### Scenario: Sign-in succeeds but the employee has no effective grant

- **WHEN** 目录预配员工成功登录，目标 Namespace 授权尚未生效或员工已被移出映射群组
- **THEN** 该资源仍受权限保护。已登录员工获得访问被拒绝及联系管理员的指引，未知范围使用通用指引。有权管理员可从员工详情定位待应用或已移除的授权来源

#### Scenario: A provisioned employee changes groups and then leaves

- **WHEN** 管理员应用同一员工的调组映射，随后目录停用员工
- **THEN** 原目录授予的权限按既有映射规则回收，新目录授权按策略生效。停用后旧企业会话失效，员工无法建立新的企业会话。独立授权和资源归属按原有规则处理
