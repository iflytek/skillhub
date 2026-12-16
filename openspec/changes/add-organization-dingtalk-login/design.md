# 企业钉钉登录连接设计

## 边界

```text
LoginConnection (authentication, adapter key "dingtalk")
  -> DingTalk OAuth2 authorization code (login.dingtalk.com)
  -> token exchange + user info (api.dingtalk.com)
  -> enterprise membership verification (corp token + topapi/user/getbyunionid)
  -> verified identity facts (unionId, display profile; unverified email/mobile)
  -> unified identity core (subject resolution, policy, binding, session)
  -> Organization membership and existing resource authorization
```

- 只做认证：不调用钉钉通讯录列表接口，不同步部门或群组，不创建 Namespace 权限。
- 不复用公共钉钉登录的 `OAUTH2_DINGTALK_*` 配置、`identity_binding` 写入路径或会话来源；企业连接走统一身份核心与 Organization 上下文。
- 公共钉钉登录保持现状，二者不得共享连接 secret、会话来源或审计范围。企业适配器键为 `dingtalk`，与公共注册 id 同名但分属不同模型。

## 连接与修订模型

- 新增非敏感配置 `DingTalkConnectionConfiguration`：`appKey`（企业内部应用 AppKey）、可选端点覆盖（`authorizeUri`、`tokenUri`、`userInfoUri`、`corpTokenUri`、`corpMemberUri`，用于钉钉国际/私有网关或参考服务）、`appSecret` 只进入现有密钥信封，不进入修订 JSON、响应、日志或审计 detail。
- `DingTalkConnectionConfiguration` 校验 `appKey` 非空且格式受限；端点默认指向钉钉云服务（`https://login.dingtalk.com`、`https://api.dingtalk.com`、`https://oapi.dingtalk.com`），覆盖值只允许 HTTPS，回环测试地址例外（与飞书连接相同规则），且不允许用户信息、fragment 或查询串。
- `login_connection_revision` 新增 `dingtalk_config JSONB`，与 `typed_config`、`ldap_config`、`cas_config`、`saml_config`、`feishu_config` 互斥（`num_nonnulls(...) = 1`）；迁移为加法迁移，默认关闭，不修改既有行。
- 适配器声明：适配器键 `dingtalk`，`ConnectionKind.LOGIN`，`InteractionModel.REDIRECT`，能力仅 `IDENTITY_ASSERTION`；`configSchemaVersion=1` 随修订冻结。
- revision 替换、并发发布、活动版本回滚、暂停/恢复/停用、权限检查和审计沿用现有连接服务；secret 绑定版本随修订提升，轮换后旧修订不可用。连接归属只由组织管理员创建，不回写现有 OIDC/LDAP/CAS/SAML/飞书修订。

## 登录流程

1. 起点：`GET /api/v1/auth/enterprise/{publicHandle}/start`，由组织链接或登录发现生成；发现项协议为 `DINGTALK`，仅在连接活动且修订有效时返回。
2. 浏览器事务：复用现有企业浏览器事务存储（Redis），绑定组织、连接、修订、用途、回跳目标和浏览器证明；`state` 一次性、5 分钟过期、原子消费、跨节点可见。另一标签页、另一浏览器或另一组织的事务互不影响。
3. 跳转：以连接修订的 `appKey`、公开基址下的固定回调 `https://<base>/api/v1/auth/enterprise/{publicHandle}/callback` 构造钉钉授权地址 `https://login.dingtalk.com/oauth2/auth`，参数为 `client_id`、`redirect_uri`、`response_type=code`、`scope=openid`、`state`。不把注册声明为 OIDC 客户端，避免触发 Spring OIDC 的 nonce/id_token 流程（沿用公共钉钉适配器 `DingTalkAuthorizationRequestCustomizer` 的处理）。
4. 回调：校验 `state`、事务归属、浏览器证明与用途后原子消费；用 `appSecret` 向 `POST https://api.dingtalk.com/v1.0/oauth2/userAccessToken` 发送 JSON `{clientId, clientSecret, code, grantType:"authorization_code"}` 换取访问令牌；再以 `GET https://api.dingtalk.com/v1.0/contact/users/me` 携带请求头 `x-acs-dingtalk-access-token` 读取用户信息。
5. 企业成员校验：回调内用 `appKey`/`appSecret` 向 `POST https://api.dingtalk.com/v1.0/oauth2/accessToken` 获取企业访问令牌，再向 `POST https://oapi.dingtalk.com/topapi/user/getbyunionid` 提交 `{unionid}` 获取企业内 `userid`；返回 `60121`（该用户不属于当前企业）或其他非成功结果时拒绝登录。企业访问令牌只允许在服务端进程内按连接修订短时缓存（到期前失效，修订或凭据变化时丢弃），不持久化、不进入会话或日志。成员查询证明当前 `unionId` 属于该应用所属企业；不把企业目录字段作为登录身份事实。
6. 身份事实：
   - 主体：`unionId`，作用域为所属组织、连接与不可变身份域；缺失、为空或多值即拒绝。`openId`（应用内）和 `userId`（企业内）不作为回退，也不参与账号关联。
   - 展示：`nick` 仅用于员工确认页显示名；`avatarUrl` 可映射为头像。`email`、企业邮箱与 `mobile` 只作为上游展示资料，**始终视为未验证**，不用于账号合并或接管。
   - 身份域 authority：以 `appKey` 固定 URI（`https://api.dingtalk.com/apps/{appKey}`），端点覆盖不改变 authority，避免更换网关或修订误指其他身份域。
7. 结果：交给统一身份核心完成预登记首登、已有账号绑定、组织成员准入和会话建立；任一步失败不改变原会话与账号状态。

## 员工首登与本人绑定

- 首登：连接维护预登记的 `unionId` 清单（与飞书/CAS/LDAP 相同的登记、撤销、认领语义），未登记主体不得自动建号入会；可逐人为尚无平台账号的员工创建待首登成员及预授权。登记、认领和撤销在事务内校验活动修订、成员归属和并发竞争。
- 已有账号：在已登录会话内发起，要求本地密码或原绑定组织 OIDC 的新鲜验证，再完成钉钉认证与本人确认（确认页展示组织、修订与脱敏主体）。取消、过期、跨浏览器、换账号、连接暂停/停用、修订变化与成员停用沿用统一身份核心的冲突与拒绝语义。
- 绑定冲突、重复确认和同一身份被其他账号占用时拒绝，不替换已有绑定。

## 会话、撤权与审计

- 会话来源记录 `enterprise-dingtalk:{connectionId}`；`IdentitySessionOriginGuard` 识别该来源，并把钉钉连接纳入企业会话来源快照/撤权标记（与 CAS 的多节点暂停-恢复语义一致）：签发时在连接锁内记录当前撤权标记，访问时比较该标记，避免节点时钟差异或暂停后恢复让旧会话复活。
- 暂停/停用连接、移出组织白名单、关闭企业登录开关、停用组织/成员/账号或撤销绑定时，受影响的钉钉企业会话在受保护访问时被拒绝；已有 LDAP/CAS/飞书企业登录、公共钉钉登录与本地会话按各自状态处理。
- 审计动作：连接创建/修订/探测/启用/暂停/停用、首登登记与撤销、登录成功/拒绝、本人绑定成功/拒绝；detail 只含组织、连接、修订、结果分类、脱敏主体与请求 ID。不写入授权码、访问令牌、企业令牌、`state`、原始上游响应或完整身份属性。
- 钉钉登录不产生 OIDC 默认团队入会证据，也不改变 Namespace 授权。

## 部署、配置与参考服务

- 与飞书企业连接一致，钉钉连接复用现有企业 OAuth2 登录开关与回调基址：`SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED`、`SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST`、`SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI`，以及 Web 构建开关 `SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED`（`Protocol.DINGTALK` 仅在开关和发现结果同时允许时展示）。不新增独立的 `SKILLHUB_AUTH_ENTERPRISE_DINGTALK_*` 开关；如未来需要独立灰度，另行变更。
- 企业连接需要身份核心 `ACTIVE` 模式；默认关闭，未列入组织白名单的组织不会展示或接受钉钉登录。
- 参考服务验收：本地固定响应服务模拟 `authorize`、`token`、`userinfo`、企业令牌和成员查询端点，通过连接端点覆盖指向回环地址，验证成功、错误 `state`、重复回调、非企业成员（`60121`）、缺失 `unionId`、超大响应、不可信 TLS、秘密不泄漏、暂停与恢复。真实企业内部应用凭据（`appKey`/`appSecret`）和真实企业成员范围作为发布前验收，不以模拟通过代替真实接入通过。

## 参考实现取舍（Casdoor `45d3e714`）

参考 `idp/dingtalk.go` 与 `object/syncer_dingtalk.go`：

- 采纳：`unionId` 作为稳定主体；授权码换令牌使用 JSON 请求体；用户信息使用 `x-acs-dingtalk-access-token` 请求头；企业访问令牌 + `topapi/user/getbyunionid` 校验企业成员身份（`60121` 表示非本企业用户）；部门 ID 作为目录组名、用户分页遍历和部门列表的同步方式留作后续目录连接器参考。
- 不采纳：Casdoor 的 `EmailVerified = email != ""`（以及企业邮箱相等时的 `EmailVerified = ...`）——钉钉邮箱和手机号由企业管理员导入，不能证明用户控制该地址，SkillHub 始终视为未验证；Casdoor `UserInfo.Id = openId` 的用法——SkillHub 以 `unionId` 为唯一主体，不回退 `openId`/`userId`；不把钉钉 access token、企业 access token 持久化为平台凭据；登录路径不调用通讯录枚举接口（`topapi/user/listsimple` 等），避免把目录同步耦合到认证；不采用企业资料覆盖（`org_email`/`mobile`/`title`）作为登录身份字段，后续目录连接器可按需消费这些资料。

## 风险与回退

| 风险 | 处理 |
| --- | --- |
| 企业成员查询增加登录延迟或受频率限制 | 企业访问令牌按修订短时缓存；设置连接/读取/总超时与单次尝试；失败给出可操作诊断，不重试已提交授权码。 |
| 配置错指向其他企业的应用 | 管理员仅在本组织连接内配置 `appKey`/`appSecret`；成功探测后仍需真实企业成员登录确认；审计记录连接、修订与结果。 |
| 端点覆盖被滥用为 SSRF | 覆盖端点只允许 HTTPS（回环测试例外），拒绝用户信息/查询串/fragment；默认使用钉钉公网端点；部署方网络策略限制出站。 |
| 旧会话在暂停恢复后仍有效 | 会话来源快照记录连接撤权标记并在受保护访问比较；双节点测试覆盖暂停、恢复与重新登录。 |
| 迁移或降级兼容 | `dingtalk_config` 为加法列，互不干扰原有 OIDC/LDAP/CAS/SAML/飞书修订；降级到不支持钉钉配置的旧镜像前先暂停连接、验证备份与隔离会话策略。 |

## Migration Plan

1. 新增加法迁移为 `login_connection_revision` 添加 `dingtalk_config` 列并扩展互斥约束，旧行保持不变；用含既有 OIDC/LDAP/CAS/SAML/飞书修订、绑定和会话的隔离数据库验证升级与回退读取。
2. 部署方保持功能关闭；配置组织白名单、回调基址与身份核心 `ACTIVE` 后，在隔离组织创建钉钉连接、注册回调地址（与公开基址一致）、完成探测并激活。
3. 管理员登记首批员工的 `unionId`，员工从组织入口完成首登；核对同一员工重复登录、暂停/恢复、本地退出和撤权。
4. 停用时暂停连接或关闭企业登录开关，受影响会话在下一次受保护访问被拒绝；保留连接修订、绑定和审计数据。

## References

- Casdoor 本机参考实现 `45d3e714f4bca00fc179d964bc5b3a4b57ce2f83`：`idp/dingtalk.go`（授权码、用户信息、企业成员与资料）、`object/syncer_dingtalk.go`（部门/用户同步参考，不在本变更实现范围内）。
- SkillHub 现有公共钉钉适配器：`DingTalkOAuth2UserService`、`DingTalkTokenResponseClient`、`DingTalkClaimsExtractor`、`DingTalkAuthorizationRequestCustomizer`（`unionId` 主体、JSON token exchange、`x-acs-dingtalk-access-token`、`openid` scope 处理）。
- 同类企业连接规范：[企业飞书登录](../add-organization-feishu-login/specs/enterprise-feishu-login/spec.md)、[组织 CAS 登录](../add-organization-cas-login/specs/enterprise-cas-login/spec.md)、[企业 LDAP 登录](../add-enterprise-ldap-login/specs/enterprise-ldap-login/spec.md)。
- 钉钉开放平台文档（企业应用 OAuth2 授权码、用户信息、企业访问令牌与成员查询）作为实现时核对依据；本文不复制厂商私有响应正文。
