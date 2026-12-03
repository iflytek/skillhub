## 1. 飞书来源验证

- [x] 1.1 用隔离企业自建应用与普通用户组验证可授权范围、组读取、直接成员、稳定 ID 和分页。记录真实字段和权限，以脱敏的模拟响应补齐错误及多页用例。
- [x] 1.2 核对 SCIM 连接与飞书来源的独立写入归属、凭证与权限边界，确认 schema 和回退方案。

## 2. 对账与管理流程

- [x] 2.1 实现飞书只读适配器、受限的连接测试、完整分页和读取错误处理。
- [x] 2.2 实现差异预览、按来源写入、过期或重复应用处理及可审计的运行历史。
- [x] 2.3 实现组织内配置、测试连接、发起对账、预览、确认及失败重试页面，复用现有权限与状态组件。

## 3. 完整验收

- [x] 3.1 验证分页失败、授权缩小、并发、重放、跨连接隔离、来源内组员移出与手工数据保留。
- [x] 3.2 使用真实飞书测试组完成加入、改名、移出等变更对账，通过 Ego 从页面独立完成交互并核对实际写入。连接测试、首次预览、确认应用、成员新增、改名、移出和数据库读回均已完成。
- [x] 3.3 重跑 P2-A SCIM、前端、迁移、OpenAPI 和 OpenSpec，验证 Compose 配置在隔离容器内实际生效。
- [x] 3.4 整理两个阶段在同一候选分支的差异、测试矩阵、截图、厂商范围与剩余验收。

## 4. Directory console regression

- [x] 4.1 Verify source setup, single review action, grouped changes, independent run history, expired preview, and read-only behavior in the updated organization console. Passed with frontend regression tests and browser verification against an isolated local API fixture.
- [x] 4.2 Repeat the administrator flow against a real Feishu test group with the updated console. Record separately from fixture-based browser verification. Completed in Ego Space 37 against the real tenant: test-read, ADD 7, UPDATE 1, REMOVE membership 1, NO_CHANGES; upstream verified by Feishu API after each change and database/audit read back.
- [x] 4.3 Verify that the Identity Access page shows permitted connection categories together, and verify Feishu source-scoped history and legacy deep links. Verified with focused frontend tests and Windows Chrome using isolated local fixtures.
