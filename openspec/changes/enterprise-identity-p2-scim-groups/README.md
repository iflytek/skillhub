# P2-A SCIM Groups 本地验收

在仓库根目录运行以下命令。测试使用 Testcontainers 的隔离 PostgreSQL，Spring 测试实例走随机本地端口，测试结束自动清理容器。

~~~sh
cd server
JDK_JAVA_OPTIONS=-XX:+EnableDynamicAgentLoading ./mvnw -pl skillhub-app -am \
  -Dtest=ScimGroupsIntegrationTest,ScimGroupsMigrationTest,DirectoryScimAppServiceTest,ScimBearerAuthenticationFilterTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
~~~

| 测试步骤 | 预期 |
|---|---|
| 在 V130 写入 P1 连接和 User，再迁移到 V136 | 数据保留，群组外部 ID 在连接内唯一，重复成员和跨组织边被拒绝 |
| 开启 Groups，查询发现接口，再创建同名群组并分页读取 | 两个发现接口均提供 Group，同名群组有不同 ID，过滤分页返回正确总数 |
| 改名后重放 POST，再带过期 ETag 删除 | POST 返回已改名的同一份资源，过期 ETag 返回 412，删除后的旧 POST 返回 409 |
| 创建 P1 User，使用其 SCIM ID 增减直接成员 | 未关联平台账号的 User 可同步，重复添加保留版本，非法成员使整个 PATCH 失败 |
| 使用第二条连接和另一组织的连接读取或引用资源 | 无法读取第一条连接的群组，不能引用其成员 |
| 管理员从组织页面暂停，再从同一条连接恢复同步 | 暂停期间原 bearer 返回 401，点击恢复后同一 bearer 恢复访问，群组和凭证版本保持不变 |
| 停用、恢复、删除 User，然后重新开启 Groups | 停用及恢复保留边，删除清除边并更新受影响群组版本，手工成员保持有效 |
| 构造相同 ETag 的并发修改，以及 Users DELETE 与 Groups PATCH 并发 | 条件更新只有一个成功，已删除 User 无残留成员边 |
| 验证超限请求、无 Content-Length 的 HTTP 请求及审计失败 | 请求以 SCIM 错误拒绝，审计失败时事务回滚 |

SCIM Group 和 PATCH 的字段见 [设计](design.md)。部署开关见 [部署指南](../../../docs/09-deployment.md#122-scim-groups-试点)。
