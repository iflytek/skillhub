# 组织 CAS 登录规范

## Purpose

为使用 Apereo CAS 或 Casdoor CAS 的企业提供组织级浏览器单点登录。SkillHub 验证绑定到指定 Service 的 CAS 票据，再依据组织成员资格、精确首登预授权或已有身份绑定决定是否建立企业会话。

## ADDED Requirements

### Requirement: Organizations govern CAS login connections

系统 SHALL 支持组织级 CAS 登录连接、不可变配置修订与探测结果。授权管理员才能为本组织配置、探测、激活、暂停和恢复。CAS 默认关闭，部署方 SHALL 限定可用组织和受信 CAS Server。

#### Scenario: Activate an approved CAS connection

- **WHEN** 管理员为本组织设置经核准的 CAS Server、协议版本、已登记的 Service 回调与稳定标识规则，对该修订探测通过后激活
- **THEN** 员工在该组织登录页看见可用的 CAS 选项。匿名发现只公开必要的显示信息和 SkillHub 入口。其他组织的管理员无法读取或管理这一连接。

#### Scenario: Register the callback under a public web subpath

- **WHEN** 部署在公开 HTTPS 地址的 Web 子路径下，管理员查看连接用于上游注册的回调
- **THEN** 系统显示包含该子路径的回调。CAS 将员工带回该路径，服务器使用同一个对外 Service URL 校验票据。正常流转和取消均保留站内子路径。

#### Scenario: Reject invalid or unapproved connection changes

- **WHEN** 操作者无权，或提交未批准的目标、无效回调、未通过探测的修订或改写身份域的普通修订
- **THEN** 系统拒绝该操作并保留原生效修订。未核准目标不接收请求，诊断不披露票据或原始上游响应。

#### Scenario: Connection is disabled or unavailable

- **WHEN** 协议关闭、组织不在启用范围、连接尚未激活或已暂停
- **THEN** 该连接不出现在可用登录和绑定选项中。直接使用旧入口、旧回调或旧确认请求时拒绝完成认证。其他可用登录方式继续工作。

### Requirement: CAS callbacks complete a single browser transaction

系统 SHALL 将每次请求绑定到发起浏览器、组织、连接、配置修订、用途及精确 Service URL。只有匹配且未过期的回调可以原子获取一次票据校验机会。返回位置 SHALL 限于安全的站内路径。

#### Scenario: Valid browser callback returns to the intended page

- **WHEN** 同一浏览器发起 CAS 登录并带有效事务及票据返回，用户完成 SkillHub 确认时组织和连接仍然有效
- **THEN** 系统仅向该修订的 CAS Server 校验票据，复用发起跳转时完全相同的 Service URL，再根据企业身份准入决定是否建立会话。登录完成后转往原站内页面或默认页，地址不保留票据和事务参数。

#### Scenario: Invalid, unrelated or replayed callback

- **WHEN** 事务或票据缺失、重复传参、过期、取消或重放，浏览器、连接或用途不匹配，连接修订已改变，或事务存储不可用
- **THEN** 系统拒绝请求，不建立会话或写入关联。对同一事务的并发回调至多发起一次票据校验。一个标签页的失败回调不得完成另一个标签页或另一个组织发起的操作。

#### Scenario: Confirm sign-in without silently switching an existing account

- **WHEN** 浏览器仍有有效 SkillHub 会话，员工从另一个标签页完成 CAS 校验但没有确认，或确认请求来自站外
- **THEN** 系统保留原会话。只有同一浏览器显式确认且通过请求防伪检查后才进入企业会话提交。

#### Scenario: Untrusted return destination

- **WHEN** 发起请求包含站外或非法返回地址，或者以请求头、回调参数要求替换受信 Service URL
- **THEN** 系统使用站内默认地址和配置的 Service URL，且不会重定向到请求指定的站外目的地。

### Requirement: Verify standard CAS service tickets with bounded trusted transport

系统 SHALL 走受信 TLS 连接，根据配置使用 CAS 2.0 `/serviceValidate` XML 或 CAS 3.0 `/p3/serviceValidate` JSON，并接受 CAS 3.0 同次响应的合规 XML。只接受 Service Ticket。验证 SHALL 有时限和大小上限，且不跟随重定向或重试已提交票据。

#### Scenario: Accept supported success responses

- **WHEN** 对应验证端点从受信 CAS Server 返回唯一的合法成功分支及有效标识，格式为 CAS 2.0 XML、CAS 3.0 JSON 或 CAS 3.0 XML
- **THEN** 系统采纳该次校验的身份事实，每次提交只发生一次校验请求。

#### Scenario: Direct Casdoor authentication includes an unsolicited proxy IOU

- **WHEN** 受信 Casdoor 返回合法的普通 Service Ticket 成功结果，且额外附带代理授权票据的 IOU 字段
- **THEN** 系统按普通 CAS 登录流程处理，忽略该字段，不存储它、不向上游交换代理票据，也不执行代理回调。

#### Scenario: Reject invalid ticket or protocol response

- **WHEN** 票据无效、重复使用、Service 不匹配、票据属于代理链路，或上游返回失败、矛盾分支、非法 XML/JSON、超大响应、重定向、TLS 错误或超时
- **THEN** 系统拒绝认证且不重试票据，不降级传输，不建立会话、账号或绑定。用户看到本地化结果，可重新发起登录。

#### Scenario: Probe does not authenticate a user

- **WHEN** 管理员探测一个已核准的修订
- **THEN** 系统检查指定协议端点的可信可达性和预期 CAS 响应结构。探测不需要员工凭证、真实票据或会话。端点能通过探测时，界面仍保留独立的真实登录验证步骤。

### Requirement: CAS identities use stable subjects and explicit admission

系统 SHALL 以组织、连接、已确认的 CAS 身份域和精确 subject 定位身份。只允许有效绑定或待消费的精确预授权。subject 来自已确认不可变且不复用的 principal 或配置的不可变属性。普通 CAS 邮箱只属于上游断言。

#### Scenario: Register an exact subject for a pending member

- **WHEN** 本组织身份管理员从企业身份源的受信记录取得稳定 subject，选择对应的活动 CAS 连接并明确确认
- **THEN** 系统将精确值登记至未绑定平台账号的待首登成员，或为尚无平台账号的员工逐人创建一个待首登成员及预授权。登记留审计，可在首登前撤销。登记不创建平台账号、绑定或会话。

#### Scenario: First and repeat login use the same identity

- **WHEN** 员工确认首登时持有与待首登成员精确匹配的有效 CAS 身份，随后以同一 subject 重复登录
- **THEN** 首登原子认领成员、消费预授权并建立所需账号及关联。重复登录解析到同一平台账号与成员。并发认领不会产生重复数据。若使用稳定属性，principal 或显示资料变化不影响关联。

#### Scenario: Reject unmatched, stale or conflicting identities

- **WHEN** subject 缺失、为空、多值或与预授权不匹配，成员或绑定无效，预授权已撤销，或 CAS 邮箱指向已有平台账号且无该账号的有效 CAS 绑定
- **THEN** 拒绝新增关联及登录，不泄露冲突账号资料。匹配邮箱后仍须通过原登录方式和本人绑定流程。其他组织、连接或身份域中的同值 subject 不产生关联或授权。

### Requirement: Members can explicitly link CAS to their existing account

系统 SHALL 在组织允许自助绑定时，以当前认证会话和本地密码重新验证来证明员工持有的平台账号，并要求员工验证所选 CAS 身份后确认关联。提交时 SHALL 重查组织、成员、连接修订、绑定资格及作用域。

#### Scenario: Existing member confirms a CAS identity for their account

- **WHEN** 有效成员重新验证当前平台账号、在同一浏览器完成所选 CAS 连接的身份校验，并明确确认展示的 CAS 身份
- **THEN** 该身份绑定到当前账号与成员，保留原会话。重复确认同一关联不创建重复绑定。之后能用对应 CAS 连接登录。

#### Scenario: Binding proof fails or is stale

- **WHEN** 成员无法重验本地密码，回调或确认来自另一会话，CAS 校验失败，确认过期、取消、重放，或组织、连接、成员或账号已失效，或该 subject 属于其他账号
- **THEN** 不建立或替换绑定，也不改变成员角色和 Namespace 权限。仍有效的原平台会话保留。

### Requirement: CAS enterprise sessions obey SkillHub authorization and revocation

系统 SHALL 按统一身份会话契约记录来源和授权版本。连接、组织、成员、账号或绑定失效后，受影响的 CAS 会话在下一次受保护访问时失去访问资格。CAS 认证 SHALL 遵守已有组织角色和 Namespace 授权规则。

#### Scenario: Revoke enterprise access or restore a trusted connection

- **WHEN** 管理员暂停连接、关闭 CAS 数据面、将组织移出启用范围，或撤销成员、账号或绑定资格
- **THEN** 拒绝新的登录、绑定和不再具备资格的企业访问，其他连接与公共会话按各自规则处理。恢复连接后员工可以重新登录，已撤销的会话不可复活。

#### Scenario: Suspension is enforced even if no request arrives before recovery

- **WHEN** 管理员暂停 CAS 连接后恢复同一配置修订，期间员工没有访问受保护资源
- **THEN** 暂停前发出的 CAS 会话及未完成的回调或确认仍失效。员工重新发起登录后才可以获得新会话。

#### Scenario: Leave SkillHub while the upstream CAS session still exists

- **WHEN** 员工从 SkillHub 退出
- **THEN** 本地会话失效。上游 CAS 会话可以继续存在，页面和运维文档说明再次进入 CAS 流程可能重用上游会话。

### Requirement: CAS operations provide safe diagnostics and preserve existing integrations

系统 SHALL 记录符合既有审计契约的连接变更、预授权、身份关联与撤销事件。浏览器和服务侧输出 SHALL 避免传播 Service Ticket、事务标识、原始上游响应和身份属性。CAS SHALL 兼容已有登录、目录供给和授权集成。

#### Scenario: Observe outcomes without exposing authentication material

- **WHEN** 员工登录成功、收到协议拒绝或遇到 CAS 故障，或管理员变更连接及准入配置
- **THEN** 可关联的诊断使用受控原因分类和请求标识。页面后续跳转、应用日志、镜像访问日志及受控代理日志不泄露票据或事务标识。拒绝结果不包含上游错误正文或完整身份属性。

#### Scenario: Upgrade from a deployment with existing login methods

- **WHEN** 部署从只含现有 OIDC 和 LDAP 配置的版本升级，或之后停用 CAS
- **THEN** 原连接版本、启用状态和身份关联保持可用。公共登录、CLI、API Token、SCIM 用户和组以及现有 Namespace 权限保留原行为。只有 CAS 登录或绑定时不会获得 OIDC 默认团队入会资格。
