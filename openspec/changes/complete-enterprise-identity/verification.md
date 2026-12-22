# 统一身份验收记录

2026-12-14，本地工作树候选。各专项使用隔离环境，未发布版本。下文的“通过”只指对应行所列环境和断言。[复跑方法及对端选择](../../../docs/e2e.md) · [部署与回退](../../../docs/09-deployment.md)

## 厂商与入口

| 入口 | 本次候选的证据 | 真实厂商状态 |
|---|---|---|
| 公共 GitHub、GitLab、飞书、钉钉 | `PublicOAuthFlowIntegrationTest` 在 PostgreSQL 16、17 用本地参考服务完成四种授权码往返、重登及拒绝场景，检查组织数据不变 | 四家公共应用均未实登，保留 2.4 和平台 9.3 |
| 组织飞书 | 双节点参考服务通过。组织回调与公共回调独立 | [历史记录](../add-organization-feishu-login/validation.md)包括个人租户自建应用试登、首登重登、暂停恢复、本地密码和原 OIDC 绑定。当时使用本地证书例外。本次未重跑厂商授权 |
| 飞书目录 | `FeishuDirectoryReconciliationIntegrationTest` 覆盖范围变化、过期、重复确认和调度 | [历史真实测试组](../enterprise-identity-p2b-directory-reconciliation/tasks.md)完成加入、改名、移出和无变化复查。不能据此判定公共登录通过 |
| 组织钉钉、企业微信 | 组织钉钉沿用主线的 `DingTalkProtocolClient`、`DingTalkLoginCallbackService` 和 `DingTalkLoginStartService`；企业微信使用 `WorkplaceProtocolClient` 与 `WorkplaceLoginIntegrationTest`。两者均由双节点矩阵和 Windows Ego 使用本地参考服务验证；钉钉校验企业成员及 `unionId` 一致性，企业微信校验内部 `UserId` 及状态 | 未在厂商应用实登。厂商授权页、应用可见范围及真实回调仍需分别核验 |
| 钉钉、企业微信通讯录 | `WorkplaceSnapshotReaderTest` 和目录集成测试覆盖多部门、同名、分页、范围与不完整结果拒绝 | 仅本地响应。需企业内部应用授权后核验真实可见范围、限流和人员变动 |

Ego 通过管理员试登后，员工从组织入口确认。两种连接分别完成已有账号密码绑定、原 OIDC 重验、重登。缺少新鲜认证时间时绑定失败，原账号仍可用。暂停时入口消失，恢复后旧会话仍返回 401，重新认证回到同一账号。两个未登记员工分别确认后均无会话，组织外部身份总数在两次尝试前后均为 8。以上厂商响应由隔离参考服务提供。

## 协议、目录与访问权限

- [双节点场景](../../../scripts/tests/enterprise-identity/scenario.py)在同一镜像、独立进程、共享 PostgreSQL 和 Redis 上通过 OIDC、LDAP、AD、CAS、SAML、飞书、钉钉、企业微信、网关九条路径。含独立对照连接共 10 个账号、10 个成员、10 个身份和 10 条有效会话来源。互换登录节点，暂停连接和成员后检查旧会话与实际文件响应，恢复后重登。覆盖五人 SCIM 重放、仅 Cookie 请求 401、过期版本 412、非法请求 400。目录为 UnboundID，协议对端为本地参考服务。
- 目录适配器另用 OpenLDAP 2.5.13、Samba AD 4.17.12 验证改名、移动 DN 后标识及两条直接关系稳定，拒绝不可信证书和缺失的可见属性。微软 AD 未验。各拉取来源都做完整读取后计算差异，无原生增量事件游标。调度并发使用独立数据库客户端和竞争工作线程。Ego 观察到待复核、人工应用、上游不可用、恢复后无变化。未做两台物理主机断电演练。
- Keycloak 26.7.3 双 Realm 代理实测主体冲突 409、重复登录同账号、所属团队文件 200、其他团队 403。只禁用上游账号时新登录失败，原会话仍可用。暂停 SkillHub 连接或 SCIM 停用后返回 401。网关另用签名参考服务及 `GatewayAssertionVerifierTest`、`GatewayBrowserTransactionStoreIntegrationTest` 验证密钥轮换、挑战、重放与签名校验。
- [CAS 既有记录](../add-organization-cas-login/tasks.md)包含 Apereo 7.3.9、Casdoor 4.33.0。本次只跑 CAS 参考对端，保留原任务对提交镜像的要求。[SAML 既有记录](../add-organization-saml-login/tasks.md)包含 Casdoor 和 Keycloak。本次未用 authentik 实跑 SAML 或 LDAP。SkillHub 拒绝加密断言，不提供 SAML 单点退出。

### authentik 2026.11.0 与模拟员工

OIDC 和 SCIM 使用真实 authentik，两个 SkillHub 节点共用 PostgreSQL 17.11、Redis 7.4.9。调岗并确认映射后，两个节点可读取产品文件，研发与销售均返回 403。离职后即使授权清单尚未复核，实际文件请求已被拒绝。再入职沿用原账号，旧会话失效，重新批准前无文件权限。

| 事件 | 节点 A 首次拒绝文件（秒） | 节点 B 首次拒绝文件（秒） |
|---|---:|---:|
| 停用账号并触发同步 | 2.902 | 2.941 |
| 仅撤销应用分配，再手动同步 | 5.306 | 5.334 |
| 仅撤销应用分配，再紧急暂停连接 | 2.759 | 2.760 |
| 仅撤销应用分配，等待加速的自动调度 | 31.406 | 31.409 |

从上游变更响应起算，两节点并行采样，每轮先查会话再读文件，间隔 200 ms。手动和紧急路径含 2 秒观察期，其间文件仍可访问。自动调度改为每分钟执行，未等待原四小时周期。首次自动演练中一个文件请求返回 401，后续也观察到 403，均未返回文件内容。表中为完整复测的单次观测，不承诺生产时限。演练结束时有效授权为零，专用容器、卷及网络已回收。

### 实际读屏器

Orca 42.0 与 Chrome for Testing 145.0.7632.6，英文界面，键盘操作。实际语音输出包括 “Review trial sign-in heading level 1.”、“Confirm trial push button.”、“Cancel push button.”、取消后的 “Trial cancelled. You can try again with the same draft.”、成功后的 “Trial passed for this revision.”、失效后的 “Verification expired or unavailable heading level 1.” 和错误元数据提示 “Check that the XML describes one IdP with an approved HTTPS Redirect endpoint and valid signing certificates.”。未测试其他读屏器及语言组合。

## 对照 #628 的八项验收条件

| [原条件](https://github.com/iflytek/skillhub/issues/628) | 实现与验证 | 结论 |
|---|---|---|
| 1. 兼容既有登录和凭证 | `OAuthLoginFlowService`、`LocalAuthService`、`DeviceAuthService`、`ApiTokenAuthenticationFilter` 对应测试，公共 OAuth 参考矩阵和 OIDC 文件实读 | 本地回归通过，真实公共厂商另验 |
| 2. 适配器只返回事实 | `DingTalkProtocolClient`、`WorkplaceProtocolClient`、`GatewayAssertionVerifier` 与集中确认流程，`LegacyOAuthVerifiedFactsAdapterConformanceTest`、`RedirectAuthenticationAdapterContractTest` | 覆盖所测适配器，未对所有第三方扩展作保证 |
| 3. 固定签发方并拒绝错配 | `AdapterDescriptorRegistryTest`、`GatewayAssertionVerifierTest`、`DingTalkProtocolClientTest`、`WorkplaceProtocolClientTest` 检查注册、受众与企业成员 | 所测拒绝分支通过 |
| 4. 主体类型、别名、冲突、并发 | `IdentityBindingServiceTest`、`LegacyIdentityBindingDualReaderTest`、`DingTalkLoginCallbackServiceTest`、`WorkplaceLoginIntegrationTest` 与双节点唯一性核对 | 本地通过 |
| 5. 邮箱不触发接管或合并 | `AccountMergeFlowIntegrationTest.verifiedEmailAloneDoesNotTransferPublicIdentities` 和公共登录冲突场景 | 本地通过 |
| 6. 资料、绑定、合并独立且可审计 | `ProfileAuthorityResolverTest`、组织绑定审计、`AccountMergeServiceTest`、`AccountMergeFlowIntegrationTest` 检查双方确认、遗留企业关系、冲突回滚与旧凭证 | 本地通过，公共 OAuth 写入权威按[设计](design.md)保留 |
| 7. 先冻结共享契约再接入 LDAP/AD、钉钉、CAS | 现有注册表、契约测试与三类协议回归能证明当前兼容 | 缺少全部适配器开发前的冻结记录，保留未确认 |
| 8. 每个实现 PR 先进入 `big-main` 测试环境 | 无逐 PR 的集成提交、环境和验收结果对照 | 未满足。主线合并记录、其他分支 CI 和本地回归均不能替代 |

本次只核对条件，未关闭 #628。没有真实企业授权、负责人和观察窗口，6.6 仍受外部条件限制。未验证生产环境、正式发行物或升级路径。

## 2026-12-16 合并最新 main 后的集成复验

把原候选合并到最新 `main`（含组织钉钉登录 `#1267/#1269`、Constraint 简化 `#1270` 和 LDAP/AD 目录同步）后，组织钉钉沿用主线实现，企业微信保留独立 workplace 路径；新增迁移顺延为 `V151`–`V154`，协议配置数据库约束仅保留 `num_nonnulls(...)=1`，JSON 形状与 secret binding 规则在 `LoginConnectionRevision` 应用层校验。新增迁移兼容测试覆盖 `V149 → V150 → V154` 既有数据保留。

- 前端全量：350 个测试文件、2427 项测试通过；`typecheck`、`lint`、analytics manifest 检查通过。
- 后端：auth 模块 940 + 670 项通过（2 项既有跳过）；本次 24 个目标集成/迁移测试类 221 项通过；`OrganizationDingTalkMigrationCompatibilityTest`、`FeishuDirectoryMigrationTest`、`FlywayMigrationGuardrailTest` 通过；`scripts/check-openapi-generated.sh` 通过；发布配置预检通过；OpenSpec strict 校验通过。
- 双节点 Docker 候选场景：首轮跑通 OIDC、LDAP、AD、CAS、SAML、飞书、企业微信，暴露钉钉回调只回传 `authCode` 和 Gateway 修订 JSON 校验缺少 JavaTime 模块两个问题；修复后用当前 jar 构造候选镜像复跑钉钉与网关，两者均 PASS，综合覆盖九条协议路径、跨节点会话、撤权、SCIM、调岗和再入职；验证结束清理专用容器、网络、卷和临时证书。
- 本机完整后端套件在 30 分钟命令时限内执行 586 个测试类且无失败后超时，未将其记为完整通过；由 PR CI 完整运行，最终结果以 CI 为准。
- 本机 Docker Hub 拉取超时无法重新 `docker build`，双节点场景使用缓存 JRE 基础镜像装入当前候选 jar，运行内容与 Dockerfile.dev 一致；真实厂商实登与真实企业试点仍不由参考服务代替。

## 2026-12-22 发布前收口检查

- `#1224` 仓库侧：新增 `scripts/publish-release-bundle.py` 与 `publish-images.yml` 的 OSS 发布 job，release 渲染后的三件套会同时上传到根目录和 `<tag>/`，逐个回读比对 SHA-256；缺少 OSS secrets 时保留制品并告警，不静默发布旧文件。补齐 `scripts/tests/test_publish_release_bundle.py` 与部署文档。真实 OSS 根目录覆盖仍需配置 `ALIYUN_OSS_*` secrets 后由发布事件执行。
- 发布与配置检查：`make release-bundle-check` 通过（202 个 Compose 变量均在模板记录）；`scripts/tests/validate-release-config-test.sh` 通过；`scripts/tests/workflow-security-test.sh` 通过；`scripts/tests/test_publish_release_bundle.py` 3 项通过；`scripts/check-openapi-generated.sh` 通过；OpenSpec strict 校验通过。
- 前端：`pnpm typecheck`、`pnpm lint`、`pnpm build` 通过；概览定向测试 26 项、analytics manifest 5 项通过。新增连接卡片“测试登录”入口，Ego 在真实模拟企业栈验证链接指向 `/login?organization=acme-cloud` 且在新标签页打开。
- 真实模拟企业复验：Keycloak + Casdoor + SCIM 模拟栈的 API pilot 全部通过：首登、重复登录、组调岗、Namespace 权限、离职 401、连接暂停/恢复及同一员工身份保持。
- 仍未完成的外部验收：真实企业 OIDC/SCIM 试点（6.6）、真实钉钉/企业微信/公共厂商凭据（2.4/4.5）、真实 OSS 发布 secrets 配置及 Helm/Kubernetes 隔离集群 smoke；这些不能由模拟服务替代，保留为发布前外部阻塞项。

## 2026-12-22 企业登录体验后续优化

- OIDC 设置工作区新增 Metadata URL 导入：后端只读取 HTTPS OIDC Discovery 文档并校验 issuer、授权、令牌、JWKS 端点；通过 `OidcConnectionProbeTest` 16 项验证。Ego 在真实 Keycloak 模拟栈导入 `https://keycloak.localhost:29964/realms/pilot-sim/.well-known/openid-configuration`，Issuer 自动填充为 `https://keycloak.localhost:29964/realms/pilot-sim`，截图见私有报告 `ux2-shots/metadata-imported.png`。
- 组织概览新增连接影响范围摘要：展示当前策略、涉及的团队 Namespace、授权映射和已登记成员数量；前端测试覆盖。
- 设置工作区探测失败增加本地化失败分类（BLOCKED / TIMEOUT / UPSTREAM_UNAVAILABLE / INVALID_METADATA），保留交接摘要与下一步说明。
- 验证：后端 `OidcConnectionProbeTest` 16 项通过；前端 `enterprise-setup.test.tsx` 与 `organization-onboarding-overview.test.tsx` 32 项通过；`pnpm typecheck`、`pnpm lint`、`pnpm build` 通过；OpenAPI schema 已重新生成。

## 2026-12-22 组织身份信息架构减法

- 组织导航收敛为 4 个入口：组织概览、成员与团队、身份与登录、目录与授权；停止使用的“默认命名空间入会”退出顶级 Tab，移入目录与授权的“高级：默认命名空间入会”折叠入口。
- 身份与登录页删除重复的 OIDC/飞书/钉钉创建按钮，只保留唯一的“添加登录方式”向导；设置链接按有效/已兑换与历史分组，已撤销/已过期链接折叠到“历史链接”。
- 目录与授权页拆为“目录来源”和“Namespace 授权映射”子视图；OIDC 首次登录登记移入身份与登录页并默认折叠，首次登录行显示连接名称而非内部 UUID（后端新增 `loginConnectionName` 字段）。
- 组织概览瘦身为统计卡、下一步动作和摘要行；删除完整连接卡和授权映射平铺，保留全局“测试员工登录”唯一入口。
- 验证：`OidcConnectionProbeTest` 16 项通过；前端组织与身份功能测试 17 个文件、246 项通过；`pnpm typecheck`、`pnpm lint`、`pnpm build` 通过；OpenAPI schema 已重新生成；Ego 在真实模拟企业栈验证 4 个顶级 Tab、折叠历史链接、唯一添加入口、目录两子视图和高级默认入会入口，截图见私有报告 `ia-final-shots/`。
