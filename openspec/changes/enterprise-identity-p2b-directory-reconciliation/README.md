# enterprise-identity-p2b-directory-reconciliation

飞书通讯录试点与可预览的目录对账

## 主线复验

联合候选在主线 `e76cdcb59` 上复跑了 SCIM Groups 和飞书目录对账的 PostgreSQL 集成、V132（飞书对账）/ V133（SCIM Groups）迁移、组织 OIDC 连接与确认回归。运行中的 Spring 应用重新生成了 OpenAPI，前端全量测试、类型检查、lint、生产构建和两份 OpenSpec 严格校验通过。

Windows Chrome 通过 Ego 验证了「身份接入」同时展示登录连接和目录来源、飞书预览确认后进入该来源的运行记录、飞书与 SCIM 暂停后可恢复，以及只读用户看不到写操作。浏览器使用本地夹具。旧界面的真实飞书成员新增、改名和移出已有历史验收。当前界面连接真实飞书的完整流程仍由任务 4.2 追踪。
