# 企业飞书登录连接设计

## 边界

```text
LoginConnection (authentication, adapter key "feishu")
  -> Feishu OAuth2 authorization code
  -> verified identity facts (open_id, tenant_key, profile)
  -> unified identity core (subject resolution, policy, binding, session)
  -> Organization membership and existing resource authorization
```

- 只做认证：不调用 SCIM/通讯录接口，不同步群组，不创建 Namespace 权限。
- 不复用公共 Provider 的 `identity_binding` 写入路径；企业连接走统一身份核心与 Organization 上下文。
- 公共飞书登录（#877）保持现状，二者不得共享连接 secret、会话来源或审计范围。

## 连接与修订模型

- 新增 `FeishuConnectionConfiguration`：`appId`、可选 `tenantKeys`（允许的 `tenant_key` 列表，单元素或空表示不限制）、可选端点覆盖（`authorizeUri`、`tokenUri`、`userInfoUri`，用于 Lark 国际版、私有网关或参考服务）；`appSecret` 只存密钥信封，不进入 JSON、响应、日志或审计 detail。
- `login_connection_revision` 新增 `feishu_config JSONB`，与 `typed_config/ldap_config/cas_config/saml_config` 互斥（`num_nonnulls(...) = 1`）；迁移为加法迁移，默认关闭，不修改既有行。
- 适配器键 `feishu`，`ConnectionKind.LOGIN`，`InteractionModel.REDIRECT`，capability 仅 `IDENTITY_ASSERTION`；`configSchemaVersion=1`，随版本冻结。
- revision 替换、并发发布、活动版本回滚沿用现有连接服务；secret 绑定版本随修订提升。

## 登录流程

1. 起点：`GET /api/v1/organizations/{organizationId}/enterprise/feishu/{publicHandle}/start`，由组织发现或组织链接生成。
2. 浏览器事务：复用现有企业浏览器事务存储（Redis）绑定组织、连接、修订、用途、回跳目标和浏览器证明；state 一次性、限时、跨节点可见。
3. 跳转：使用连接修订中的 `app_id`、精确 `redirect_uri` 与可选端点，向飞书 `authorize` 发起授权码请求；`redirect_uri` 必须与部署公开基址下的固定回调一致。
4. 回调：校验 state、事务归属、浏览器证明和用途后，用 `app_secret` 交换 token（POST JSON），再取 `user_info`。限制响应大小、超时与重试次数；token、code、原始响应不进入日志或审计。
5. 事实映射：
   - 主体：`open_id`，作用域为所属连接；缺失即拒绝，不以 `union_id`/`user_id` 静默回退。
   - 租户：`tenant_key` 必须匹配连接允许列表，否则拒绝并审计。
   - 邮箱：`enterprise_email` 优先，其次 `email`；**始终视为未验证**，不用于账号合并或接管。
   - 资料：`name`/`en_name` 用于显示名，不写入事件或日志中的外部主体原值。
6. 结果：交给统一身份核心完成预登记首登、已有账号绑定、组织成员准入和会话建立；失败不改变原会话与账号状态。

## 员工首登与本人绑定

- 首登：连接维护预登记的 `open_id` 清单（与 CAS/LDAP 相同的登记、撤销和认领语义），未登记主体不得自动建号入会。
- 已有账号：在已登录会话中发起，要求本地密码或原绑定组织 OIDC 的新鲜验证，再完成飞书认证和本人确认；确认页展示组织、连接修订与脱敏主体。
- 并发首登、重复确认、取消、过期、跨浏览器、换账号、连接暂停/停用和成员停用沿用统一身份核心的冲突与拒绝语义。

## 会话、撤权与审计

- 会话来源记录 `enterprise-feishu:{connectionId}`；`IdentitySessionOriginGuard` 识别该来源，并在连接暂停/撤权、组织停用、成员停用或账号停用时拒绝访问。
- 暂停连接立即阻止新登录；恢复需新登录。撤权不删除成员与审计，保留目录/登记事实。
- 审计动作：连接创建/修订/启用/暂停/停用、登录成功/拒绝、绑定成功/拒绝；detail 只含连接、修订、脱敏主体与请求 ID。

## 配置与部署

- 部署开关 `SKILLHUB_AUTH_ENTERPRISE_FEISHU_ENABLED`（默认 false）与组织白名单 `SKILLHUB_AUTH_ENTERPRISE_FEISHU_ALLOWED_ORGANIZATIONS`；公开基址、回调路径与现有企业登录共用。
- 参考服务验收：用本地固定响应服务模拟 Feishu `authorize`/`token`/`user_info` 端点，验证成功、错误 state、错误租户、缺失 `open_id`、重复回调、暂停连接和跨组织；真实飞书自建应用凭证用于发布前验收，不用模拟通过代替。

## 不采用的参考实现点

对照 Casdoor `idp/lark.go`（本机 checkout `45d3e714`）：

- 不采纳 `EmailVerified = email != ""`：飞书邮箱未由用户实时验证，不能据此自动合并账号。
- 不采纳 `union_id`/`user_id` 作为主体回退：主体变化必须通过显式别名迁移，不能静默绑定到另一账号。
- 不采纳把飞书 token 直接持久化为平台凭据；只保留必要的身份关联。

## 风险与回退

- 新迁移为加法；回退应用镜像前先暂停连接并确认旧版本可读取当前 schema。
- 端点覆盖只允许 HTTPS（参考服务在测试环境可用 HTTP 白名单），避免把企业凭据发往任意主机。
- 真实企业应用权限、可用范围与审核策略由客户管理员负责；SkillHub 只消费授权码结果。