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

## 仍未完成：提交对应的全栈本地镜像复测

PR 正文明确「提交对应的全栈镜像验收留待合并前完成」，合并前未执行；本文件登记为待补。

完成条件（补齐后在此追加结果并回勾 `tasks.md` 对应项）：

1. 用 `4e2b7d8f6` 构建 server/web 镜像（同一提交，不使用当前工作区）。
2. 启动 PostgreSQL、Redis、server、web 全栈，使用该提交的模板。
3. 浏览器验证：登录、我的组织、添加成员、授权与撤权、最后一名 owner 保护、跨组织拒绝。
4. 记录镜像标签、命令、HTTP 结果、截图位置与失败项；不足项保持未勾选。