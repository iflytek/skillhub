# Design

## Context

[提案](proposal.md)承接 [#628](https://github.com/iflytek/skillhub/issues/628)。SkillHub 是共享注册中心。组织决定从哪里认证、谁是成员，团队空间决定可以访问哪些技能。目录事实、账号关联与权限映射已有独立生命周期。主线的 [P2-B](../enterprise-identity-p2b-directory-reconciliation/design.md) 只对飞书手动拉取，预览有效期 15 分钟。[P3](../enterprise-identity-p3-namespace-entitlements/design.md) 单独授权。两处确认有不同的受影响对象，不能合成一个执行动作。

## Goals / Non-Goals

新增厂商通过现有组织连接、统一身份核心、会话来源和审计生效。所有写操作能回答由谁批准、依据哪次读取、影响了哪个来源。保留公共登录、已有链接、CLI、令牌和手工授权。身份代理继续由部署者提供。无目录反向写入、按邮箱自动认领、凭网关角色直接授权或生产数据操作。

## Decisions

### 产品对照与取舍

| 依据 | 观察到的机制 | SkillHub 决策与代价 |
|---|---|---|
| Casdoor [SyncerProvider](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_interface.go#L29) 和 [RunSyncer](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer.go#L353) | 按组织、来源、周期配置，组读取失败可继续处理用户 | 复用来源隔离和调度入口。组或用户未读全时阻断本次预览，接受短期数据滞后，避免把权限收窄误判为离组 |
| Casdoor [钉钉](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/idp/dingtalk.go#L160) 和 [企业微信内部应用](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/idp/wecom_internal.go#L154) | 钉钉用企业凭证查询用户，企业微信拒绝外部身份 | 登录须得到有效的企业成员证明，和公共账号分开，不以补充资料成功代替企业归属。需要最小必要的成员读取权限 |
| Casdoor [AD](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_activedirectory.go#L330) | 缺少 GUID 时可使用登录名 | 登录名可能重用，目录缺少稳定 ID 就停止该次对账 |
| [Keycloak 身份代理](https://www.keycloak.org/docs/latest/server_admin/index.html#_identity_broker) 和 [Auth0 账号关联](https://auth0.com/docs/manage-users/user-accounts/user-account-linking) | Keycloak 允许在首次代理登录时要求验证原账号，Auth0 建议验证双方并明确主账号和资料策略 | 将增加登录方式与合并分开。不能用认证成功推导组织授权可转移。企业账号仅走显式绑定，普通账号展示双方确认与迁移影响 |
| Microsoft Entra [增量周期](https://learn.microsoft.com/en-us/entra/identity/app-provisioning/how-provisioning-works) 和 [误删保护](https://learn.microsoft.com/en-us/entra/identity/app-provisioning/accidental-deletions) | 全量基线后跟踪变更，删除达到阈值可隔离并等待管理员处理 | 所有主动拉取都需要人工确认。显示移出占比和范围，全量清空另行复核。没有可靠完整性证明时不提供强制放行动作 |
| [Cloudflare Access 源站验签](https://developers.cloudflare.com/cloudflare-one/access-controls/applications/http-apps/authorization-cookie/validating-json/) | 源站验证签名令牌并处理密钥轮换 | 采用固定签发方和受众、密钥轮换。专用登录事务另要求一次性挑战。通用可重复使用的访问令牌不能直接换取会话，不宣称兼容所有网关 |

### 组织接入和员工使用

沿用「组织 → 身份接入」的登录连接、目录来源和授权映射三个入口。公共钉钉与组织钉钉使用独立配置、回调、会话和审计。登录连接按部署许可展示可选项，显示应用标识、受信企业、回调和缺失权限。新修订按草稿、探测、本人试登、显式启用推进。失败时原修订仍可登录。变更企业或应用坐标会改变身份域，要求另建连接并重新核验。

员工选择组织后只展示活动连接。企业微信提供内部应用扫码，钉钉走企业应用授权。展示组织、脱敏账号和目标资源再确认。首次认领需要预登记，已有账号从「我的组织」开始，先证明原账号，再验证外部身份。状态和浏览器证明存入共享的一次性事务，区分试登、登录、绑定，提交时重查修订和成员状态。取消或过期可从原标签页重试，外站返回地址不接受。

钉钉用受信应用验证授权主体，依据 `unionId` 在固定企业查询成员，核实返回的企业用户与授权主体一致。企业微信用内部应用对应的企业凭证解析 `UserId` 并检查成员状态，访客 `OpenId` 不可替代。主体坐标含组织、连接、受信企业、标识类型和稳定成员标识。禁止客户端指定任意上游地址。适配器只交付认证事实，统一核心负责决策。实现时用对应厂商的正式应用类型与接口契约核准字段、授权范围及可复用性，成员 ID 可重用时要求重新登记，不沿用离职人员绑定。

### 主动拉取与审批

复用 [FeishuDirectoryReconciliationService](../../../server/skillhub-app/src/main/java/com/iflytek/skillhub/service/directory/FeishuDirectoryReconciliationService.java) 的读全、预览、重读和加锁确认顺序。提取公共的范围、完整性、直接关系和版本判断，保留已有飞书接口与历史直达链接。LDAP 使用受信 TLS、只读账号、受限搜索根和 `entryUUID`，AD 使用原始 `objectGUID`，处理分页和多值成员分段。部门层级仅用于展示和界定读取范围。钉钉、企业微信以企业内 ID 去重，保留所有直接部门关系，分辨权限不足、业务错误和真实空集。来源身份与登录身份即使文本相同也不自动绑定。

- 调度默认关闭。每个来源记录计划周期、下次执行、最近成功读取、最近成功应用、处理耗时、连续失败和可重试状态。组织页和目录页以同一个当前结果显示待确认、失败和过期。告警按来源与原因去重，提供脱敏诊断和可授权访问的历史链接。只读用户没有写操作。
- 以连接和计划时点唯一领取，有期限的租约配合递增执行版本。网络读取在事务外完成，回写须匹配领取版本、配置和活动状态。中断后允许接替，过期执行者不能覆盖新结果。超时、限流和临时服务错误有限退避，尊重上游重试时间。权限和范围失败停止无效重试，人工修复后可复测。手动读取和定时读取不能相互覆盖正在确认的快照。
- 首次读取建立完整基线。可靠增量源把变更和删除标记合并到隔离的候选快照，持久化成功后才推进读取游标。已应用基线独立保存，拒绝或过期后下次预览仍能看到未应用差异。游标失效、事件缺口或范围变化触发全量复核。仅有分页游标的厂商逐次全量读取后计算差异，不声称支持原生增量。
- 当前预览列出新增、修改、移出与原始人数。确认时重新完整读取并比较摘要，再在事务内检查权限、来源版本、预览时效和有效目录版本。全员移出须复核范围与人数。应用仅影响本来源，团队映射沿用独立预览与确认。SCIM 沿用当前推送路径，不经本调度器。
- 部门调动、上游撤销分配、组织成员暂停和平台账号禁用是四种不同事件。界面明确最后接收与上次应用，未收到通知时不承诺即时撤权。紧急离职引导管理员直接停用成员，再追查上游延迟。下载遵守 [REQ-DEP-07](../../specs/team-member-departure/spec.md)，新请求立即重新授权，已签发链接受原到期时间约束。

### 账号合并与公共 OAuth V2 写入评估

[现有设计](../../../docs/03-authentication-design.md)记录账号页面仍重定向。[合并服务](../../../server/skillhub-auth/src/main/java/com/iflytek/skillhub/auth/merge/AccountMergeService.java)确认时迁移旧绑定、角色、空间成员和本地凭证并吊销次账号 Token。新增账号界面先显示本人登录方式与合并影响。企业关联存在时只提供原账号验证和绑定指引，不提供自助迁移。服务端覆盖所有写入口，双方均查，包括离职后仍保留关联的记录。只返回通用冲突，不向发起人透露对方组织。

最终确认按稳定顺序锁定双方账号、复核请求、关系和版本，与新绑定、入会及授权写入共用账号串行化约束。既有平台影子记录须与被移动绑定精确同源、同人，事务内维持一致，冲突整体回滚。企业身份不得参与迁移。保留原有普通账号冲突规则和审计，资料来源与角色授予分别检查。无企业关系的普通账号仍需双方各自认证、次账号批准和主账号确认。

**评估结论为暂不切换公共 OAuth 写入权威。** [V65](../../../server/skillhub-app/src/main/resources/db/migration/V65__backfill_legacy_external_identities.sql)仅核对迁移时的条数与摘要。[IdentityBindingService](../../../server/skillhub-auth/src/main/java/com/iflytek/skillhub/auth/identity/IdentityBindingService.java) 的有效和待审核账号路径仍写旧表，合并也会改变归属。[双读实现](../../../server/skillhub-auth/src/main/java/com/iflytek/skillhub/auth/federation/migration/LegacyIdentityBindingDualReader.java)在 ACTIVE 对仅 V2 存在或归属不一致的情形拒绝。当前缺少持续写入等价和回滚证据，直接切换可能使存量用户无法登录。保留 `identity_binding`，补拒绝和合并一致性测试。未来独立切换前须对新增、待审核、绑定、解绑、合并和并发路径验证写入一致性，逐厂商核对历史摘要与冲突清单，实测真实登录与回退。禁止通过批量覆盖差异来通过检查。

### 身份代理和网关

优先使用标准组织 OIDC 连接接入代理。需要专用网关时配置独立的组织连接、受信签发方、应用受众和明确的验签公钥集。浏览器从 SkillHub 发起挑战，经受信网关向专用入口交付短期签名断言。只接受声明允许的算法和密钥，核验签名、签发方、受众、时间窗、稳定主体、挑战和唯一标识。公钥轮换显式配置重叠窗口，不从请求指定地址下载密钥。共享存储原子消费挑战并保留重放标识至过期，失败拒绝。验证后仍执行统一组织确认。普通业务路径不解析网关身份头。代理应剥离外部传入的同名头，断言不进 URL、审计详情或代理日志。

## Risks / Trade-offs

- 人工确认会增加延迟。分开记录变更发生、被发现、应用、授权撤销和首次拒绝的时间，展示本地紧急操作。
- 一个变更包含多个独立故障域。每种新协议和计划任务可独立关闭，账号保护不能被禁用开关绕开。双节点演练需真实独立进程，共享数据库、Redis 和会话命名空间。
- 缺少真实租户时，协议服务可以证明本地往返和拒绝分支，无法证明真实授权范围、企业网络、供应商策略或生产时效。个人飞书、模拟目录、Samba AD 和真实企业分别报告。
- #628 原文要求 `big-main` 测试环境证据。现有主线与合并记录不能替代该条。保留逐条证据和缺失项，未经明确决策不宣告该流程已豁免。

## Migration Plan

采用新增式迁移，保留旧数据和连接标识。先部署兼容读写及全部节点的账号保护，禁用未具备保护的旧合并入口，再为测试组织逐个开放连接和定时预览。收回时先暂停受影响的连接与调度，验证两节点旧会话均无效，再移除组织许可、关闭对应入口。保留源数据、历史和审计。若旧版本无法保持企业合并保护，持续封闭该操作直至保护恢复。回退不删除表、不覆盖既有迁移、不恢复已撤销权限。
