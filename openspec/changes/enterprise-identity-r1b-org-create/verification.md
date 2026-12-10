# R1-B 组织创建切片验收记录

本记录补齐 `tasks.md` 最后一项「核对 PR 最终 diff、敏感信息、精确 SHA 与预览环境；完成评审和合并前验收」。

## 候选与范围

| 项 | 值 |
|---|---|
| PR | [#902](https://github.com/iflytek/skillhub/pull/902) `feat(auth): add organization creation control plane slice` |
| 精确 head SHA | `17273bb6ca3dff384e1d6b649c5e443b0e072ba1` |
| 合并提交 | `455cbb5ba5e3356030b4b66e24e4de8334cd926e`（2026-09-24） |
| Base | `main` |
| 最终 diff | 19 files, +610 / −6 |
| 合并人 | `XiaoSeS` |

最终 diff 组成：平台级 `POST /api/v1/admin/organizations`、创建请求/响应 DTO、`PlatformOrganizationCreateAppService`（组织 + 手工成员 + `ORG_OWNER` 绑定 + 审计同一事务）、三份本地化消息、265 行控制器集成测试、`AuditLog` 工厂与 `AuditLogService` 入口、生成的 OpenAPI 类型与 OpenSpec 文档。

## 核对结果

| 检查 | 命令 | 结果 |
|---|---|---|
| 最终 diff 范围 | `git diff --stat 455cbb5ba^1 455cbb5ba` | 19 files, +610/−6，均在上述范围内 |
| 敏感信息扫描（diff） | `git diff 455cbb5ba^1 455cbb5ba \| rg -ni 'AKIA[0-9A-Z]{16}\|BEGIN (RSA\|EC\|OPENSSH) PRIVATE KEY\|(password\|secret\|token\|api[_-]?key)\s*[:=]\s*["'"'"']?[A-Za-z0-9_\-/+=]{16,}'` | 无匹配；扫描仅覆盖该 PR diff，不是全仓库历史扫描 |
| 精确 SHA 的 CI | head `17273bb6c` 的工作流 | PR Tests、PR E2E Tests、RISC-V Images、Security 全部 `success`：`runs/35971335233`、`runs/35971335234`、`runs/35971335268`、`runs/35971335283` |
| 预览环境 | — | **未启动**。PR 正文明确「make staging NOT RUN locally」，以同 head 的 CI E2E（Real Services）作为全栈门禁；这是与任务原文「预览环境」的已知偏差 |
| 独立评审 | 本文档评审段 | GitHub review 数为 0；PR 正文记录组织/OIDC 边界决定。本次补做一次 diff 评审（见下），不追溯为当时的人工评审 |

## 本次补做的 diff 评审

- `PlatformOrganizationController`：`@PreAuthorize("hasRole('SUPER_ADMIN')")`，actor 取自认证主体，不接受请求体传 actor。
- `PlatformOrganizationCreateAppService`：`@Transactional`；校验 owner 存在、`ACTIVE`、非系统账号、未合并；slug 冲突返回领域冲突；组织、成员、`ORG_OWNER`、审计同事务写入；`recordRoleBindingChange` 提升 `authorityVersion`。
- 测试覆盖：成功创建、非 SUPER_ADMIN、owner 不存在/停用/系统/已合并、重复 slug、审计失败四类写入回滚。
- 观察（不阻塞，未在本次修改）：slug 唯一性为「先查后写」，并发创建同 slug 会落到数据库唯一约束，表现为通用错误而非 409。记录待后续切片处理。

## 回退与部署边界

- 无新增迁移；复用 V61 schema。
- 仅新增平台管理员 API，未启用企业登录、目录同步或成员管理 UI；合并与本次记录均不代表已部署或已启用。