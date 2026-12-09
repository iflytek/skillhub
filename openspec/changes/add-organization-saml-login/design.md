## Context

组织已经可以配置 OIDC、LDAP 和 CAS；`EnterpriseLoginDiscoveryService` 按组织和活动连接构造匿名选项。`EnterpriseCasAuthService` 已区分试图登录的身份与当前平台账号，并在本人绑定时重验本地密码。SAML 应复用企业身份关联、预登记、确认、审计与会话撤权，另增适用于纯 OIDC 用户的原账号证明。[既有 CAS 设计](../add-organization-cas-login/design.md) · [域名发现](../enterprise-domain-discovery/proposal.md)

## Goals / Non-Goals

首期面向 SkillHub 作为 SP 的企业员工。企业门户通过组织链接进入同一 SP 发起流程。管理员可以用草稿走完真实登录往返，再决定是否启用。IdP 主动发起、加密断言、Artifact Binding、单点退出、在线自动刷新元数据、目录同步、SAML JIT 和角色映射均留在本变更之外。登录成功后的访问权限继续由 SkillHub 决定。

## Decisions

### 1. 以本地 Casdoor 实现校准互操作边界

核对 Casdoor 提交 `45d3e714f4bca00fc179d964bc5b3a4b57ce2f83`。应用 SAML 页展示元数据，允许配置 NameID 模板、属性、POST Binding 与断言签名。IdP 源码默认 NameID 为用户名，也可用邮箱，模板支持 `$user.id`。因此参考接入采用组织确认不复用的 `$user.id` 模板或等价稳定属性，验收须包括员工改名和邮箱变化。`unspecified` 作为 NameID 格式并不能证明值是否稳定，`transient` 不可作为长期绑定键。[应用配置页](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/web/src/components/application/ApplicationSamlTab.tsx) · [NameID 与模板](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/saml_idp.go#L153)

该版本元数据按应用输出 Redirect 或 POST SSO 端点；参考配置选择 Redirect。它签名响应，可另签断言；SP 发起时在响应和 bearer 确认中回写请求 ID，受众可能有多个，且其元数据 Entity ID 取自实例 origin。每条连接使用独立 SP Entity ID 和 ACS；同一 IdP 下不同应用、不同组织必须实测隔离。Casdoor 源码说明行为，真实验证 SP 签名请求的证明另外在配置为强制校验的 IdP 上取得。[元数据](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/saml_idp.go#L260) · [响应及受众](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/saml_idp.go#L43) · [签名](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/saml_idp.go#L498)

### 2. 配置、证书与试登

管理员从企业接入总览选 SAML，新建草稿即得到该连接稳定的 SP Entity ID、ACS 和公开签名证书。注册 SP 后，上传或粘贴来自受信渠道的 IdP XML，预览解析结果、用途、指纹、有效期及变更差异并确认。仅接受能唯一定位所选 IdP、签名证书和受支持绑定的元数据；禁用外部实体、网络解析及远程引用。限制上传大小和解析资源。管理员不能通过浏览器请求头或导入文件重写 SP 的公开地址；由部署的受信 HTTPS 外部基址及 Web 子路径派生。IdP 端点受部署批准范围约束。多 IdP 聚合文件如无法唯一选定实体，要求上传单一 IdP 描述。

生产 SP 请求使用受管理的签名私钥，元数据只导出公钥证书。IdP 验签证书可在同一连接显式批准新旧两张，显示指纹和有效期；不从响应自带证书扩充信任。SP 换证先分发新公钥，再试登及切换签名密钥。更换 issuer 或主体语义需要新连接及新的登记/绑定；单纯换证保留账号身份。原子发布已试登的修订，旧版本在新草稿失败时继续服务；紧急撤销受损密钥优先于重叠窗口、旧事务和回退。
紧急撤销按已知证书指纹操作，实际信任同时按连接内公钥撤销。同一公钥重新签发的证书、后续导入和历史回退均保留该撤销约束。

试登使用独立用途，绑定发起管理会话、组织、修订及浏览器，返回后恢复管理页面。状态区分「配置已解析」「真实试登通过」「已启用」。配置错误给出具体字段与下一步；私有的诊断信息仅对有权限管理员展示。公开员工页面仅提供重试、换登录方式或联系管理员等动作。
跨站 ACS 的拒绝只记录本次尝试的审计结果。发布资格取决于原管理会话明确确认的成功试登，确认记录写入时继续持有管理权限所依赖的成员锁。

### 3. 浏览器与协议边界

采用服务端维护的 SAML 库，先以当前 Spring/Java 依赖评估标准实现及维护状态，不自行实现 XML 签名。请求按标准 Redirect Binding 签名，POST 到连接专属 ACS。使用不透明 RelayState 指向一次性服务端事务，绑定请求 ID、组织、连接、修订、用途、站内回跳和浏览器证明。明确 Redis 原子消费、各标签页独立、时钟容差及最大事务年龄；即使 IdP 断言有效期很长，也不会延长本地登录窗口。存储故障时保留原会话并提示重新开始。
响应和断言去重范围包含组织、连接和 issuer，跨修订持续约束同一连接。

跨站 POST 时普通 SameSite=Lax 会话 cookie 可能缺席。采用受限的短期事务证明或返回同站确认页后验证原浏览器的两阶段流程。不得为了接收 SAML 而放宽全站会话 cookie 或 CSRF。ACS 只接受约定的协议 POST；同站确认仍要绑定原浏览器、原会话和用途，并使用标准 CSRF 防护。失败或错浏览器不消耗他人事务。原始响应不得进入 URL、前端遥测、日志或持久化诊断。

只信任固定 issuer、部署派生的精确 HTTPS ACS 和本连接 SP audience。每条 AudienceRestriction 都须允许本 SP；同一限制中的其他合法 audience 不妨碍匹配。要求唯一可用断言、成功状态、合规时间条件和匹配请求的已验证 bearer 确认。仅消费受验证的已签名节点或完整签名覆盖范围内的数据；断言单签时不能依赖未签名外层提供的身份或相关性。拒绝歧义 ID、重复或不匹配身份事实和不受支持的算法。跨节点对响应/断言及确认作有界防重放，回跳只取本地事务记录。[SAML 2.0 Profiles](https://docs.oasis-open.org/security/saml/v2.0/saml-profiles-2.0-os.pdf) · [Bindings](https://docs.oasis-open.org/security/saml/v2.0/saml-bindings-2.0-os.pdf)

### 4. 员工准入与两个身份的证明

稳定主体必须由企业明确保证不变且不回收。新员工由管理员预登记，成员归属沿用既有规则；首登时账号、成员认领、绑定和登记消费同事务完成。重登直接沿用有效绑定。任何 SAML 属性均不能生成 OIDC 默认入会证据。管理员从 SCIM 或其他受信来源取得标识时仍需明确登记对应关系，不能凭同名、同邮箱推定。

已有员工在原平台会话中发起绑定。支持既有本地重验，以及专用于绑定的组织 OIDC 重验。后者限定于同一用户已有的活动绑定，创建独立请求，要求重新认证并核实可信 ID token、nonce、issuer、subject 和满足本次新鲜度的 auth_time；请求强制重新登录的参数本身不是完成证明。证明仅在原会话、账号、目标连接和本次短期流程中使用一次，不能被普通 OIDC 登录、另一个账号或另一个浏览器替代。确认前再次检查原绑定、成员、原连接、目标连接及修订。纯 OIDC 用户若无法重验，保留原登录并提示管理员协助恢复，不引入人工代绑或密码旁路。
OIDC 重验要求 `auth_time` 晚于发起秒，`iat` 不早于认证时间且不得晚于验证时间。如提供了 `azp`，它必须与原 OIDC 客户端 ID 一致。

### 5. 会话与部署回退

保留会话的协议、组织、连接和撤权版本。暂停推进撤权标记，多节点访问均检查；恢复走新的登录。分开验证连接暂停、组织资格变化与账号全局停用的各自影响范围。部署开关默认关闭，可先开放测试组织；回退顺序为停止新登录、作废相关在途事务与会话、保留配置和审计，再决定是否恢复已知良好的修订。已有 OIDC、LDAP、CAS、公共身份和本地登录继续按各自契约工作。

## Risks / Trade-offs

跨站 POST 的浏览器行为、IdP 对签名请求与 OIDC 新鲜认证的支持、两张证书的实际发布顺序是优先验证项。对超出互操作范围的 IdP 显示明确限制，不将模拟断言或元数据解析计作真实试登。未获得真实企业 IdP 或正式发行物时，应分别记录试点与升级验收仍待完成。
