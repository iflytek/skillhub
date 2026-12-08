# 组织 LDAP 登录规范

## Purpose

为使用 OpenLDAP 或 Active Directory 的企业提供组织级目录登录。协议校验确认目录身份，SkillHub 依据企业成员、连接和既有绑定授予或撤销企业会话。

## ADDED Requirements

### Requirement: Organizations manage scoped LDAP login connections

系统 SHALL 支持组织 LDAP 登录连接及其配置版本。具备组织连接管理权限的操作者才能维护、探测和切换版本。默认关闭 LDAP，启用后仅向员工公开其组织当前可用的连接及必要显示信息。

#### Scenario: Activate an approved directory revision

- **WHEN** 管理员对本组织的已核准目录地址配置 LDAP 类型、搜索范围和只读服务账号，探测通过后激活对应版本
- **THEN** 员工可在该组织登录入口选择此连接。另一组织、无权操作者和匿名发现响应无法获得私密端点、服务账号密码或配置版本内部信息。

#### Scenario: An unapproved destination or invalid revision is submitted

- **WHEN** 操作者探测未核准地址、不可信服务或无效配置，或者尝试激活未通过探测的修订
- **THEN** 系统拒绝该操作并保留原活动版本。未核准地址不接收凭证，诊断和审计不泄露凭证。

#### Scenario: LDAP is off or an organization has no usable LDAP connection

- **WHEN** LDAP 开关关闭、组织未获准接入、连接未激活或已暂停
- **THEN** 系统不展示该 LDAP 登录方式，直接提交该连接的认证或绑定请求亦被拒绝。可用的本地、公共 OAuth 和 OIDC 登录仍能继续。

### Requirement: Credentials are verified against one selected directory over trusted TLS

系统 SHALL 将用户凭证只送至服务器解析出的所选连接。在验证成功的 LDAPS 或 StartTLS 通道内，以只读服务账号搜索唯一条目，再校验该条目的用户凭证。系统 SHALL 限制搜索和网络操作，且不持久化用户密码。

#### Scenario: Exactly one eligible directory entry verifies

- **WHEN** 员工为已启用的连接输入正确凭证，目录返回唯一条目且 bind 成功
- **THEN** 系统使用该条目所属连接和目录标识进行后续关联。登录名与显示资料只承担查找和展示用途。

#### Scenario: User authentication is denied

- **WHEN** 无匹配条目、搜索结果不唯一、密码为空或错误，或者目录拒绝禁用、锁定或过期账号的 bind
- **THEN** 系统拒绝认证，不创建会话或绑定，也不向员工区分账号是否存在。其他组织连接和本地密码验证不接收这次目录密码。

#### Scenario: The directory cannot be trusted or reached

- **WHEN** TLS 升级失败、证书不可信、主机名不匹配、目录超时或不可用
- **THEN** 系统返回安全的连接不可用结果，不降级传输，不建立会话或绑定。请求、审计和诊断记录不包含用户密码、服务账号密码或原始目录错误。

### Requirement: Administrators pre-authorize specific LDAP identities

系统 SHALL 允许本组织身份管理员在所选活动连接上按完整目录登录名查询唯一用户并确认首登登记。登记保存服务器取得的不可变标识与连接作用域。登记可使用未绑定的待首登成员，或为尚无平台账号的员工逐人创建待首登成员。

#### Scenario: Administrator confirms a unique directory user

- **WHEN** 本组织身份管理员选定活动 LDAP 连接并确认查询出的唯一员工，成员、目录条目和连接修订仍然有效
- **THEN** 系统复用待首登成员或为 LDAP-only 员工创建一个待首登成员，登记精确身份并留下审计。此时尚无新平台账号、有效登录绑定或企业会话。

#### Scenario: The registration cannot be safely completed

- **WHEN** 操作者无权，目录查询为空或多条，成员或身份已有冲突登记，查询记录过期或重放，或者组织、连接版本或目录对象已经变化
- **THEN** 系统拒绝创建新登记或新成员。管理员可撤销尚未消费的登记。撤销先于首登提交时，该登记无法被认领。

### Requirement: Enterprise sign-in follows the durable directory identity

系统 SHALL 将 OpenLDAP `entryUUID` 或 AD `objectGUID` 与组织、连接及目录身份域一起用于关联。有效绑定和精确预授权承担准入。仅凭登录名、DN、邮箱、显示名或同一标识出现在另一个连接，不得认领现有账号或获得组织成员资格。

#### Scenario: Pre-authorized employee signs in and changes their directory login name

- **WHEN** 员工通过对应连接对精确预授权的目录身份首登，之后改登录名或移动 DN，目录对象的标识未变
- **THEN** 首登为无平台账号的员工创建平台账号、认领该成员并消费预授权。后续登录使用同一平台用户、成员和有效绑定。并发首登不产生重复账号、成员或绑定。

#### Scenario: Stable subject evidence is absent or conflicts

- **WHEN** 标识缺失、多值或格式错误，已存在的绑定失效或属于另一成员，或者只有用户名或邮箱匹配
- **THEN** 系统拒绝自动关联及登录。另一个组织或连接中同值的标识保持独立，已有账号与角色不发生变更。

#### Scenario: A new employee registration encounters an existing platform account

- **WHEN** 员工认领待首登记录时，目录返回的邮箱匹配已存在的平台账号，且没有该账号的有效 LDAP 绑定
- **THEN** 系统拒绝创建替代账号或接管既有账号。员工从原有入口登录，并在具备有效组织成员资格后完成本人绑定。拒绝结果不披露冲突账号资料。

#### Scenario: A draft attempts to replace the directory identity domain

- **WHEN** 已建立身份关联的连接被配置到另一套目录，或尝试改变目录类型与标识语义
- **THEN** 系统拒绝将变更作为普通版本激活。证书或同一目录的服务地址轮换符合原身份域和连接策略时保留已有绑定。

### Requirement: An eligible member can explicitly link their LDAP identity

系统 SHALL 在组织自助绑定启用时，让当前成员在同一短期操作内重新验证现有 SkillHub 账号的本地密码、验证所选目录身份，再确认关联。系统 SHALL 以当前认证会话确定绑定目标，写入前重新校验组织、成员、连接版本及身份归属。

#### Scenario: Eligible employee confirms their own binding

- **WHEN** 员工重新验证既有平台账号、成功验证所选 LDAP 账号并明确确认，期间连接和成员资格保持有效
- **THEN** 系统将目录身份关联至当前账号，保留原会话。该员工之后可用此连接登录。再次验证同一关联不会创建第二份绑定。

#### Scenario: Employee has no usable platform password

- **WHEN** 员工持有已有平台会话但没有可重新验证的本地密码
- **THEN** 本次 LDAP 自助绑定不可用，原有登录和成员资格仍可按其现有规则使用。

#### Scenario: Confirmation is stale, unrelated or conflicts

- **WHEN** 操作被取消、跨会话使用、过期或重放，两侧凭证之一无效，权限发生变化，或者该身份已被其他账号占用
- **THEN** 系统不写入新绑定，不替换原绑定、成员角色或 Namespace 授权。并发竞争最多有一个账号建立归属。

### Requirement: Changes in SkillHub enterprise authority invalidate LDAP access

系统 SHALL 在建立 LDAP 企业会话前重检当前权限，并在企业资源访问中按已有会话来源机制执行撤销。普通平台会话、公共登录和 OIDC 的既有授权边界保持兼容。

#### Scenario: Organization, member or connection authority changes

- **WHEN** 管理员暂停组织、成员或 LDAP 连接，或者撤销目录身份关联
- **THEN** 受影响的登录与绑定不能完成，受影响的 LDAP 企业会话无法继续访问相应企业资源。其他组织的有效会话保持独立。

#### Scenario: The directory disables an account externally

- **WHEN** LDAP 或 AD 在外部禁用员工，且 SkillHub 还未接到成员或绑定状态变更
- **THEN** 下一次凭证校验拒绝认证。对现存企业会话要求即时撤权时，由 SkillHub 的成员、连接或绑定停用触发。

#### Scenario: Organization has a default team membership policy

- **WHEN** 组织启用了 #955 的组织默认入会，员工完成 LDAP 首登或绑定
- **THEN** LDAP 身份关联不成为该组织默认团队授权的资格来源。已有组织规则与显式团队授权保持有效。

#### Scenario: A deployment rolls back LDAP availability

- **WHEN** 运维关闭 LDAP 或暂停受影响连接，并在同一目录身份域内恢复可用配置
- **THEN** 关闭期间停止相关登录、绑定与企业访问，恢复后仍能按原身份关联校验。OIDC 连接的配置、发现与登录保持原有行为。
