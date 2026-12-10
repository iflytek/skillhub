# 组织 LDAP 登录设计

## Context

`LoginConnectionRevision` 已有不可变配置版本、密钥版本引用和探测结果，目前持久化配置的 Java 类型固定为 `OidcConnectionConfiguration`。`EnterpriseLoginCallbackService` 负责 OIDC 回调和确认，`EnterpriseIdentityAssociationService` 已提供精确关联和 `linkVerifiedActor`。LDAP 凭证流程复用后两者中的通用企业账号及会话规则，并增加自己的协议入口和版本配置。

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

## References

- Casdoor `45d3e714` 的组织归属、目录验证和目录标识 [LDAP 模型](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/ldap.go#L21) · [用户密码校验](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/check.go#L359) · [连接与标识实现](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/ldap_conn.go#L116)。
- Casdoor 的协议路由 [CAS 票据校验](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/routers/router.go#L542) · [Kerberos/SPNEGO](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/controllers/kerberos.go#L26)。
- SkillHub 当前企业登录与自助绑定 [OIDC 设计](../enterprise-identity-r1c-oidc-login/design.md)。
- LDAP 协议与账号绑定参考 [#672](https://github.com/iflytek/skillhub/pull/672) · [#437](https://github.com/iflytek/skillhub/pull/437)。
