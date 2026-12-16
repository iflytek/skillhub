# 组织 CAS 登录验证记录

本变更的实现与本地候选验证已随 #1216（CAS 登录、多节点撤权修复）和 #1218（部署预检）合并。记录区分真实开源上游、隔离参考环境与尚未覆盖的真实企业试点。

## 2026-12-08 本地候选验证（Apereo CAS 7.3.9 与 Casdoor 4.33.0）

环境：由候选提交构建的标准 release Compose 镜像，独立 PostgreSQL、Redis、Web 与后端；隔离组织 `pilot` 和测试账号；使用两个后端实例共享存储与代理下的 Web 子路径 `/skillhub/`。

真实上游覆盖（OpenSpec 5.1）：

- Apereo CAS 7.3.9：验证 CAS 2.0 XML、CAS 3.0 JSON、CAS 3.0 XML 和错误 Service；Service 注册使用连接专用回调路径。
- Casdoor 4.33.0：验证 CAS 3.0 真实浏览器绑定。Casdoor 普通成功响应附带的代理票据 IOU 按协议测试忽略，不作为身份或授权依据。
- 稳定标识按连接选择的 CAS 3.0 不可变属性验证；重复登录解析到同一平台账号与修订。

Ego 浏览器流程（OpenSpec 5.2）：

- 历史候选已验证：管理员创建 CAS 连接并探测、复制回调地址到上游注册、激活；管理员为待首登员工登记精确 CAS subject 并可撤销；员工从组织入口经 CAS 跳转、票证校验和 SkillHub 确认页完成首登；同一员工重复登录复用同一平台账号与成员；连接暂停后旧会话受保护访问返回 401，恢复后重新登录回到原账号与修订；关闭组织 CAS 数据面后不再提供 CAS 登录选项；Casdoor 本人绑定验证取消与确认成功两条路径。
- 最终提交 SHA 的本地双节点运行使用已绑定测试员工：暂停并恢复同一修订后，旧会话在登录节点与管理节点均被拒绝（401）；重新确认登录成功（200），用户与修订一致；本地退出后匿名访问受保护接口返回 401。该运行没有在新租户重做历史首登与绑定试点。
- 本地候选验证的截图、步骤和人工复核说明保存在私有验收报告（`issue456-cas` 预览报告）中，未提交到 Git。

## 2026-12-08 多节点撤权与部署预检

- 双节点（两个后端实例共享 PostgreSQL/Redis）验证 Apereo 与 Casdoor：暂停/恢复后旧会话均为 401，重新认证为 200 且用户与修订一致。跨节点时钟先后由定向测试固定值覆盖，浏览器双节点场景使用本地时钟。
- 最终候选提交的定向验证：Maven 57 项、标准 Compose 11 项及严格 OpenSpec 校验通过。
- 部署预检（#1218，Feature SHA `40e6b4962447eba67e4f889a485dedb0f8c4cdce`）：`scripts/validate-release-config.sh`、`compose.release.yml`、`.env.release.example`、Helm `server.enterpriseCas` 与模板校验、Kustomize `deploy/k8s/base` 与 Web 开关、`docs/09-deployment.md` §8.6 已覆盖。四个结构化配置用例通过：默认关闭、完整启用配置、非法主机/含空项组织名单被拒绝、启用 CAS 时 Helm 要求公共 HTTPS 地址。发布预览健康检查与认证冒烟通过。

## 自动化检查

- 协议与传输：`CasProtocolClientHttpIntegrationTest`、`CasProtocolClientTlsIntegrationTest`、`CasAccessPropertiesTest` 覆盖相同 Service、CAS 2.0 XML / CAS 3.0 JSON 和 XML、代理票据与代理链拒绝、Casdoor IOU 忽略、重定向不跟随、超时、超大/压缩响应、非法 XML 与重复键拒绝。
- 连接与迁移：`EnterpriseIdentityUpgradeTest`、`LoginConnectionSecretMigrationTest` 覆盖既有 OIDC/LDAP 修订读写、CAS 配置互斥、默认关闭和兼容回退边界。
- 回调、确认与绑定：`EnterpriseLoginConfirmationControllerTest`、`EnterpriseLoginConfirmationStoreIntegrationTest`、`EnterpriseLoginCallbackServiceTest`、`EnterpriseLoginStartServiceTest` 覆盖浏览器事务一次性消费、并发回调、跨实例、取消、过期和陈旧修订拒绝。
- 会话来源与撤权：会话来源守卫测试覆盖 CAS 来源失效、跨节点撤权标记与恢复后旧会话拒绝。
- 前端：`organization-cas-management.test.tsx`、`organization-cas-link.test.tsx` 及企业登录入口测试覆盖管理页、员工跳转、确认与错误状态；Web 类型检查、lint 与构建通过。

## 未覆盖

- 真实企业 CAS 租户或生产试点：现有验证使用隔离组织、测试账号和本地/预置上游；真实企业接入需要按实际 Service Registry、证书信任链和上游应用隔离另行验收。
- 生产时钟偏差、混合版本滚动升级和分布式集群（本次双节点为本地两实例共享存储）；标准 Compose 冒烟只验证一个拓扑。
- 完整浏览器控制台与页面异常的诊断门禁未采集；验证报告已明确该项仍待补。
