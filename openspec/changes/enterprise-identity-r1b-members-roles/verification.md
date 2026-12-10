# R1-B 成员与角色管理验收记录

本记录补齐 `tasks.md` 中「人工预览、PR 检查与合并决定单独记录；PR 合并不等于部署或启用」，并登记仍未完成的「提交对应的全栈本地镜像复测」。

## 候选与范围

| 项 | 值 |
|---|---|
| PR | [#1133](https://github.com/iflytek/skillhub/pull/1133) `feat(auth): add organization member and role administration` |
| 精确 head SHA | `57caec33a64534f384265d49c2ae381204bbbd51` |
| 合并提交 | `4e2b7d8f653a4cd8be607fc019b3babaae3316f2`（2026-11-24） |
| Base | `main` |
| 最终 diff | 40 files, +1,973 / −109（含重新生成的 `docs/frontend-analytics-manifest.json`） |
| 合并人 | `XiaoSeS` |

## PR 已记录的证据（引用 PR 正文原文）

- Maven 组织权限、平台组织和成员管理定向测试 22 项通过。
- 隔离 PostgreSQL 运行现有 Flyway 迁移后，15 项 `OrganizationController` 用例通过，覆盖并发重复添加、重复授权、并发撤权及审计失败回滚。
- Web 322 个测试文件、1,994 项通过；Typecheck、Lint、生产构建、OpenSpec 严格校验及 OpenAPI 重新生成比对通过。
- 「两轮独立前后端审查后，最终实现无待修的阻断或高优先级问题。」
- 「Windows 浏览器验证了当前前端的认证和成员页，预览连接既有本地后端。」

## 精确 SHA 的 CI

head `57caec33a` 的工作流全部 `success`，其中与本变更直接相关的：

| 工作流 | Run |
|---|---|
| PR Tests | `runs/45369696096` |
| PR E2E Tests | `runs/45369696228` |
| Security | `runs/45369696090` |
| RISC-V Images | `runs/45369695981` |
| backend-tests | `runs/45369695988` |

## 预览与评审记录

- 预览形态：Windows 浏览器 + 当前前端构建 + 既有本地后端；**不是**由该提交构建的全栈镜像。
- 评审：PR 正文记录两轮独立前后端审查，但 GitHub review 数为 0，仓库内当时没有留下独立评审记录；本文件只记录该事实，不追认为 GitHub 评审。
- 合并决定：由 `XiaoSeS` 在 head `57caec33a` 全部检查通过后合并为 `4e2b7d8f6`。

## 合并边界

- 本批次只启用平台内的组织成员与角色管理，不启用企业登录、目录同步或域名管理。
- 合并不代表已部署或已在任何环境启用；部署与灰度决定另行记录。

## 提交对应的全栈镜像复测（2026-12-10 补做）

在 `4e2b7d8f6` 的独立 worktree 上构建并运行全栈：

| 项 | 值 |
|---|---|
| Server 制品 | `skillhub-app-0.1.0.jar`，Maven `package`（该提交），SHA-256 `c26cf16b4df2168e16308da71905357ef17cca7bb8e36331babae40ebd1c25cd` |
| Server 镜像 | `skillhub-server:r1b1133`（`eclipse-temurin:21-jre-noble` + 该 jar；非仓库多阶段 Dockerfile） |
| Web 制品 | 该提交 `pnpm install --frozen-lockfile --offline` + `vite build` 的 `dist` |
| Web 镜像 | `skillhub-web:r1b1133`（`nginx:alpine` + dist + 同源 `/api` 反代到 server:8080） |
| 依赖 | `postgres:16-alpine`、`redis:7-alpine` |
| 入口 | `http://127.0.0.1:18080`（web）、`18081`（server actuator） |
| 证据 | `skillhub-local-reports/r1b-1133-stack/`（`app.jar.sha256`、`compose.yml`、`stack.env`、`verify.mjs`、`evidence-members.png`） |

浏览器（Windows Ego）执行结果：

| 步骤 | 结果 |
|---|---|
| 员工账号注册/登录 | 通过（UI 注册，`/auth/me` 返回 userId） |
| 退出并登录平台管理员 | 通过（`SUPER_ADMIN`） |
| 平台创建两个组织（admin 为 lab owner，员工为另一租户 owner） | 通过 |
| 成员页展示初始 owner | 通过 |
| 通过「添加成员」对话框加入员工账号 | 通过，列表出现该 userId，截图已留存 |
| 授予 `IDENTITY_ADMIN` / 撤销对应绑定 | 通过（200 / 200） |
| 撤销最后一名 `ORG_OWNER` | 被拒绝（409） |
| 以 lab owner 访问另一组织成员 | 被拒绝（403） |

运行中观察：

- 该提交启动要求 `SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET`，未设置时启动失败；已按部署要求注入随机值。
- 退出登录时浏览器 `fetch` 可能以 `TypeError: Failed to fetch` 结束，但随后 `/auth/me` 为 401，说明会话已失效、响应连接被关闭；本次以 `/auth/me` 状态判定退出成功。

结论：该提交对应的全栈镜像复测通过，`tasks.md` 该项可回勾。镜像由提交制品本地构建，不等同于发布流水线产出的多架构镜像。
