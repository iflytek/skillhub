## Purpose

让组织通过 DNS TXT 证明企业域名归属，并决定员工是否能用企业邮箱找到该组织的登录入口。域名归属用于组织发现，员工身份与资源访问仍由现有企业登录和授权流程验证。

## ADDED Requirements

### Requirement: Administrators manage domain claims within their organization

系统 SHALL 在组织接入总览提供「企业域名」，仅向拥有当前组织 `MANAGE_DOMAINS` 权限的操作者开放列表与变更。列表 SHALL 展示规范化域名、归属状态、邮箱发现状态和可执行操作。

#### Scenario: Identity administrator adds a domain

- **WHEN** 有权限的管理员为有效组织提交一个有效域名
- **THEN** 组织获得 `PENDING` 记录，并看到 DNS 记录名、TXT 值、挑战到期时间和验证操作。TXT 值仅在签发或换发响应中返回。

#### Scenario: Tenant or action permission is missing

- **WHEN** 普通成员、仅有平台管理角色的用户，或另一组织的管理员尝试读取或操作该组织的域名
- **THEN** 系统拒绝操作，不透露目标域名记录或挑战，也不为被拒绝的验证请求查询 DNS。

#### Scenario: Domain is invalid or normalizes to an existing claim

- **WHEN** 管理员提交 IP、通配符、单标签、非法名称，或用等价大小写、国际化表示重复添加已存在的域名
- **THEN** 无效名称返回字段错误。等价名称使用同一规范化记录，重复添加不隐式换发挑战或改变已验证状态。

#### Scenario: Historical claim cannot receive a new TXT challenge

- **WHEN** 旧版待验证或已停用记录的存储值不符合当前邮箱域名规则，或加上验证前缀后超过 DNS 记录名长度上限
- **THEN** 管理页面说明无法为该名称签发新挑战，不提供换发或重新申请操作。管理员仍可停用待验证记录，或另行添加符合条件的完整域名。

### Requirement: Current DNS proof establishes unique domain ownership

系统 SHALL 由服务端查询指定 DNS TXT 记录，只接受当前未过期挑战的完整值。签发、验证、换发和停用 SHALL 使用现有租户边界与数据库唯一归属规则。

#### Scenario: Administrator verifies the current TXT challenge

- **WHEN** 组织有效、挑战仍有效，且指定记录包含完全匹配的 TXT 值
- **THEN** 该组织的记录变为 `VERIFIED`，验证时间可见。邮箱发现仍关闭，重复验证返回当前状态。

#### Scenario: Administrator returns after handing DNS instructions to a colleague

- **WHEN** 同事已按上次签发的记录配置 DNS，管理员重新打开有效的待验证记录
- **THEN** 可直接检查 DNS；未换发的原验证值仍有效。只有显式换发才使该值失效，页面在确认前说明影响。

#### Scenario: DNS proof is missing, wrong or temporarily unreachable

- **WHEN** TXT 尚未传播、值不匹配、只出现旧挑战，或解析超时与暂时失败
- **THEN** 保持 `PENDING` 并返回可重试反馈。DNS 无法联系与未找到匹配记录有不同的管理员提示。

#### Scenario: Administrator exceeds the DNS verification budget

- **WHEN** 同一管理员在限流窗口内发起的 DNS 验证请求超出配额，默认每 60 秒 10 次
- **THEN** 系统在查询 DNS 前返回 HTTP 429，保留挑战和归属状态。切换组织或域名不会重置该管理员的配额，其他管理员拥有各自的配额。

#### Scenario: Challenge expires or changes during verification

- **WHEN** 72 小时挑战已过期，或管理员在 DNS 查询期间换发、停用域名或失去操作权限
- **THEN** 该次校验不得完成状态转换。处于待验证状态的管理员可以显式换发，用新 TXT 值重新验证。

#### Scenario: Organizations contend for the same exact domain

- **WHEN** 不同组织先后或并发为同一个规范化域名提交有效验证
- **THEN** 最多一个组织获得 `VERIFIED`，另一方只收到域名已被占用的业务冲突，响应不披露归属组织。

### Requirement: Administrators explicitly control public email discovery

系统 SHALL 区分域名已验证和允许邮箱发现。新记录及升级前的记录默认关闭。只有有效组织中已验证、且按当前邮箱域名规则规范化后与存储值完全一致的域名，才可由有权限管理员开启发现。系统 SHALL 审计挑战签发、换发、验证成功、发现开关变更和域名停用，日志不得包含 TXT 值或摘要。

#### Scenario: Historical ownership remains usable for identity correlation

- **WHEN** 身份关联流程按历史 ASCII 规则查找有效组织已有的 `VERIFIED` 域名，例如 `corp`
- **THEN** 系统按原归属键精确返回对应记录，保留验证时间。组织停用或域名归属释放后，查询不再返回该归属。

#### Scenario: Historical verified domain is ineligible for email discovery

- **WHEN** 已验证域名不符合当前邮箱域名格式，或规范化会改变存储的归属键
- **THEN** 服务端拒绝开启发现，不改变归属或开关。管理员页面按服务端返回的资格说明原因，不提供开启操作，仍可关闭已开启的开关或停用域名。新申请和公开查询沿用当前邮箱域名规则。

#### Scenario: Administrator opts in a verified domain

- **WHEN** 管理员明确开启已验证域名的邮箱发现
- **THEN** 新查询可以按此域名定位组织。页面明确提示开启后，知道该域名的人可看到组织显示名及公开登录方式。

#### Scenario: Administrator turns discovery off or disables a domain

- **WHEN** 管理员关闭邮箱发现或停用域名
- **THEN** 提交后的新邮箱查询不再返回该组织。关闭发现保留已验证归属，停用释放归属且清除发现设置。已有组织链接、身份绑定、会话和资源权限继续按原规则处理。

#### Scenario: Disabled domain is claimed again

- **WHEN** 原组织或另一组织申请符合当前签发条件的已停用域名
- **THEN** 必须用新挑战重新验证，旧 TXT 与旧发现开关均不能复用。

### Requirement: Employees find an organization by exact email domain

企业登录页 SHALL 提供用企业邮箱找组织的方式。浏览器 SHALL 只向发现接口发送经过邮箱格式检查后提取的域名。服务端 SHALL 仅精确匹配已验证、已开启发现且组织有效的域名，并沿用现有协议和连接可见性规则。

#### Scenario: Employee finds one organization

- **WHEN** 员工输入邮箱且其域名命中一个可发现组织，组织至少有一种当前可用的登录方式
- **THEN** 显示该组织的公开名称和登录方式。员工明确选择后进入现有登录流程，并保留经校验的站内目的地。页面不自动跳转。

#### Scenario: Teams in one company share an email domain

- **WHEN** 研发与销售员工分别使用同一个已公开域名查找公司入口
- **THEN** 两人均看到同一个组织及公开登录方式。页面不要求选择部门，认证后仅能访问各自获授权的 Namespace 和 Skill。

#### Scenario: Shared link already identifies an organization

- **WHEN** 员工打开带有效组织短名的分享链接，或从已知组织的私有 Skill 进入登录
- **THEN** 优先展示该组织当前可用方法，免于再次输入邮箱；员工可以主动改查其他组织，站内回跳目标仍按原规则校验。

#### Scenario: Employee searches a parent or child domain

- **WHEN** 仅 `example.com` 已公开验证，员工输入 `employee@branch.example.com`，或仅子域验证而员工输入父域地址
- **THEN** 查询无命中。父域、子域各自显式验证和开启后才有各自的结果。

#### Scenario: Domain or organization cannot offer an enterprise login

- **WHEN** 域名未知、待验证、已停用、发现关闭，或组织暂停、没有当前可用的登录连接
- **THEN** 接口给出同样的无结果语义，页面提供组织短名和已有通用登录方式。响应不区分隐藏原因。

#### Scenario: Employee edits input or changes discovery mode while waiting

- **WHEN** 员工修改已提交值、从邮箱切换到组织短名，或提交了另一份查询
- **THEN** 旧查询的成功或失败响应不覆盖当前结果。当前查询完成后，焦点按现有发现页的规则进入结果，输入格式错误时焦点留在可修正的位置。

### Requirement: Email discovery does not establish identity or access

邮箱发现 SHALL 只读取域名到组织的公开导航信息，采用限流和禁止缓存的响应策略。员工邮箱和 DNS 挑战值 SHALL 不出现在发现请求、地址栏、日志、分析事件或回跳参数中。

#### Scenario: Different addresses share a domain

- **WHEN** 一个成员地址和一个不存在的地址输入同一个已公开域名
- **THEN** 返回相同公开结果，查询不读取或透露成员、账号、绑定与授权状态。查询不发送邮件，也不创建账号、成员、绑定或会话。

#### Scenario: Employee finds the organization but lacks eligibility

- **WHEN** 员工选中的企业登录方式验证了上游账号，但现有准入规则未批准该账号
- **THEN** 企业登录仍失败且不授予资源权限。邮箱发现结果不能作为角色、绑定或已认证邮箱的凭证。

#### Scenario: Request exceeds the discovery budget

- **WHEN** 客户端超过发现请求限额
- **THEN** 返回可重试的限流结果，不泄露所查域名是否命中。页面仍提供组织链接、组织短名或通用登录入口作为可见的替代方式，仍复用各入口既有的限制。
