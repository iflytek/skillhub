## Implementation

- [x] 修正 owner 成员管理授权矩阵，保持连接与 Secret 权限独立。
- [x] 交付租户范围成员/角色列表和添加、授予、撤销 API，复用现有领域服务与审计。
- [x] 生成 OpenAPI 类型并交付最小组织管理页面；无权成员无操作入口。

## Verification

- [x] 覆盖 owner 初始化、自我授权、成员管理员边界、跨组织、最后 owner、重复命令、并发与审计回滚。
- [x] 后端定向测试与 PostgreSQL 回归、Web 全量测试与构建、OpenSpec 严格校验及 OpenAPI 生成类型比对通过。
- [x] 完成独立前后端 review、当前 `main` 基线同步、已登录组织成员页与登录回跳规则的回归检查。
- [x] 使用提交对应的全栈本地镜像复测认证与成员流程。2026-12-10 在 `4e2b7d8f6` 构建 server/web 镜像完成登录、成员、授权/撤权、最后 owner 与跨租户验证，见 [verification.md](./verification.md#提交对应的全栈镜像复测2026-12-10-补做)。
- [x] 人工预览、PR 检查与合并决定单独记录；PR 合并不等于部署或启用。见 [verification.md](./verification.md)（预览为当前前端 + 既有本地后端，非全栈镜像）。
