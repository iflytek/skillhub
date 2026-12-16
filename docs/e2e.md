# SkillHub Web E2E 测试说明（真实请求版）

本文档描述当前 `web/e2e` 的真实请求（non-mock）测试体系、执行方式与维护规范。

## 1. 当前状态

核心业务用例使用真实请求，部分历史 UI 夹具仍待迁移，现状如下：

- 不再使用 `helpers/route-mocks.ts`、`helpers/api-fixtures.ts`、`helpers/assertions.ts`
- 业务验收用例不拦截关键 API；历史主题、认证入口等 UI 夹具仍有页面级响应替换
- 通过 Playwright `request`（`page.context().request`）与后端进行真实认证与数据交互
- 关键会话 helper：`web/e2e/helpers/session.ts`

历史开发态身份和视觉夹具只证明 UI 行为，不能证明真实认证、权限或后端闭环。
复现现有 CI 时使用其 `local` 开发配置；交付模式的真实请求验收单独执行，不能为了
通过这些夹具而放宽交付配置。本次不新增 API mock，迁移缺口不应写成已完成。

当前 Playwright 配置（`web/playwright.config.ts`）：

- `baseURL`: `http://127.0.0.1:3000`；设置 `PLAYWRIGHT_BASE_URL` 可验证已有隔离环境
- 浏览器：`chromium`
- `workers`: `1`（真实请求模式下优先稳定性）
- `fullyParallel`: `false`
- `reporter`: `line` + `html`（不自动启动报告服务）
- `trace: 'on-first-retry'`
- `screenshot: 'on'`
- `webServer.command`: `pnpm exec vite --host 127.0.0.1 --port 3000 --strictPort`

### 企业身份双节点检查

`.github/workflows/pr-e2e.yml` 在匹配路径的非草稿 PR 和手动运行中独立执行该检查。从仓库根目录运行，需要 Bash、JDK 21（含 `keytool`）、Docker Compose、OpenSSL 和 `unzip`。已有包含 `/app/app.jar` 的本地候选镜像时只执行最后一条，替换镜像名。

```bash
make build-backend-app
docker build -f server/Dockerfile.dev -t identity-server:local server
bash scripts/tests/enterprise-identity/run.sh identity-server:local
```

默认依次检查 `oidc ldap ad cas saml feishu dingtalk wecom gateway`。在镜像名后加空格分隔的协议名可单独复跑。`oidc` 包含调岗、升降权、技能移交、离职、再入职和重新批准。员工的原会话和只读 API Token 在调岗后都必须失去研发文件访问权，即使该员工曾负责该技能。再入职时保留独立手工权限，已撤回的默认入会、产品权限和已移交的技能不得自行恢复。

每次运行都先同步五人并检查带浏览器 Cookie 的 SCIM 请求、过期版本和无效事件。各协议交换登录节点，暂停连接或成员后检查两端拒绝，恢复后另用暂停期间未发起请求的旧会话验证仍然拒绝，再重新登录。另一条组织 OIDC 连接始终可用。日志显示合成账号、成员、修订、请求节点和文件状态，最后在数据库核对账号、成员、身份和有效会话来源的唯一性。任一断言失败会使任务非零退出。

脚本只使用本次创建的内部 Docker 网络、PostgreSQL、Redis、共享文件卷和两个独立后端，不发布宿主端口。首次使用需要拉取依赖镜像。测试预置已发布的 `NAMESPACE_ONLY` 文件，通过 HTTP API 操作组织、连接、身份和授权，在两个节点核对实际 `SKILL.md` 内容、管理写入与拒绝结果。客户端按同一 HTTPS 站点管理 Cookie，用转发头模拟入口，在内部网络直接选择后端。登录上游为临时签名密钥、HTTPS 参考服务和 UnboundID LDAPS 目录（含 AD 二进制 GUID）。无需企业应用密钥。此项不覆盖真实厂商、微软 AD、浏览器 SameSite 策略、入口 TLS、扫描发布或生产部署。

脚本退出时清理本次项目的容器、网络、数据卷和临时证书，保留候选镜像。若进程被强制终止，用 `docker compose ls` 核对日志中的 `identity-` 项目名，使用 `docker compose -p <本次项目名> down -v`，再删除本次日志中 `temporary files` 指向的临时目录。不要对开发栈执行清卷操作。默认选择一个私有 `/28` 网段，若与现有网络冲突，可在命令前设置 `IDENTITY_SUBNET` 指向空闲的私有网段。

### 选择企业登录与目录验收对端

先确定要验证的入口。公共登录、组织登录和目录同步分别使用独立的应用权限和验收记录。即使三次操作都使用同一个人，也要分别检查平台账号、组织成员和团队文件权限。

| SkillHub 入口 | 可用对端 | 判定依据 |
|---|---|---|
| 组织 OIDC | authentik OAuth2/OIDC Provider、Keycloak、Casdoor | 同一签发方和稳定主体重登仍为同一账号。另验组织归属和文件权限。 |
| 组织 SAML 2.0 | authentik SAML Provider、Keycloak、Casdoor | 从 SkillHub 发起，校验签名覆盖、请求关联、受众、接收地址及换证。分别验证响应签名、断言签名及双签。当前拒绝加密断言，未实现 SAML 单点退出。 |
| LDAP | authentik LDAP outpost、OpenLDAP | 用实际目录属性核对稳定标识和可见范围。AD 的 GUID 和组关系另用 Samba AD 或 Windows Server AD 验证。 |
| 入站 SCIM | authentik SCIM Provider | 从 authentik 推送用户、组和关系。分开测停用账号、仅撤销应用分配和重新分配，记录两节点首次拒绝时间。 |
| CAS | Apereo CAS、Casdoor | 分别记录实际版本、Service 注册、响应格式和票据校验结果。 |
| 飞书、钉钉和企业微信原生接口 | 对应开放平台的测试应用，或本地协议参考服务 | 真实应用单独验授权、成员归属和目录可见范围。经代理改走 OIDC 只能验证 OIDC。企业微信仅覆盖组织入口和目录。 |

[authentik 的 Provider 列表](https://docs.goauthentik.io/add-secure-apps/providers/)描述它能向应用提供的协议。[SAML Provider](https://docs.goauthentik.io/add-secure-apps/providers/saml/) 还可生成加密断言，适合检查 SkillHub 的拒绝行为。对端支持一项能力，不代表已在本次候选上联调。

### 飞书与钉钉原生验收

1. **个人登录**按第 10 节登记公共回调，验证首登、重登和取消。对照同邮箱的组织成员，确认没有增加企业身份或团队访问权限。
2. **组织登录**按[部署手册](09-deployment.md)登记该连接的准确回调，完成管理员试登、启用和员工预登记。飞书核对允许的租户与应用内 `open_id`。钉钉用 `unionId` 在指定企业查到有效内部成员，并核对成员资料与授权主体。未登记者不能取得会话。已有账号分别验证本地密码和原组织 OIDC 重验，重登后账号 ID 保持不变。
3. **撤权**在节点 A 暂停连接，从 A、B 读取受保护文件。恢复连接后先检查未发过请求的旧会话仍被拒绝，再重新登录。独立连接应继续可用。
4. **通讯录**单独授予只读范围。用飞书测试组或钉钉测试部门完成加入、改名、移出、预览、确认和无变更复查。分页失败或范围变化时不得部分应用。目录变化和团队授权分别复核。

只有真实应用完成对应流程时才记录为厂商通过。记录应用类型、测试范围、版本、脱敏主体对照和实际响应，不记录凭据和带参数的回调。

## 2. 目录结构

```text
web/
├── e2e/
│   ├── auth-entry.spec.ts
│   ├── dashboard-shell.spec.ts
│   ├── landing-navigation.spec.ts
│   ├── public-pages.spec.ts
│   ├── route-guard.spec.ts
│   ├── settings-pages.spec.ts
│   ├── tokens.spec.ts
│   └── helpers/
│       ├── auth-fixtures.ts
│       ├── session.ts
│       └── test-data-builder.ts
├── playwright.config.ts
└── playwright.smoke.config.ts
```

职责约定：

- `web/e2e/*.spec.ts`：按用户业务流组织测试
- `web/e2e/helpers/auth-fixtures.ts`：locale 等非网络辅助
- `web/e2e/helpers/session.ts`：真实认证会话建立（登录/注册 + worker 级隔离）
- `web/e2e/helpers/test-data-builder.ts`：通用测试数据构建与清理（namespace/skill/review）

## 3. 当前覆盖范围

当前真实请求 E2E 覆盖 51 个 spec，下列为主要业务流：

- `auth-entry.spec.ts`：登录入口、注册入口、`returnTo` 保留
- `landing-navigation.spec.ts`：首页导航与匿名受限跳转
- `public-pages.spec.ts`：公开法律页面可达
- `search-flow.spec.ts`：搜索查询状态与匿名收藏筛选跳转登录
- `route-guard.spec.ts`：匿名拦截与登录后访问受保护路由
- `skill-detail-browse.spec.ts`：登录后命名空间/技能详情不存在场景
- `dashboard-shell.spec.ts`：Dashboard 基础壳层与快捷入口
- `dashboard-routes.spec.ts`：Dashboard 主要子路由可达与命名空间治理页面可达
- `workspace-pages.spec.ts`：我的技能/我的命名空间工作台页面可达
- `my-namespaces-data.spec.ts`：通过 request 创建 namespace 并在工作台验证可见
- `my-skills-data.spec.ts`：通过 request 发布 skill 并在工作台验证可见
- `my-skills-navigation.spec.ts`：从我的技能列表进入技能详情并返回
- `namespace-members-data.spec.ts`：通过 request 准备 namespace 后验证成员管理页可达
- `namespace-page-data.spec.ts`：通过 request 准备 namespace/skill 后验证命名空间公开页可达
- `namespace-reviews-data.spec.ts`：通过 request 造 review 数据并验证命名空间审核页可达
- `publish-flow-ui.spec.ts`：在发布页上传真实 zip 并验证发布后回到我的技能
- `dashboard-personal-modules.spec.ts`：`/dashboard/stars` 与 `/dashboard/notifications` 个人模块可达
- `settings-pages.spec.ts`：Profile/Security/Notifications 页面基础行为
- `settings-routing.spec.ts`：从原链接 `/settings/accounts` 访问账号合并页，核对账号导航、登录方式和组织入口
- `tokens.spec.ts`：Token 管理入口可达
- `protected-routes.spec.ts`：匿名访问 dashboard/admin 受保护路由跳转登录
- `skill-handover.spec.ts`：从我的技能与技能详情发起交接、接收方接受、发起方撤销（需 `SKILLHUB_HANDOVER_ENABLED=true`，否则跳过）
- `cli-auth.spec.ts`：CLI Auth 缺失参数错误路径
- `role-access-control.spec.ts`：登录普通用户访问治理/管理台受限路由会被回退

## 4. 执行命令

推荐优先使用根目录命令：

```bash
make test-e2e-frontend
make test-e2e-smoke-frontend
```

在 `web` 目录也可直接执行：

```bash
cd web && pnpm test:e2e
cd web && pnpm test:e2e:smoke
cd web && pnpm exec playwright test e2e/<feature>.spec.ts
cd web && pnpm test:e2e:ui
```

说明：

- 在你已手动启动服务时，可直接执行 `cd web && pnpm test:e2e`
- 在 CI 或独立环境中，可让 Playwright 根据配置自动拉起前端服务

## 5. 编写规范（真实请求）

### 5.1 严禁 API mock

新增或修改 E2E 时，禁止：

- 引入 `page.route('**/api/...')`
- 引入页面级 API mock helper
- 在用例中伪造关键业务响应

### 5.2 认证统一走 `session.ts`

- 需要登录态的用例统一复用 `registerSession(page, testInfo)`
- 通过 worker 级账号隔离避免并发冲突
- 不在 spec 内重复手写登录/注册流程

### 5.3 选择器优先级

- `getByRole`
- `getByLabel`
- `getByTestId`

避免结构耦合高的 CSS 深层选择器。

### 5.4 禁止盲等

不要新增 `waitForTimeout`。优先：

- `await expect(locator).toBeVisible()`
- `await expect(page).toHaveURL(...)`
- `await expect(locator).toContainText(...)`

## 6. Smoke 规则

Smoke 只保留关键路径，目标是快且稳，不追求覆盖面最大。

当前 smoke 套件建议包含：

- `auth-entry.spec.ts`
- `landing-navigation.spec.ts`
- `route-guard.spec.ts`
- `dashboard-shell.spec.ts`

## 7. CI 进度与失败报告

CI 同时输出逐用例进度并生成 HTML 报告。Playwright 总运行预算为 30 分钟，测试步骤上限 35 分钟，工作流上限 45 分钟；正常测试失败或 Playwright 总预算耗尽应先返回失败，再执行报告上传与环境清理，不等待整个工作流被取消。用户取消或新提交触发的并发取消仍可能没有完整报告。配置来源为 `web/playwright.config.ts` 和 `.github/workflows/pr-e2e.yml`。

市场页用例按当前滚动加载交互验证：保留已有卡片、不重复追加、保持搜索和排序、兼容旧 page 链接，不再等待上一页／下一页按钮。搜索控件和排序下拉框的公共定位在 `web/e2e/helpers/search-seed.ts`。复杂夹具可单独设置 beforeAll 预算，不因此将每个界面用例都延长到五分钟。

## 8. 常见问题排查

- 认证失败：先确认后端可达（`http://localhost:8080`）且注册/登录接口正常
- 用例偶发失败：优先检查选择器歧义和断言时机，不要用固定等待掩盖
- 并发冲突：确认用例是否复用统一 helper，并避免共享可变测试数据

## 9. 验收口径

满足以下条件视为迁移完成：

- `web/e2e/**/*.spec.ts` 不含 API mock
- 真实请求路径可达并稳定
- `cd web && pnpm test:e2e` 全量通过
- `cd web && pnpm test:e2e:smoke` 通过

## 10. 公共 OAuth 授权码验收

### 本地协议参考服务

在仓库根目录运行下面的后端集成测试。需要 JDK 21、Python 3.9+ 和可供 Testcontainers 使用的 Docker。默认使用 PostgreSQL 16，追加 `-Dskillhub.test.postgres.image=postgres:17-alpine` 可复跑 17。

```bash
cd server
JDK_JAVA_OPTIONS=-XX:+EnableDynamicAgentLoading ./mvnw -pl skillhub-app -am \
  -Dtest=PublicOAuthFlowIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

[PublicOAuthFlowIntegrationTest](../server/skillhub-app/src/test/java/com/iflytek/skillhub/controller/PublicOAuthFlowIntegrationTest.java) 自动启动 [参考服务](../scripts/tests/feishu-reference-service.py) 的 `--matrix` 模式、随机回环端口上的 SkillHub 和专用数据库。使用合成应用和员工，在测试进程内管理 Cookie。结束后关闭参考服务并回收容器，无需清空已有数据库。原有 [飞书两次登录脚本](../scripts/tests/feishu-reference-login.sh) 仍可单独配合未传 `--matrix` 的服务运行，仅检查重登。

四个参数化用例分别经过 `/oauth2/authorization/{provider}`、授权、`/login/oauth2/code/{provider}`、令牌交换、用户信息和 `/api/v1/auth/me`。独立会话重登应复用首次绑定，即使与现有员工同邮箱也不改员工资料、组织成员、企业会话来源或团队授权。公共账号保留默认 `global` 成员和按站点策略创建的个人空间。

每个厂商都检查以下拒绝路径。拒绝后再次请求当前用户应返回 401，账号和绑定表没有新增或修改，回调响应不回显敏感字段。查看 Surefire 对各厂商的结果，任一失败都要排查。

| 场景 | 预期观察 |
|---|---|
| 用户取消、有效授权响应送往另一厂商的回调路径、独立会话重放已完成的回调 | 不调用令牌接口 |
| 使用另一厂商签发的授权码，或用新的登录事务再次提交已消费的授权码 | 对应令牌接口拒绝，未请求用户资料 |
| 用户资料缺少稳定主体 | 已调用用户信息接口，不能用登录名、邮箱或其他标识补足主体 |
| ACTIVE 身份核心发现仅有平台影子记录 | 即使平台开放注册，仍返回 `/access-denied`，不自动补写旧绑定 |

这条路径覆盖真实 HTTP、应用过滤器、Servlet 会话和 PostgreSQL。上游为本机协议参考服务，不涉及真实用户授权、厂商限流、跨节点 Redis 会话或浏览器交互。

### 真实厂商单独验收

只在获准的隔离环境中使用独立测试应用与账号。按对外 HTTPS 地址及站点前缀登记精确回调 `{站点}/login/oauth2/code/{provider}`，核对反向代理传递的协议、主机、路径前缀和会话 Cookie。按[部署配置](09-deployment.md)通过部署密钥注入 `OAUTH2_<厂商大写名>_CLIENT_ID` 与 `OAUTH2_<厂商大写名>_CLIENT_SECRET`，移除本地参考端点覆盖。确认测试账号在应用授权范围内，`/api/v1/auth/methods` 提供相应公共入口。飞书和钉钉的邮箱没有已验证标记，`EMAIL_DOMAIN` 策略会拒绝它们。

| provider | 厂商应用与核对项 | 真实厂商结果 |
|---|---|---|
| `github` | GitHub OAuth App，`read:user`、`user:email`，核对 `id` 与已验证主邮箱 | 未验，需测试应用和账号授权 |
| `gitlab` | GitLab OAuth 应用，`read_user`、`email`，自建站另设 `OAUTH2_GITLAB_BASE_URI`，核对 `id` | 未验，需实例、应用和账号授权 |
| `feishu` | 飞书自建应用按平台公共 OAuth 配置，核对令牌协议版本、用户基本信息及邮箱权限和应用内 `open_id`。组织登录连接使用独立凭证和回调，企业成员证明另验 | 未验，需公共应用配置及其可用范围内的账号授权 |
| `dingtalk` | 企业内部 H5 微应用的网页登录，配置后端出口 IP 和个人信息权限，授权页 `openid`、`prompt=consent`，核对 `unionId`，不能用 `openId` 或企业 `userId` 替代 | 未验，需应用权限和账号授权 |

每个厂商分别从个人登录入口开始，用两个独立浏览器会话完成首登和再次登录，核对回调目标、`oauthProvider` 和同一 `userId`。另用新会话取消授权，确认无登录会话或新增绑定。对照同邮箱员工的资料、组织成员和受限团队权限。仅保留版本、环境、时间、厂商、授权范围、脱敏账号对照、HTTP 状态及结果，不保存含参数的回调 URL、授权码、令牌、Cookie、密钥或原始资料。结束后按测试清单撤回应用授权并回收专用资源。缺少应用配置、组织许可或用户授权时将对应厂商保留为未验，协议参考结果单列。
