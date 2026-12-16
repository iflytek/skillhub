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

## 独立审查与剩余风险

独立审查（reviewer，基线与候选 diff 已核对）确认了实现主路径，但提出以下未在本 PR 中全部解决的项，需要在合并或真实试点前评估：

- **登录拒绝审计与页面诊断**：规范要求协议拒绝记录脱敏审计，并在页面显示本地化原因分类与请求 ID；当前钉钉回调失败仍统一重定向到 `/login?enterpriseError=unavailable`，仅试登写入探测记录，未写独立登录拒绝审计或请求 ID。此为规范与实现的已知缺口。
- **端点覆盖与私网**：当前允许管理员配置任意 HTTPS 端点（回环 HTTP 例外），与飞书连接相同；规范允许 HTTPS，但未额外限制私网地址，存在组织管理员借探测错误作为可达性探测的风险。部署方需限制出站网络。
- **激活门禁语义**：规范要求“真实登录探测成功后显式启用”；当前连接管理中的凭据探测（`verifyAppCredentials`）与实时试登（记录脱敏 `unionId`）分别存在，激活检查接受成功探测。若试点要求必须先完成实时试登，应进一步收紧激活门禁。
- **输入与错误边界**：钉钉 `nick`、`avatarUrl` 直接透传，超长值会在统一身份关联时失败；试登失败码来自异常消息（有长度限制但未做白名单）；企业令牌缓存对拒绝成员查询不主动淘汰，且缓存项按修订保留至 TTL；`::1` 回环主机条目在 `URI.getHost()` 下不可达。这些属于边界加固项。
- **验证覆盖**：本次浏览器矩阵使用单个后端实例与本地参考服务，未做真实企业应用、生产时钟偏差、混合版本滚动升级或分布式集群演练；真实企业验收（OpenSpec 4.5）因当前仅有个人钉钉账号、无企业内部应用和成员凭据而保持未完成。

## 未完成项

- OpenSpec 4.5：真实企业内部应用凭据、稳定 `unionId`、回调注册与限制的发布前验收未执行。
- 上述独立审查中的审计/请求 ID 与边界加固项未在本次变更中全部实现。
