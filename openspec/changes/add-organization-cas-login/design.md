# 组织 CAS 登录设计

## Context

`main` 上的 `LoginConnectionRevision` 分别保存 OIDC 与 LDAP 配置，V146 约束单个 revision 只包含一种配置。两种协议已接入组织登录发现、企业身份关联及企业会话来源。#657 的 CAS 实现在 `big-main`，可参考其票据校验客户端、浏览器事务和测试。完整范围见 [提案](./proposal.md) 和 [行为规范](./specs/enterprise-cas-login/spec.md)。

## Goals / Non-Goals

CAS 适配器只输出经验证的身份事实。连接管理、账号与成员决策、会话生命周期继续由现有企业身份核心负责。组织启用 CAS 时可并行保留 OIDC、LDAP、公共登录及本地登录。

## Decisions

### 1. 组织连接与 CAS Service 注册

为现有 `LoginConnection` 注册 CAS 适配器，增加 CAS 专属 revision 配置，保存受信 CAS Server 基址、2.0/3.0、外部 Service 回调以及 subject 规则。实现沿用 OIDC/LDAP 管理授权、可用连接查询和 opaque handle。匿名入口显示 CAS 并进入跳转流程。连接运行时凭服务端配置定位 CAS Server、回调和验证端点。无需 CAS 客户端密钥。

部署控制协议开关、试点组织、CAS Server 允许范围、受信 CA 和出站网络。对 CAS Server 的基址按规范化的 scheme、主机、端口及路径边界匹配，统一约束探测和校验。内部地址通过显式部署配置及出站策略核准，DNS 解析及实际连接也须符合出站策略。Service 回调采用固定的对外 HTTPS origin 和 SkillHub 专用路由，运营侧在 CAS Server 按连接注册允许路径，范围只允许所需的动态 `state`。校验不依赖浏览器 `Host` 或转发头。非 TLS 仅可在明确隔离的本地测试配置启用。验证协议版本、身份域与端点路径可以分别审计。

Service URL 由部署配置的公开基址（含 Web 子路径）和服务端分配的连接句柄构成。管理界面显示可复制的回调地址，管理员将该地址登记到上游。部署配置改动后，未完成的旧回调因 Service 不一致被拒绝。

借鉴 Casdoor `/cas/:organization/:application` 将 CAS Server 行为限定到组织和应用的方式，在 SkillHub 对应到组织和 Login Connection。Casdoor 作为一个可验证的上游，服务 URL 格式和票据行为以 Apereo 协议与实际上游验收为依据。部署级全局连接会将多个组织共用一个运营入口，使独立启用、首登预授权和撤权依赖额外的组织路由。

Casdoor 此版本通过应用的 Redirect URIs 核对 Service。完整 URL 规则检查协议、端口和路径，允许主域及其子域，且不比较 query。试点使用部署方控制的专用 HTTPS 主机与连接专用回调路径，限制哪些上游应用可签发该 Service 的票据，并验证上游身份域的隔离。SkillHub 自己严格校验回调、动态 `state` 和浏览器证明。Casdoor 的校验路由共享票据查找，因此上游应用路径本身不足以证明隔离。

### 2. 精确 Service 与一次性票据校验

发起时创建短期服务端事务，绑定连接、revision、Service、站内返回位置、浏览器持有的不可猜测证明及用途。绑定流程还记录已重新认证的 SkillHub 会话。Service 使用固定回调和随机 `state`，发起和校验复用存下的完整 Service 字符串。CAS Server 只在回调追加 `ticket`。回调校验唯一的参数值和协议规定的 Service Ticket，将请求与浏览器证明、事务用途和服务端连接快照匹配后原子消耗事务，再发起网络请求。对篡改或跨浏览器请求先拒绝，避免其提前消费原浏览器的合法事务。Redis 同时满足跨实例访问和原子消费，存储故障时关闭该次登录。各标签页的事务独立。

浏览器证明使用短期、HttpOnly、SameSite=Lax 的 Cookie，并按连接或事务隔离并行流程，HTTPS 环境设置 Secure。普通登录的确认与绑定均使用受 CSRF 保护的写请求。回调登录失败或取消不清除已有的有效平台会话；普通登录只有显式确认后才切换为已验证企业账号。

从 #657 复核并提取协议传输、使用一次的状态及安全解析。浏览器证明、组织和版本快照接到当前主线流程。CAS 2.0 访问 `/serviceValidate` 并解析 XML。CAS 3.0 对 `/p3/serviceValidate` 请求 `format=JSON`，根据实际同一响应解析 JSON 或 XML。每个有效回调只提交票据一次，上游超时后员工重新发起登录。关闭校验请求的重定向和自动重试，限制连接、总请求耗时、响应体、解压及解析开销。XML 禁用 DOCTYPE、外部实体、外部 DTD 与外部 schema，并检查 CAS 命名空间。JSON 检查结构、重复键及单一结果分支。拒绝代理票据、代理链和代理响应，不发送 `pgtUrl`。

Casdoor 可在普通成功响应中发送独立的 `proxyGrantingTicket` IOU。解析器忽略该字段，不存储、不交换、不用于身份决策，仍须验证普通 Service Ticket 的其余约束。Casdoor 的 principal 是 `user.Name`，CAS 3.0 验收须记录实际采用的不可变属性及响应格式。对 Casdoor XML 的 `cas:userAttributes` 命名属性明确解析边界，避免按任意同名 XML 元素提取 subject。错误映射到有限的本地化分类，诊断不附上游响应正文。

连接探测向核准的验证端点发起无票据请求。接受格式正确的 `INVALID_REQUEST` 或 `INVALID_TICKET`，后者覆盖 Casdoor 在缺少票据时的响应。管理员另用真实认证确认 Service 注册和上游属性放行规则。单次响应解析兼容两种格式，符合 Service Ticket 在验证尝试后失效的协议规则。

### 3. 身份准入与本人绑定

标识值按 CAS 协议事实处理，身份坐标含组织、连接、稳定 CAS 身份域与 subject。企业能保证 principal 不变且不会复用时选择 principal。否则要求 CAS 3.0 返回单个不可变属性，缺失或多值直接失败。保留大小写和内部字符语义，拒绝空白或边界非法值。验证后只用精确值关联。CAS Server 地址可在部署方核准且确认同一身份域后变更。替换身份域、principal 与属性模式之间切换或改变属性标识语义使用新连接及独立准入。既有身份绑定不能因更新 revision 改指另一身份域。

CAS 标准票据接口不提供目录查询。身份管理员使用企业身份源的受信记录确认精确 subject，在现有企业接入控制面登记到未认领的待首登成员。复用 `PreProvisionedLoginSubject` 和 `OrganizationMembership` 的 `PROVISIONED` → `ACTIVE`。支持核对后逐人创建手工管理的待首登成员。登记与创建待首登成员同事务，保存登记来源及操作者审计。写入前校验活动修订、重复登记和成员归属。消费和撤销使用相同锁序。首登确认沿用短期浏览器确认，账号创建、成员认领、预授权消费和身份关联在同一事务。CAS 邮箱只作为上游断言和防止误建账号的冲突信号。既有账号沿用本人重验本地密码、目标 CAS 认证及同会话显式确认的流程。CAS 没有目录查询凭据，管理员手工登记不能写入既有账号的有效绑定。

CAS 请求在数据库写事务外完成。关联和绑定提交前重新检查组织、成员、账号、连接、revision 和预授权。复用现有唯一约束、审计与确认记录。从关联结果建立带协议与连接来源的企业会话。显式将 CAS 纳入 `IdentitySessionOriginGuard`，受保护访问重新校验授权和协议运行开关。CAS 会话与绑定不产出 OIDC 自动入会证据。组织管理员通过连接和成员状态执行撤权。

CAS 会话签发时在连接锁内保存当前撤权标记。暂停或停用会推进连接的标记，恢复同一修订仍保留新标记。会话访问以两份标记是否一致为准，节点时钟只用于记录认证时间。

### 4. 退出、响应与诊断

SkillHub 退出清除本地会话，保留上游 SSO 的独立生命周期。因 CAS 默认可复用上游 SSO，绑定确认应展示所验证的身份及当前绑定目标。员工发现选错上游账号可以取消，再在上游切换账号后重新发起。CAS callback 返回禁止缓存并限制 Referrer，尽快重定向到干净的 SkillHub URL。前端 callback 落点、遥测、异常处理、Web 镜像的访问日志及受控反向代理共同保留脱敏约束。审计保留组织、连接、修订、操作类型、结果和允许的关联标识。

## Risks / Trade-offs

| 风险 | 处理 |
| --- | --- |
| CAS 注册的 Service 匹配范围过大或过小 | 通过精确 origin 和回调路径限定注册范围，按上游产品记录匹配配置。实测合法 `state`、路径不匹配和另一连接回调。 |
| 应用误用可重分配的用户名 | 录入时显式选择稳定标识规则并确认来源，首登和重复登录验证同一 subject。出现更换身份域或标识意义变化时重新登记。 |
| 上游身份变化与已有 SkillHub 会话存在时差 | 票据只能证明当次登录。即时撤权通过已有组织、连接、成员或绑定状态生效。 |
| 负向票据探测成功，但注册或属性 release 有误 | 探测结果与员工真实登录记录分别展示，启用前用隔离员工验证两者。 |
| 旧应用版本读取 CAS 修订 | 升级时保留原列和约束语义，CAS 行仅在全部节点具备读取能力后写入。若须降级到不支持 CAS 的旧镜像，先备份并通过兼容性验证处理 CAS 连接数据。 |

## Migration Plan

1. 以加法迁移新增 CAS 配置列，扩展协议配置互斥约束。旧 OIDC/LDAP 记录原值不变。CAS 保持关闭，直到所有节点完成升级。使用含既有连接、绑定和会话的隔离数据库验证迁移。
2. 部署方配置指定试点组织、CAS Server、TLS 和出站边界。为 Apereo CAS 和固定版本 Casdoor 分别登记 SkillHub Service。管理员按修订探测，使用隔离员工验证首登、重复登录、已有账号绑定和撤权，然后记录试点状态。
3. 停用时暂停相关连接或关闭 CAS 数据面，撤销其企业会话，保留连接、成员、绑定和审计数据。需要回退到不能读取 CAS 修订的版本时，先验证备份与数据兼容策略，再执行镜像降级。

## References

- Apereo CAS 3.0.3 的 [CAS 2.0 校验](https://apereo.github.io/cas/development/protocol/CAS-Protocol-Specification.html#head2.5) · [CAS 3.0 校验](https://apereo.github.io/cas/development/protocol/CAS-Protocol-Specification.html#head2.8) · [Service Ticket 约束](https://apereo.github.io/cas/development/protocol/CAS-Protocol-Specification.html#head3.1)。
- Casdoor `45d3e714` 的 [组织与应用级路由](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/routers/router.go#L542) · [Service 注册匹配](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/application_util.go#L734) · [票据与 Service 校验](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/controllers/cas.go#L59) · [票据消费](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/token_cas.go#L188) · [principal 与票据字段](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/token_cas.go#L228) · [JSON 属性转换](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/token_cas_json.go#L74)。
- 旧 CAS 适配器 [#657](https://github.com/iflytek/skillhub/pull/657) · 主线 [企业 OIDC 设计](../enterprise-identity-r1c-oidc-login/design.md) · [企业 LDAP 设计](../add-enterprise-ldap-login/design.md)。
