# 企业登录接入指南

本页面向组织管理员和员工：选哪种企业登录、平台要开哪些开关、控制台里点哪里、员工怎么登录，以及失败时先查什么。部署级变量、密钥环细节和完整回退流程见 [Docker 部署](./deployment.html) 第 8 节。

企业登录默认全部关闭。关闭时登录页只显示本地账号和实例已配置的公共 OAuth2 入口，现有账号、权限和技能访问不受影响。

## 先选协议

| 身份源 | 选择 | 需要对方配合的事 |
| --- | --- | --- |
| Keycloak、Casdoor、Okta、Azure AD 等标准 OIDC | 组织 OIDC | 登记回调地址，提供 client secret |
| 飞书自建应用 | 组织飞书 | 登记回调地址，开启登录所需权限，提供 App ID / Secret |
| 钉钉企业内部应用 | 组织钉钉 | 在钉钉开发者后台登记回调地址，开通通讯录个人信息读权限，提供 AppKey / AppSecret |
| 企业微信自建应用 | 企业微信扫码 | 配置 CorpId、数字 AgentId、可信域名、可信 IP 和应用可见范围 |
| OpenLDAP、Windows AD、authentik LDAP Outpost | 组织 LDAP / AD | 提供只读服务账号、用户搜索根和已核准的目录地址 |
| Apereo CAS、Casdoor 的 CAS 模式 | 组织 CAS | 在 Service Registry 登记连接专用回调 |
| 只支持 SAML 2.0 的 IdP | 组织 SAML | 交换元数据、审批签名证书、配合试登 |

能选 OIDC 时优先 OIDC：它只需要发现文档、JWKS 和一次授权码回调。SAML 仅在 IdP 不支持 OIDC 时使用，配置和换证成本最高。

## 平台侧：一次性准备

多个协议共用同一套身份核心、组织名单和密钥环，先配好再建连接。

```dotenv
# 1. 身份核心与允许接入的组织（组织 ID，不是短名）
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-organization-id

# 2. 连接密钥的加密密钥环（SAML 和飞书必需）
SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID=2026-12
SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS=2026-12:<base64-32-bytes>

# 3. 公开地址与回调前缀；子路径部署时与 Web 前缀一致
SKILLHUB_PUBLIC_BASE_URL=https://skills.example.com/skillhub
SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI=https://skills.example.com/skillhub
SESSION_COOKIE_SECURE=true
```

密钥环的值用 `openssl rand -base64 32` 生成，每个 `id:Base64` 解码后必须是 32 字节；轮换时保留仍能解密旧密文的旧密钥。

按协议再加一组开关。组织允许名单统一使用组织 ID，协议名单使用组织短名，两者都要填写：

| 协议 | 后端开关 | 组织名单（短名） |
| --- | --- | --- |
| OIDC | `SKILLHUB_ENTERPRISE_OIDC_ENABLED`、`SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED` | `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST` |
| 飞书 | 同上，另加租户白名单在连接里配置 | 同上 |
| 钉钉 | 同上，复用企业 OIDC 登录开关、组织白名单和回调地址 | 同上 |
| 企业微信 | `SKILLHUB_ENTERPRISE_OIDC_ENABLED`、`SKILLHUB_ENTERPRISE_WECOM_LOGIN_ENABLED` | `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST` |
| LDAP / AD | `SKILLHUB_AUTH_ENTERPRISE_LDAP_ENABLED` | `SKILLHUB_AUTH_ENTERPRISE_LDAP_ALLOWED_ORGANIZATIONS` |
| CAS | `SKILLHUB_AUTH_ENTERPRISE_CAS_ENABLED` | `SKILLHUB_AUTH_ENTERPRISE_CAS_ALLOWED_ORGANIZATIONS` |
| SAML | `SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED` | `SKILLHUB_AUTH_ENTERPRISE_SAML_ALLOWED_ORGANIZATIONS` |

Web 侧另需 `SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED`、`SKILLHUB_WEB_AUTH_ENTERPRISE_LDAP_ENABLED`、`SKILLHUB_WEB_AUTH_ENTERPRISE_CAS_ENABLED`、`SKILLHUB_WEB_AUTH_ENTERPRISE_SAML_ENABLED` 才会显示对应入口。

**发布版 Compose 的 LDAP 登录配置。** 先完成上方通用配置。若 `compose.release.yml` 的 `server.environment` 缺少表中的两个 LDAP 登录变量，仅在 `.env` 里赋值不会把它们传给服务端。将以下内容保存为 `compose.ldap.yml`，用已获准的组织短名替换 `acme`。Web 开关需单独设置。

```yaml
services:
  server:
    environment:
      SKILLHUB_AUTH_ENTERPRISE_LDAP_ENABLED: "true"
      SKILLHUB_AUTH_ENTERPRISE_LDAP_ALLOWED_ORGANIZATIONS: "acme"
  web:
    environment:
      SKILLHUB_WEB_AUTH_ENTERPRISE_LDAP_ENABLED: "true"
```

使用部署时的环境文件和项目参数，运行 `docker compose -f compose.release.yml -f compose.ldap.yml config --quiet` 检查合并配置的语法。更新服务时保留相同的两个 `-f` 参数。检查公网入口下的 `runtime-config.js`，再按下文探测、激活连接并试登。

## 管理员：控制台五步开通

入口是「组织管理 → 选择组织 → 企业身份」。也可以直接访问 `/dashboard/organizations/{organizationId}?section=identity`。

1. **核对总览。** 企业接入总览列出各协议是否可用、是否有活动修订、最近一次探测结果和最近登录。哪个协议没有显示，就回到上一步补环境变量。
2. **建草稿。** 选择协议，填写批准的身份域或端点。LDAP 还要选择目录类型并填写用户搜索根。草稿不会影响员工登录。
3. **录密钥。** 密钥管理员录入 client secret、App Secret 或目录服务账号密码。密钥加密保存，不回传页面。
4. **探测。** 探测会真实访问上游：OIDC 读发现文档与 JWKS，飞书换取 token 并拉取用户信息，LDAP 校验 TLS、账号和搜索根，CAS 校验端点与拒绝响应，SAML 校验元数据、证书和 ACS。探测通过只说明配置可用，最终以真实试登为准。
5. **激活并试登。** 激活修订后，用合成员工走完一次真实登录，再核对总览中的「当前版本成功登录时间」。随后分发组织登录链接。

对 LDAP 连接，探测通过后可在同一版本输入一个完整员工登录名，检查能否找到唯一用户并读取稳定标识。无需员工密码，也不会登记或绑定账号。零条结果时检查搜索根、登录属性和服务账号可见范围，多条结果时缩小搜索范围。标识无效时请目录管理员核对映射。

authentik 必须通过两项检查才能激活。搜索根填完整的 `ou=users,dc=example,dc=org`（将后缀替换为 Provider 的 Base DN），登录名用 `cn`，身份标识用内置 `uid`。重新探测连接后要再次检查员工。OpenLDAP 和 AD 的员工检查可选。已激活的连接如需改变目录类型，请新建连接并重新登记或绑定。

恢复暂停的 authentik 连接时，查看暂停前使用的版本。两项检查仍通过时可直接恢复。缺少检查结果或检查失败时，在该版本上重新测试连接并检查员工，再选择「恢复」。如果提示目录目标未获核准，请部署管理员核对身份域、目录类型和地址，重新核准后再做两项检查。

各协议的对方侧登记项：

| 协议 | 在 IdP / 目录侧登记 | 关键校验 |
| --- | --- | --- |
| OIDC | 回调 `/api/v1/auth/enterprise/{publicHandle}/callback`，开启 Authorization Code + PKCE | issuer、audience、JWKS、`sub` 稳定 |
| 飞书 | 同一回调地址，开启 `contact:user.base:readonly` 等权限 | 租户 `tenant_key` 命中、`open_id` 存在 |
| 钉钉 | 同一回调地址，申请成员信息读权限和通讯录个人信息读权限 | `unionId` 唯一，`getbyunionid` 返回本企业员工；邮箱和手机号不作为已验证身份 |
| 企业微信 | 允许内部应用扫码登录和成员查询 | 按企业内部 `UserId` 预登记，访客 `OpenId` 无效 |
| LDAP / AD | 只读绑定账号；LDAPS 或强制 StartTLS | 证书链、主机名、搜索根、唯一结果 |
| CAS | Service Registry 登记连接专用回调，允许 SkillHub 追加 `state` | principal 或单一不可变属性稳定不复用 |
| SAML | 用 SP 元数据登记 Entity ID、ACS、签名证书 | 精确 ACS、签名算法、NameID 持久不变 |

SAML 额外注意：SP 签名证书由 SkillHub 生成（RSA 3072，730 天），IdP 签名使用至少 2048 位 RSA；IdP 证书轮换时先发布同时包含新旧两张证书的元数据，批准两个指纹并试登后再收窄。协议校验最大年龄 5 分钟、时钟容差 60 秒，需保证 IdP、Redis 和全部应用节点时钟同步。

### 组织钉钉登录接入要点

钉钉登录面向企业内部应用，复用企业 OIDC 登录开关、组织白名单、身份核心和密钥信封，不新增独立开关，也不使用公共钉钉登录的 `OAUTH2_DINGTALK_*` 配置。管理员在组织企业身份页创建钉钉连接，填写 `appKey` 并在密钥管理员处录入 `appSecret`。授权端点、Token、用户信息、企业令牌和 `topapi/user/getbyunionid` 默认指向钉钉官方地址；私有网关或本地参考服务可覆盖端点，覆盖值必须使用 HTTPS（仅回环测试地址允许 HTTP）。

钉钉应用需在开发者后台的安全设置中登记与 `SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI` 一致的连接回调地址（含子路径），并申请成员信息读权限及 `Contact.User.Read` 通讯录个人信息读权限。浏览器授权使用 `scope=openid` 与 `prompt=consent`；回调后 SkillHub 用授权码换取用户令牌，读取 `unionId`，再以应用凭据获取企业访问令牌并调用成员查询确认 `contact_type` 为本企业内部员工。`unionId` 是唯一稳定主体，`openId`/`userId` 不回退；邮箱和手机号始终视为未验证，不用于合并或接管已有账号。首登仍需管理员预登记 `unionId`，已有账号需通过本地密码或原组织 OIDC 完成新鲜验证后显式绑定。企业令牌只在进程内按连接修订短时缓存，不持久化，不写入日志、审计或页面。

启用前用参考服务或真实企业内部应用完成一次“实时试登”，核对首登、重复登录、换绑、暂停/恢复、本地退出和跨节点撤权。真实企业接入必须以企业管理员提供并登记的 `appKey`/`appSecret` 和实际企业成员为准，参考服务或协议夹具只能证明协议链路，不能替代真实企业验收。

## LDAP / AD 目录同步

在「我的组织」打开组织的身份接入，选择目录来源。仅需用 LDAP 管理花名册时，可以继续用 OIDC 登录。启用目录读取不会公开 LDAP 登录入口。

1. 身份管理员选择运维已批准的模板，填写人员搜索根、只读账号 DN 和字段。需要同步组时再选组范围和直接成员字段。密钥管理员单独录入目录读取密码。
2. 输入一名员工的完整登录名，检查连接、员工标识和完整分页。暂时没有员工时，可留空检查搜索范围，待有员工后再验证标识并启用。若目录省略了组成员字段，系统无法区分空组和无权读取，会停止本次同步。新来源可明确选择仅人员模式，已有组来源须先修复组读取再启用。
3. 启用后立即对账，核对所选人员、组及依赖。只有已勾选并确认的变更才会写入。预览保留 15 分钟。范围改变或突然为空时，先核实读取权限，再批准范围并重新读取。缺失人员不会自动停用。
4. 新员工先成为待首登成员。已有精确绑定的成员可以只同步组关系，保留原归属。只有已批准同一身份域的活动 LDAP 登录连接才能批量登记。核对名单后另行确认，员工仍须本人登录并确认。已有账号须本人绑定，不能凭同邮箱认领。
5. 转到团队授权映射，独立预览并确认后再用员工账号核对文件权限。普通调组要复核映射。暂停目录来源只停止对账。紧急离职请停用成员，核查手工授权、令牌和其他来源。自动暂停默认关闭，仅处理完整读取且复核后仍明确禁用的本来源成员。恢复成员需要人工确认，并重新核对首登和授权。

## 员工：实际怎么登录

1. **打开组织登录链接。** 链接只包含公开组织短名，打开时重新读取当前可用方式，因此切换协议或暂停连接后不需要重新发链接。
2. **或在登录页输入工作邮箱。** 输入 `name@example.com` 后，页面只在组织已开启邮箱发现时列出匹配组织及其登录方式；邮箱发现只发送域名部分，不发送完整地址。
3. **选择登录方式并认证。** 使用企业钉钉时，从组织入口授权。登录页的公共钉钉按钮只登录平台账号。使用企业微信时，用本企业成员身份扫码。完成认证后回到 SkillHub。
4. **点「继续登录」。** 即使 IdP 已有登录态，也必须在确认页确认一次才建立 SkillHub 会话；「换个账号」会要求 IdP 重新认证。
5. **从私有技能发起也可以。** 在无权访问的私有 Skill 页面选择登录，完成后回到原页面，权限按该资源重新核验。
6. **绑定已有账号。** 已有本地账号的员工在「我的组织」选择「绑定企业账号」，用本地密码或原有组织 OIDC 重新认证后完成绑定，不需要把目录密码交给管理员。

员工侧常见误解：邮箱能被发现不等于有权限；登录成功也不等于能打开技能。能否访问仍由成员状态、Namespace 角色和资源可见性决定。

## 默认团队入会（可选）

`SKILLHUB_NAMESPACE_ENROLLMENT_ENABLED` 默认关闭，升级不会自动给存量账号入会。需要在组织页「默认团队命名空间入会」创建策略：选择团队 Namespace、适用范围（组织成员、指定外部身份来源、全部账号），启用后新账号首次激活或首次建立合格企业绑定时自动加入，只授予 `MEMBER`。LDAP / AD 的登录和绑定不触发默认入会，需要目录组映射或手工授权。

存量账号先预览再确认。预览 30 分钟过期，未确认的预览和明细在 24 小时后清理。手工、目录和默认入会三种来源分别记录，暂停成员、离职、换绑或移除策略目标时按来源撤回。换代策略时使用后继策略和补发，不要直接改旧策略范围。

## 强制企业登录与临时设置链接

- **强制企业登录**：组织管理员在「身份与登录」开启后，成员访问组织接口必须携带本组织活动企业连接建立的会话；本地密码、公共 OAuth 和其他组织会话不再满足。开启前需要至少一个活动连接、探测通过并在当前修订完成实时试登；管理员还必须使用企业登录验证当前会话。策略不改变成员角色或 Namespace 权限。
- **自动暂停与应急暂停**：强制状态下激活新修订、暂停、恢复或停用连接会自动把策略转为暂停并回退为可选登录，不自动恢复。平台 `SUPER_ADMIN` 可在「组织登录应急暂停」页填写原因执行应急暂停或恢复可选登录，所有动作写入组织审计。
- **机器凭证边界**：API Token、CLI 和服务凭证不受浏览器企业登录强制；请单独核对并撤销不需要的凭证。页面与审计不把该边界描述为已实现机器凭证策略。
- **临时设置链接**：组织管理员可在「身份与登录」创建限组织、限范围和限时的链接，范围包括域名验证、企业登录配置、连接密钥只写、目录读取及预留目录密钥。同一组织同一范围只保留一个活动链接；令牌只保存 SHA-256 摘要，链接关闭后不再显示，支持撤销、过期和一次性换取限定作用域会话。
- **设置链接边界**：设置链接工作区只能查看目录来源、创建并验证域名、创建 OIDC 草稿、探测和写入只写密钥；不能激活连接、开启/关闭强制策略、管理成员/角色、读取已有密钥、查看审计历史或访问其他组织。访问令牌仅在换取时提交，随后从地址栏移除；设置会话随链接撤销或过期失效。

## 上线验收清单

按顺序勾完再放量：

- [ ] `make validate-release-config` 通过，全部实例环境一致。
- [ ] 外部 HTTPS 入口能读到正确的前端开关与回调前缀。
- [ ] 每个协议用合成员工完成首登，账号、组织成员和会话用户 ID 均为预期。
- [ ] 注销后重新登录仍是同一账号；重复登录不产生第二个账号。
- [ ] 改名或移动目录 DN 后重新登录仍匹配原账号。
- [ ] 暂停成员或连接后，新登录受阻，已有会话的受保护请求按预期失效。
- [ ] 组织外账号看不到该组织的企业入口，也无法用该入口登录。
- [ ] 私有 Skill 登录后能返回原资源；取消确认后可从同一标签页重试。
- [ ] 使用本地会话或公共 OAuth 访问已强制企业登录的组织接口时被拒绝，并引导至组织企业登录后安全返回。
- [ ] 连接修订变化、暂停或停用活动连接后，强制策略显示自动暂停且不自动恢复；平台管理员可带原因应急暂停和恢复。
- [ ] 设置链接创建后只显示一次完整地址；过期、撤销、重放和跨组织访问被拒绝，且不能激活连接或读取已有密钥。
- [ ] 审计和日志能按组织、连接、请求 ID 定位，且不含 secret、授权码、断言或完整身份声明。

## 排障顺序

按「配置生效 → 服务健康 → 外部往返 → 会话与撤权」排查，不要先重启。

| 现象 | 先查 |
| --- | --- |
| 登录页没有企业入口 | 后端登录开关、Web 运行时开关、组织名单、`runtime-config.js` |
| 有入口但提示无可用方式 | 连接是否激活、组织短名是否在协议名单、连接是否暂停 |
| 邮箱发现无结果 | 域名是否已验证且开启发现、组织是否在允许名单、是否触发限流（默认匿名每 60 秒 20 次） |
| 回调 404 / 405 | 外部主机、端口、路径前缀、IdP 登记的精确回调 |
| 确认页报错或反复要求登录 | 浏览器会话、Redis、节点时钟、确认事务是否过期 |
| SAML 签名失败 | 证书指纹、有效期、issuer、受众、精确 ACS |
| 目录登录失败 | TLS 与主机名、只读账号、搜索根、唯一结果 |
| 登录成功但打不开技能 | 成员状态、目录组、Namespace 映射是否已应用、来源是否被撤回 |

连接详情里的「审计诊断」可按动作、结果、类别、修订和请求关联号展开，只返回脱敏信息。需要更细的排障信息时改用组织、连接和请求 ID 关联服务端日志。

## 停用与回退

- **临时止损**：暂停单个连接，或把组织从允许名单移除并滚动更新。全局停止才关闭协议开关。
- **撤权**：停用成员、撤销绑定、按来源撤回目录授权；邮箱域名停用只释放归属，不撤销既有会话和技能权限。
- **回退镜像**：先隔离流量并暂停连接，确认旧版本能读取当前迁移后的表结构和会话记录。数据库迁移不能靠换镜像回滚，需要恢复备份时按发布流程执行。
- **密钥环**：保留旧密钥直到确认没有仍用它加密的连接修订；丢失密钥意味着对应的 SAML 签名私钥和连接密钥无法解密。

## 相关文档

- [Docker 部署](./deployment.html)：完整变量表、密钥环、迁移与回退细节。
- [Kubernetes 部署](./kubernetes.html)：Helm `server.enterpriseOidc` / `enterpriseCas` / `enterpriseSaml` 与 Kustomize 配置。
- [管理命名空间](./namespace.html)：成员、角色和资源可见性。
- [账号与访问令牌](./account-access.html)：本地登录、CLI 授权和密码找回。
