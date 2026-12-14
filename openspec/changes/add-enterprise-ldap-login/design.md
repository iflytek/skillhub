# 组织 LDAP 登录设计

## Context

首批 LDAP 接入前，`LoginConnectionRevision` 已有不可变配置版本、密钥版本引用和探测结果，持久化配置的 Java 类型当时固定为 `OidcConnectionConfiguration`。`EnterpriseLoginCallbackService` 负责 OIDC 回调和确认，`EnterpriseIdentityAssociationService` 提供精确关联和 `linkVerifiedActor`。LDAP 凭证流程复用通用企业账号及会话规则，并增加自己的协议入口和版本配置。

兼容性增强以已交付的 LDAP 实现为基线。`LdapConnectionConfiguration` 已独立存入修订的 `ldap_config`，`LdapDirectoryClient.probe` 只检查可信连接、服务账号和搜索根。`findIdentity` 将登录属性等值条件与目录类型的过滤条件组合。调整 `loginAttribute` 无法改变后者，也无法改变 `EnterpriseLdapConnectionService.coordinate` 对标识类型的选择。

## Goals / Non-Goals

LDAP 连接与已有企业连接共享管理权限、版本状态、外部身份决策和会话撤销。LDAP 适配器负责验证目录事实，组织、成员、平台账号和授权继续由 SkillHub 管理。范围见 [提案](./proposal.md) 与 [行为规范](./specs/enterprise-ldap-login/spec.md)。

## Decisions

### 1. 以组织及连接版本限定认证范围

在现有连接模型引入明确的协议区分，将 `OIDC` 历史配置原样识别为 OIDC。为 LDAP 定义协议专属配置和校验，其中包含目录身份域、类型、TLS 端点、搜索根、登录属性及密钥版本引用。运行时只加载所选组织、连接及生效版本的 typed config。OIDC 管理、发现、回调和预授权的原数据保持兼容。发现结果按协议选择跳转或凭证表单，并保持内部地址及密钥的服务端边界。

组织运营在现有权限内管理草稿、探测、激活和暂停，部署方限定允许的目录域与端点、受信 CA 及出站网络。探测和登录应用同一许可、重定向和证书约束。内部目录使用明确批准的目标，避免把组织管理员变成可访问任意内网目标的代理。相同数据面开关与组织接入范围也用于匿名发现、登录、绑定和会话授权。

此方案借鉴 Casdoor 的组织归属和显式 `LDAP` 登录入口。实例级直登省去连接治理，代价是会话落在平台级并另行判定组织权限。构造独立 LDAP 连接栈会复制现有版本、密钥及权限逻辑。

### 2. 将 LDAP 验证留在协议边界

从 #672 的 UnboundID 客户端提取服务账号 bind、有界搜索、用户 DN bind、证书及主机名校验、超时、禁用 referral 和日志脱敏的可移植部分，使用依赖管理约束引入 SDK。探测验证 TLS、服务账号和搜索根。登录搜索通过 LDAP 库结构化组合过滤器，将用户输入仅作为属性值。唯一结果才允许后续 bind，用户名或 DN 变化通过下一次查询重新解析。用户 bind 隔离于服务账号连接。检测搜索到的条目与 bind 结果之间的对象变化后拒绝认领，避免 DN 被搬移或快速复用时继续使用旧身份事实。

LDAP 适配器返回经验证的标准身份事实。`entryUUID` 规范化为 UUID。AD `objectGUID` 从唯一的 16 字节属性按 AD 字节序规范化。普通 `mail` 保持目录断言，不进入已验证邮箱关联规则。组织、连接、稳定目录域和 subject 形成外部身份坐标。切换目录或标识语义需要新连接和独立授权，不能通过旧连接的普通配置修改完成。部署方确认同身份域后可批准证书和端点轮换。

Casdoor 的 `GetLdapConn` 和 `CheckLdapUserPassword` 展示了服务账号查询后按 DN 验证的思路。本设计要求密码只送到选定连接，且拒绝 `GetLdapUuid` 的可变 `uid`/`cn` 回退。组织所选的认证路径无需启动 Casdoor 的 LDAP 用户同步器。

本批协议是目录凭证验证。Casdoor 的 CAS ticket 校验与 Kerberos/SPNEGO 各有专用路由，SAML 也有自己的断言与会话处理。SkillHub 可通过已有 OIDC 连接接入 Casdoor；需要直接兼容 CAS、SAML 或 Windows 域免密时，分别定义各自的信任配置、交互及回归场景，再接入同一企业身份核心。

### 3. 复用企业关联和会话授权

LDAP 网络操作在数据库写事务外完成。认证成功后，使用绑定组织、连接、版本的外部身份事实进入企业关联，限有效绑定或精确预授权。常规登录表单显示组织和连接，用户主动输入账号，无上游浏览器会话复用。关联事务按已有锁序重查组织、连接、账号、成员和预授权，唯一约束收敛首登和绑定竞争。发会话前复核授权版本，资源访问继续受 `IdentitySessionOriginGuard` 约束。

身份管理员查询连接下精确的目录登录名，通过只读服务账号取得唯一结果和稳定标识。界面给出必要身份信息供确认，待确认记录绑定操作者、组织、受选成员（如有）、连接、修订和已核对的不可变标识。确认须保证成员与目录结果均仍有效；连接修订变化、对象更换、权限变化、取消或重放均拒绝写入。登记与员工凭证验证是两个独立动作。

已有无平台账号的待首登成员可复用。LDAP-only 员工可由管理员逐人创建一个手工管理的待首登成员，与首登预授权同事务提交。复用 `OrganizationMembership` 的 `PROVISIONED` → `ACTIVE` 行为及精确预授权存储，不将这类成员标成 SCIM 管理。首次凭证校验后原子创建平台账号、认领成员、消费预授权并写入身份关联；仅触发归属明确的普通成员资格。目录邮箱冲突只用于阻止误建或错误关联，不作身份凭据；可用的既有账号须由员工在已有成员资格下直接证明并绑定。管理员可审计、撤销未消费登记；撤销与首登竞争时只允许一个结果提交。

### 4. 显式绑定复用现有员工身份规则

复用企业自助绑定的原会话证明、当前账号本地密码重验、成员校验与短期一次性确认。LDAP bind 产生供原会话确认的事实。临时状态只含必要的身份信息和版本。员工取消后保留当前会话。将 `linkVerifiedActor` 入口当前的 OIDC 资格检查扩展为按所选受支持组织协议与已验证事实校验。管理员登记无法把目录身份直接附着到已有平台账号。无可重验本地密码的成员保留原登录方式。

#437 的邮箱冲突提示、已登录用户发起绑定及幂等场景可用于交互与验收。它直接写旧 `IdentityBinding`，且在 `@Transactional` 的绑定方法中进行目录 I/O。当前实现以企业 `ExternalIdentity` 关联、短事务以及成员和连接版本重检处理相同场景。

已验证 LDAP 关联独立于 #955 的 OIDC 组织默认入会来源。用不同身份事实保留组织自动入会判定和平台通用账号激活策略的既有行为，避免 LDAP 首登或绑定导致未确认的团队授权扩张。

### 5. 用目录类型选择受控映射

沿用 LDAP 协议与现有 `directoryType`，拟增加 `AUTHENTIK`。映射由服务端按类型确定，管理页展示解析后的查询范围、登录属性、标识属性和适用条件。登录属性回答“员工输入什么”，标识属性回答“下次如何识别同一人”。

| 目录类型 | 用户搜索与登录名 | 稳定标识与类型 |
| --- | --- | --- |
| `OPENLDAP` | 原 `baseDn` 子树、原别名与 referral 排除规则，默认 `uid`，保留合法自定义登录属性 | 原 `entryUUID` UUID 规范化，`ldap_entry_uuid` |
| `ACTIVE_DIRECTORY` | 原 `baseDn` 子树，仅 user 且排除 computer，默认 `sAMAccountName`，保留合法自定义登录属性 | 原 16 字节 `objectGUID` 按 AD 字节序转换，`ad_object_guid` |
| `AUTHENTIK` | `baseDn` 填完整用户子树 `ou=users,<Provider Base DN>`，按 `cn` 单条件精确查找 | 仅接受获核准的内置 `uid`，新增 `ldap_authentik_uid`，按原值区分大小写 |

authentik 的配置示例为 `ou=users,dc=example,dc=org`。界面给出示例和字段解释，不自动拼接前缀。服务端用解析后的 DN 检查用户子树和返回条目，拒绝 Provider 根、组、虚拟组、非用户、服务账号和范围外结果。请求 `objectClass`、`cn`、`uid` 及必要展示属性，在唯一结果上核对 authentik 用户类 `goauthentik.io/ldap/user` 和登录名。目录侧仅执行已验证可用的等值查询，不要求它执行 OpenLDAP 的复合否定过滤。出现多条、结果不完整、引用或超时均失败，不在多条中挑选。继续使用 SDK 结构化等值过滤、有界查询和禁用别名解引用。

`uid` 在此目录中是用户标识，不能将这一语义推广至其他目录。按单个非空、无首尾空白、无控制字符、有效 UTF-8 且符合 `SubjectRef` 长度限制的文本处理，拒绝异常编码、截断或多值。不得改写大小写、强转 UUID 或回退。`mail`、`displayName` 仍只用于资料展示及既有冲突检查。

authentik 允许自定义属性覆盖内置属性。部署方须按身份域与端点显式批准该类型，确认 `cn`、`uid` 与用户类别来自受管内置映射，`uid` 唯一、不可由员工改写、删除后不复用，且使用直接搜索与直接绑定。现有地址许可不能单独启用新类型。无法确认时停止接入。一次查询无法证明长期不可变性，验收须另查改登录名、删除重建及属性覆盖策略。上游如改变标识生成方式，应暂停连接并按新身份域接入。

Casdoor `LdapEditPage` 分列搜索根、过滤字段及自定义属性，`buildAuthFilterString` 将范围条件与查找字段组合。这里复用分开配置和解释的方式。保留单连接、单登录属性，不引入跨目录尝试、多字段 OR、原始过滤器、自动同步或 `GetLdapUuid` 的逐条回退。后续目录通过新增受控映射扩展，组织管理员不能指定任意属性作为身份凭据。

### 6. 让管理员在激活前定位不兼容项

在现有连接详情及版本历史中对选定修订提供两个动作。沿用 `MANAGE_LOGIN_CONNECTIONS`，只读角色按现有权限查看摘要。员工登录表单保留组织和连接名，不展示目录内部字段。

| 动作或证据 | 成功条件 | 失败时可采取的操作 |
| --- | --- | --- |
| 测试连接 | 已获准的目标、网络与可信 TLS、服务账号 bind、搜索根均通过 | 定位至失败阶段，提示检查批准范围、证书、密钥版本或搜索根。后续阶段标为未执行 |
| 检查员工 | 输入一个完整目录登录名，只读服务账号在该修订下查到唯一合格用户，稳定标识有效 | 零条时检查用户子树、登录属性和服务账号可见范围，多条时收窄范围，标识无效时检查目录映射。允许修正输入重试 |
| 员工试登 | 激活后员工从原企业入口自行登录并成功建立该修订的企业会话 | 尚无成功记录时显示“等待员工试登”，提供现有员工入口与登记或绑定指引 |

检查员工使用独立的管理端只读业务操作，以 POST 请求体传完整登录名，服务端按组织、连接、修订读取密钥，不接受任意端点、员工密码或过滤器。复用 `lookup` 与登录、登记、绑定的同一查询过程。与登记操作分离，禁止生成待确认记录。限制请求频率、并发和超时。只返回检查阶段、受控原因和下一步建议。结果写入和读取均按现有权限隔离，审计记录操作者、组织、连接、修订、时间和结果，不保留样例输入、目录条目、原始错误或凭证。

扩展按修订保存的探测结果，分别记录基础检查与员工检查。新类型以两项通过作为激活条件，普通探测接口无法绕过。已有两类目录维持原激活条件，员工检查可选，失败时显示明确警告。每次重测基础连接使此前员工检查失效，员工复查失败覆盖旧成功。服务端将结果绑定到组织、连接、修订、密钥版本及本次基础探测，拒绝过期或乱序写回。网络 I/O 在数据库事务外完成，写回和激活时复核权限、版本、部署许可和最新检查。草稿失败不改变活动版本，在用版本诊断失败不会自行暂停服务。

### 7. 统一身份坐标并保留原有授权边界

将 `EnterpriseLdapConnectionService` 现有二选一分支改为显式类型映射。同步核对 `LdapRegistrationQueryRepository`、`LdapRegistrationService`、`EnterpriseIdentityAssociationService` 和 `IdentitySessionOriginGuard` 的类型判断，确保登记列表、撤销、首登、关联和后续资源访问认同同一个类型，未知类型拒绝。核对 `LdapBindingManagementService` 的列表及撤销行为。新类型仍属于 LDAP，沿用原绑定资格与 #955 排除规则。

同一修订内，管理员确认登记时重新查找并核对标识。员工凭证验证在用户 bind 前后查找，核对 DN 和标识。不同次登录允许登录名和 DN 改变。同名重建后标识不同，不能继承旧绑定或未消费登记。外部禁用阻止后续认证，现存会话继续由 SkillHub 权威状态控制。

## Risks / Trade-offs

| 风险 | 设计处理 |
| --- | --- |
| 组织自助配置可能将凭证送往错误目标 | 管理授权、部署方端点与目录域核准、可信 TLS、禁用 referral、密码独立于配置版本和日志。端点权威变更按新接入处理。 |
| LDAP 凭证提交新增口令尝试面 | 复用现有认证速率限制，按组织及连接限制并发和超时。未知账号、错误口令和账号禁用使用一致的外部认证失败。可观测数据保留低基数原因。 |
| 登录中途暂停、重绑或轮换连接 | 协议验证使用固定版本快照。写入和发会话前重检资格和版本。失败、取消、重放不能产生可用新会话或绑定。 |
| 外部禁用影响已有会话的时间 | LDAP bind 能验证当前凭证。已有会话依赖 SkillHub 连接、成员、绑定与会话期限。需要即时撤权时在 SkillHub 停用相应权威状态。 |
| AD 实现差异 | 隔离 AD 验收记录实际实现、版本和 `objectGUID`、禁用及 TLS 行为。若使用 Samba AD 则证据注明 Samba；Windows Server AD 的兼容结果只由该环境实测给出。 |

## Migration Plan

1. 使用加法迁移标识协议，既有配置解释为 OIDC；升级检查覆盖旧连接、密钥版本、关联、会话和探测行为。LDAP 在应用节点完成升级前保持关闭，不向混合版本节点暴露 LDAP 版本。
2. 在隔离环境核准目录目标与测试 CA、启用指定组织。分别激活 OpenLDAP 和 AD 连接，通过首登、绑定、暂停、配置轮换和恢复场景，再决定试点启用。
3. 回滚时暂停受影响连接或关闭 LDAP 数据面，撤销受影响企业会话。保留绑定、版本和审计以便恢复。需要降级到旧服务版本时先按迁移设计处理旧版本对 LDAP 配置行的读取兼容，再切换镜像。

### 兼容性增强的启用与回退

1. 先验证存量两类修订、探测记录、待首登登记、绑定与会话均按原语义读取。新增检查状态默认未检查，旧成功探测不能推导为员工检查通过。禁止批量转换已有 subject。
2. 所有读写节点及管理端支持新类型后，由部署方核准指定目录。先前用 OpenLDAP 尝试接入 authentik 的组织新建连接，完成两项检查后激活。已有成员自行绑定，新员工单独登记，验证实际访问后再停用旧入口。禁止按姓名、同名账号、邮箱或相同字符串迁移身份。
3. 已激活过的连接即使暂停也保持原身份域、目录类型和标识解释。修订轮换或回退须重测目标版本。旧版本不认识新枚举时，先暂停新连接、撤销相关会话并确认旧节点可读取保留数据，再决定是否降级。暂停不会删除历史修订、登记、绑定或审计。

## References

- Casdoor `45d3e714` 的[配置编辑](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/web/src/pages/LdapEditPage.tsx#L144)与[标识回退和查询组合](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/ldap_conn.go#L975)。
- authentik [LDAP Provider](https://docs.goauthentik.io/add-secure-apps/providers/ldap/) 的用户与虚拟组、内置属性覆盖、绑定及搜索模式。SkillHub [部署说明](../../../docs/09-deployment.md)与[企业登录交付规范](../enterprise-sign-in-handoff/specs/enterprise-sign-in-handoff/spec.md)。

- Casdoor `45d3e714` 的组织归属、目录验证和目录标识 [LDAP 模型](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/ldap.go#L21) · [用户密码校验](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/check.go#L359) · [连接与标识实现](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/ldap_conn.go#L116)。
- Casdoor 的协议路由 [CAS 票据校验](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/routers/router.go#L542) · [Kerberos/SPNEGO](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/controllers/kerberos.go#L26)。
- SkillHub 当前企业登录与自助绑定 [OIDC 设计](../enterprise-identity-r1c-oidc-login/design.md)。
- LDAP 协议与账号绑定参考 [#672](https://github.com/iflytek/skillhub/pull/672) · [#437](https://github.com/iflytek/skillhub/pull/437)。
