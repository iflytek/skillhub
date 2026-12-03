# P2-A 目录群组设计

## 管理员如何使用

组织管理员沿用 P1 的目录连接。启用 Groups 后，外部身份平台先同步 Users，再用 SkillHub 返回的 User ID 同步群组成员。管理员可通过 SCIM 查询群组和成员，组织详情「身份接入」页的目录来源区负责管理连接，并标明 SCIM 接收上游推送。目录来源区和同页的登录连接区分别授权。目录管理员在上游调整人员归属，SkillHub 更新目录记录。将某个群组映射到 Namespace 或分配角色由 P3 另行配置。

```text
外部身份平台 → Directory Connection → SCIM Users / Groups
                                  → 目录用户、目录群组、直接成员关系

目录事实 → P3 显式映射规则 → 带来源的 Namespace 授权
```

## Casdoor 对照

本次核对本地 Casdoor 源码 `45d3e714f4bca00fc179d964bc5b3a4b57ce2f83`。

| Casdoor 源码 | 对 SkillHub 的参考 |
|---|---|
| [scim/group_handler.go](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/scim/group_handler.go) 将群组和成员操作收口到独立 Handler，并从组织范围查询资源。 | 独立 Groups 应用服务，复用已有 SCIM 鉴权，进一步隔离到同组织内的具体目录连接。 |
| [object/syncer_interface.go](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_interface.go) 以 OriginalGroup 和提供方接口隔离厂商数据。 | 接口层将请求转为目录事实。等实际加入第二种来源再提取共同接口。 |
| [object/syncer_group.go](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_group.go) 拉取后按名称比对，入站 Handler 在 User 上更新 groups。 | 群组名称可改也可能重复，SkillHub 使用稳定 ID 独立存储成员边，避免覆盖手工成员和其他连接的数据。 |

Casdoor 的入站 SCIM 已有 Groups Handler。本次读取的 [SCIM 拉取适配器](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_scim.go#L339) 的群组读取方法仍是占位实现。入站协议契约参考 [RFC 7643 §3.1、§4.2](https://www.rfc-editor.org/rfc/rfc7643.html#section-4.2) 和 [RFC 7644 §3](https://www.rfc-editor.org/rfc/rfc7644.html#section-3)。

## 数据与职责

- 目录群组由 SkillHub 签发不可变 ID，拥有组织、目录连接、可选的上游 `externalId`、显示名、版本和删除标记。提供 `externalId` 时在同一连接内唯一，一旦创建便保持稳定。没有 `externalId` 的 POST 每次创建资源，倡导支持重试的客户端传入稳定 ID。相同名字允许存在于相同或不同连接。
- 直接成员关系单独存储，每组每个 P1 SCIM User 只存一条边。成员引用使用 P1 返回的 membership ID，不依赖 `user_id`，因此在该人首次登录之前就能表示归属。数据库保证群组、连接和组织的结构一致以及边的唯一性。应用层复用 P1 的来源判断，确保被引用的 User 也属于同一连接。
- 群组删除保留 ID、来源坐标和生命周期元数据用于防止误复用，清理显示名及成员边。已见过的 `externalId` 不会被旧 POST 重新建组。用户停用时可保留其目录归属，供重新启用后恢复；用户 DELETE 时原子清理该用户的成员边。移除某组最后一个成员对 User 状态没有影响。
- 用持久化递增版本生成 Groups 的 ETag。响应版本来自已持久化的写入结果，避免照搬 P1 的时间戳精度问题。实际更新群组或成员集合才推进版本。用户 DELETE 导致的边清理也更新受影响群组的版本。
- 群组和成员变更、版本及审计在一个数据库事务内提交。第一版复用 Directory Connection 的数据库行锁，在同一连接内串行化 Groups 写入和相关 Users DELETE，统一先锁连接，再访问资源。读取使用分页和批量带回成员，避免逐组查询。集成测试使用达到默认上限的 1,000 人群组，观察同连接请求在 PostgreSQL 中等待行锁，以及解锁后的版本判断与成员完整性。试点再验证生产吞吐是否需要更细的锁。

## 协议与可观察行为

复用 P1 的 SCIM 路径、凭证、限额配置和错误格式。Groups 集合接受 `startIndex`、`count`（含只取总数的 `0`），初版过滤支持 `displayName eq` 与 `externalId eq`。按稳定 ID 执行数据库分页，列表可按标准 `excludedAttributes=members` 省略成员。

PATCH 支持改显示名和成员集合 add、replace、过滤 remove，并覆盖常见的无 path 对象写法。成员使用 `members[].value` 指向同连接的 User ID。客户端提供的引用 URL 不触发出站请求，嵌套 Group 引用明确拒绝。错误操作整批回滚，响应保留 SCIM 错误结构。接收写入前执行有界读取，包括没有 Content-Length 的请求。实现与持久化验证共同确认字段、成员数、操作数及分页上限。

成员移除支持 RFC 的过滤路径，也兼容 [Microsoft Entra provisioning 的数组写法](https://learn.microsoft.com/en-us/entra/identity/app-provisioning/use-scim-to-provision-users-and-groups)。在 `path: "members"` 上携带数组时，仅移除数组中的成员。省略 `value` 才清空成员。显式空数组为无变更，其他类型返回 SCIM 错误。

独立的 Groups 开关默认关闭。开启需要 P1 目录总开关、组织 allowlist、活跃连接和本连接 bearer。发现接口按同一可用状态发布 Group 类型和 Schema。回退时关闭 Groups 入口，保留数据，不改已发布迁移。Users 接口继续可用，Users DELETE 仍须清理相应的群组边，防止重新启用后读到陈旧成员。

## 下一批边界

- **P2-B 对账。** 确定首个实际来源后，再定义全量快照的完成标志，增量事件的游标、水位及补偿路径。分页中断或部分来源失败期间，禁止以缺失为由删除旧目录事实。嵌套组及部门树在确认来源需求后单独决定。
- **P3 Namespace 授权。** 消费已验证的群组与直接成员关系，由组织显式设置规则和可撤回的来源授权。手工成员和授权的生命周期保持独立。
- **P4 厂商目录连接器。** 逐个验证飞书、钉钉、企业微信或 LDAP 的稳定对象 ID、分页及重放语义。SCIM 入站与这些出站连接可共享目录事实模型，接入凭证和运行步骤各自独立。

## 验收重点

用同组织双连接、跨组织连接和仅手工添加的成员作为对照数据。验证正常路径、重放、改名、分批分页、版本冲突、拒绝错误成员引用、整批回滚和删除后保留数据。验收沿用隔离 PostgreSQL 和本地 HTTP 客户端，先完成本地端到端，再单独安排厂商联调。P1 的验收记录可作为运行方法参考；它不能替代本批回归。
