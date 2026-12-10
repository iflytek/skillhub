## 1. 目录群组和成员关系

- [x] 1.1 核对最新主线的 Flyway 号段。新增群组和成员关系表，验证从 P1 升级保留既有连接和 Users 数据。
- [x] 1.2 实现连接限定的群组读写、稳定 ID、可选 externalId、版本与删除标记。
- [x] 1.3 实现直接成员集合与 Users DELETE 的原子联动，覆盖重复、竞态、非法成员和审计失败时的回滚。

## 2. SCIM 接口和配置

- [x] 2.1 接入 Groups CRUD、过滤分页、字段排除及发现入口，处理常见 PATCH 写法和 SCIM 错误。
- [x] 2.2 接入独立默认关闭的 Groups 开关、P1 allowlist 与活跃连接校验。验证关闭 Groups 后 Users 仍工作，Users DELETE 仍清理保留的群组数据。
- [x] 2.3 验证有界读入、成员数、操作数和分页上限，根据受影响的公开路由更新 OpenAPI 及部署说明。

## 3. 分层验收

- [x] 3.1 运行 Group 领域与 HTTP 测试，覆盖无 externalId、同名、改名、重放、条件请求、成员事务和错误返回。
- [x] 3.2 在 PostgreSQL 验证迁移、唯一性、分页、同连接写入竞争与跨连接隔离，核对变更后的有效版本和审计。
- [x] 3.3 用隔离组织和同组织第二条连接完成 Users → Groups 端到端流程，验证删除、回放、停用后恢复、手工授权保留及数据面关闭。
- [x] 3.4 运行完整受影响回归、严格 OpenSpec 校验和 OpenAPI 检查，记录结果、环境、清理范围及厂商尚未联调的边界。

## 4. Directory console regression

- [x] 4.1 Verify the directory source setup, one-time credential display, permission gates and pause/resume in the updated organization console. Passed with frontend regression tests and browser verification against an isolated local API fixture.
- [x] 4.2 Verify that SCIM source setup and connection state remain available under Identity Access with directory permissions, including legacy directory links. Verified in frontend tests and Windows Chrome against an isolated local API fixture.
