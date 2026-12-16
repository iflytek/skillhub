# 组织钉钉登录验证记录

本记录区分本地参考服务、自动化回归与真实企业验收。真实企业内部应用凭据和真实企业成员验证仍是发布前独立门禁，参考服务通过不等同真实接入通过。

## 2026-12-16 参考服务与 Ego 浏览器矩阵（OpenSpec 4.4）

环境：隔离 PostgreSQL 16、真实 Redis、候选后端 jar、候选 Web 构建、HTTPS 回环反向代理，以及可切换响应的 HTTP 回环钉钉参考服务（授权、Token、用户信息、企业访问令牌、企业成员查询）。身份核心为 `ACTIVE`，企业登录与组织白名单已启用，使用独立测试组织 `acme-dingtalk`。

Ego 浏览器实际观察：

- **错误 `state`**：直接访问携带无效 `state` 的回调地址，重定向到 `/login?enterpriseError=unavailable`，显示本地化“组织登录未能完成”提示，`/api/v1/auth/me` 返回 401，未建立会话。
- **非企业成员（`60121`）**：成员查询返回 `errcode=60121` 时重定向到同一错误页，不建立会话。
- **缺失 `unionId`**：用户信息缺少 `unionId` 时重定向到错误页，不建立会话；不以 `openId` 或 `userId` 回退。
- **Token 超时**：参考服务延迟 12 秒，客户端在 10 秒读取超时后重定向到错误页，不建立会话。此次验收发现并修复了真实缺陷：`DingTalkProtocolClient` 原先只声明了连接/读取超时常量，未实际配置到 `SimpleClientHttpRequestFactory`；修复后连接超时 5 秒、读取超时 10 秒生效。
- **超大响应**：用户信息响应超过 64 KiB 时拒绝并重定向到错误页，不建立会话。
- **待首登成员成功登录**：管理员预登记 `unionId` 后，员工从组织入口经钉钉授权进入确认页，显示组织 `Acme DingTalk` 与账号 `钉钉参考员工`；继续登录创建用户 `usr_53e8d9d8-ccf5-4a06-baba-735246634dce`，provider 为 `enterprise-dingtalk:d2f1e4fc-60b9-4706-bddb-56a47eacd61c`，预登记状态变为已消费。
- **暂停与恢复**：暂停连接后，已登录员工 `/api/v1/auth/me` 返回 401，访问受保护组织页面重定向到 `/login?returnTo=...`；恢复后重新登录解析到同一用户 ID 与同一 provider。管理端连接详情中的暂停、恢复按钮和确认弹窗均已操作验证。
- **秘密不泄漏**：Ego 检查页面 HTML、localStorage、sessionStorage、cookie 与连接详情 API 均不包含 AppSecret；服务端日志检查不包含 AppSecret、用户访问令牌、企业访问令牌或授权码。

截图与摘要保存在私有目录 `/home/ylhu16/skillhub-local-reports/dingtalk-login-matrix-evidence-20261216/`（`01-error-state.png` 至 `13-employee-relogin-after-resume.png`，未提交到 Git）。

## 自动化与回归（OpenSpec 5.1、5.2）

- **后端 PostgreSQL 16 全量测试**：`./mvnw -B test -Dskillhub.test.postgres.image=postgres:16-alpine`。`skillhub-app` 主测试 2517 项、0 失败、29 跳过；`isolated-otel-context` 61 项通过；`isolated-diagnostics` 10 项通过（单独补跑）；其他模块 47、940、658、32、43、79 项，合计 4387 项测试，0 失败、31 跳过。包含 V150 迁移、连接管理、身份核心、OIDC/LDAP/CAS/SAML/飞书企业登录、公共钉钉、本地登录、SCIM 用户/组、API Token、Namespace 授权相关测试。
- **PostgreSQL 17 定向回归**：使用 `postgres:17-alpine` 运行 `EnterpriseConnectionControllerIntegrationTest`、`EnterpriseIdentityUpgradeTest`、`EnterpriseLoginConfirmationControllerTest`、`EnterpriseLoginDiscoveryServiceTest`、`DingTalkLoginCallbackServiceTest`、`DingTalkLoginStartServiceTest`、`DingTalkSelfLinkOidcProofTest`，70 项通过，0 失败。
- **前端全量测试**：`pnpm run test`，350 个测试文件、2401 项测试通过；`pnpm run typecheck` 与 `pnpm run lint` 通过。因路由行号变化导致 `analytics-manifest.test.ts` 漂移，已运行 `node web/scripts/analytics-manifest.mjs --write` 更新 `docs/frontend-analytics-manifest.json` 后重跑通过。
- **OpenAPI 生成**：以 `SKILLHUB_DISCOVERY_ENABLED=true` 启动候选后端，确认 `/v3/api-docs` 暴露 9 个钉钉相关路径；重新生成 `web/src/api/generated/schema.d.ts` 后与候选后端一致，差异仅包含钉钉连接/绑定/登记/试登字段和协议枚举扩展。
- **严格 OpenSpec**：`openspec validate add-organization-dingtalk-login --strict` 通过。
- **部署预检**：`scripts/tests/validate-release-config-test.sh` 通过；`scripts/verify-release-bundle.sh compose.release.yml .env.release.example` 与 `scripts/check-release-env-parity.py` 通过。部署文档已补充 `SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED=true` 的绑定开关说明。
- **CLI 回归**：CLI 代码未修改；`cli/node_modules` 原本缺失，安装依赖后运行 `bun test` 超时，日志中可见与本次变更无关的既有安装清单测试失败（`install-service.test.ts`、`sync-command.test.ts`）。该项不作为本 PR 的阻断证据，但未完成完整 CLI 测试收口。

## 遗留项修复与复验（2026-12-16）

针对独立审查遗留项完成了以下修复，并在隔离 PostgreSQL 16、真实 Redis、候选后端与 Web 构建、本地钉钉参考服务和 Ego 浏览器上复验：

- **登录成功/绑定/拒绝审计与请求 ID**：新增 `DingTalkLoginAudit`，记录 `DINGTALK_FIRST_LOGIN_BOUND`、`DINGTALK_LOGIN_SUCCEEDED`、`DINGTALK_IDENTITY_LINKED`、`DINGTALK_LOGIN_REJECTED`、`DINGTALK_IDENTITY_LINK_REJECTED` 与 `DINGTALK_TRIAL_COMPLETED`，detail 仅包含结果分类、修订、脱敏主体预览和请求 ID。登录失败重定向携带 `enterpriseRequestId`，登录页显示本地化提示与请求标识。Ego 验证无效 `state`、非企业成员、缺失 `unionId`、超时和超大响应均显示请求标识且不建立会话；数据库审计记录包含全部拒绝分类、试登成功和首登成功记录，且不含密钥、授权码或访问令牌。
- **激活门禁**：钉钉连接启用前要求同一修订存在带脱敏主体的真实试登成功记录；实测仅完成 AppKey/AppSecret 探测后启用返回 409（`live DingTalk trial` 提示），完成 Ego 真实试登后管理页启用成功。
- **私网出站与回环**：将 OIDC 出站 DNS 策略提取为共享 `SkillHubOutboundDnsResolver`，钉钉协议客户端通过 Apache HttpClient 使用该解析器；未列入 `SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST` 的私网地址被拒绝，回环地址也必须显式列入该名单后才允许本地验证，并支持 `[::1]`。连接池增加 5 秒连接请求超时；企业令牌仅在钉钉返回令牌失效类错误码时淘汰，用户级成员拒绝不再触发缓存淘汰；凭据探测保留同一修订已记录的试登脱敏主体，避免覆盖真实试登结果。
- **输入与错误边界**：钉钉昵称限制 128 个码点并去掉控制/格式字符，头像仅保留 HTTPS 且不超过 512 字符；试登失败码白名单规范为 `DINGTALK_*` 或 `UNAVAILABLE`；企业访问令牌仅在令牌失效类错误码时淘汰缓存，用户级成员拒绝不会放大令牌请求。
- **自动化验证**：钉钉连接配置、协议客户端、共享 DNS 解析器、试登门禁、审计、登录起始/回调/自绑定、发现服务与飞书回归目标测试全部通过；前端类型检查、lint、路由与登录请求 ID 测试通过。Ego 截图保存在私有目录 `/home/ylhu16/skillhub-local-reports/dingtalk-followup-evidence-20261216/`。

## V150 约束简化与迁移兼容（2026-12-16）

V150 的 `ck_login_connection_revision_protocol_config` 仅保留结构性互斥约束 `num_nonnulls(...) = 1`，JSON object 类型、CAS/SAML 密钥绑定规则改为应用层 `LoginConnectionRevision` 校验。验证结果：

- `OrganizationDingTalkMigrationCompatibilityTest`：从 V149 携带 OIDC/LDAP/CAS/SAML/飞书代表数据升级到 V150 成功，已有数据与活跃修订保留；DingTalk 单配置可写入，空配置和多配置被拒绝；Flyway validate 通过。
- `LoginConnectionRevisionTest`：应用层拒绝空/多协议配置、CAS 带密钥绑定版本、SAML 缺少密钥绑定版本及非 JSON object 配置。
- `EnterpriseIdentityUpgradeTest`、`FlywayMigrationGuardrailTest` 与连接管理/登录回归目标测试通过。

## 仍需保留的限制

- OpenSpec 4.5 真实企业内部应用验收仍未完成：当前仅有个人钉钉账号，无企业内部应用凭据和真实企业成员范围。
- 本地 Ego 验证为单后端、参考服务环境，不等同真实企业试点、生产时钟偏差或混合版本滚动升级。
- 本机 CLI 完整测试因 `bun test` 超时未完成；CLI 代码未修改。
