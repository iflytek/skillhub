# R1-C 本地验收记录

## 自动化回归

- `skillhub-auth` 身份核心回归：58 tests passed。
- `skillhub-app` 认证、Device Flow、Token、Provider wiring、企业 callback 和过滤器回归：46 tests passed。
- Web 组织登录入口、登录页、API client、analytics manifest：41 tests passed。
- Web `typecheck`、`lint`、`build` passed。
- `openspec validate enterprise-identity-r1c-oidc-login --strict` passed。

## 隔离 Keycloak 浏览器验收

实验室使用一次性 Compose project `skillhub-identity-lab-r1c`，包含 PostgreSQL、Valkey、CoreDNS、SkillHub、Keycloak 和 Caddy；SkillHub 镜像由当前分支本地构建。

已通过：

- OIDC discovery 和授权码跳转；
- 首次预授权绑定、重复登录和 Session Origin；
- 禁用上游用户拒绝；
- 跨组织未预授权拒绝；
- 浏览器退出后 `/api/v1/auth/me` 返回 401；
- 浏览器登录后暂停连接，旧企业会话立即返回 401；
- 日志脱敏检查通过。

验收完成后执行精确 `lab.sh reset oidc-real skillhub-identity-lab-r1c`，删除容器、卷、网络和临时状态。工作区未保留测试账号、Token 或 Cookie。

## 发布门禁

本地默认关闭、试点 allowlist 和日志脱敏已验证。本轮按用户要求使用一次性模拟数据完成门禁演练：`python3 validate_pilot_gate.py` 输出 `R1-C simulated pilot gate: passed`。模拟组织为 `sim-acme-r1c`，观察窗口为 24 小时。

3.3b 仅代表模拟门禁通过；真实外部试点仍未执行，不得据此部署生产或替代真实业务负责人确认。

## 账号确认页验证

- 67 项定向后端测试通过，覆盖确认写入前的权限重检、真实 Redis 确认记录过期和并发消费、Spring Security CSRF 和 PostgreSQL 连接版本锁。
- 94 项定向前端测试通过，Web 类型检查、定向 ESLint、前后端构建、基于运行中后端生成的 OpenAPI 类型和 OpenSpec 严格校验通过。
- 本地 Keycloak 与 Windows Chrome 通过 Ego 验证了已有 SSO 会话仍需在 SkillHub 确认、取消后保持未登录、换账号返回认证页、继续后以正确账号回到原页面。
- 用隔离的首次登录样本验证了取消后预授权仍有效、未产生身份绑定，继续后只建立一个身份绑定。另验证缺少 CSRF 或浏览器绑定时拒绝请求、确认动作不可重放。
- 子路径已验证服务端重定向及 Cookie 路径，完整子路径浏览器链路和实际企业身份平台留待对应部署验收。

## 员工自助绑定验证

- 74 项定向后端测试通过。另有 2 项 PostgreSQL 并发验证通过，确认成员撤权会等待绑定事务释放成员锁，失效证明不能依赖已缓存的成员对象继续绑定。冲突、连接版本变化、账号停用、成员授权变化、证明过期和重放的拒绝行为由自动化测试覆盖。
- 7 个 Web 测试文件共 89 项通过。Web 全量 lint、类型检查和生产构建通过。运行中后端的 OpenAPI 生成结果与 Web 类型一致，前端事件清单和 OpenSpec 严格校验通过。
- 使用最终本地构建及隔离 Keycloak 执行 HTTP 首绑流程。错误密码、缺少 CSRF、跨会话和重放均被拒绝，取消和换账号均未产生绑定。确认后仅写入一条身份绑定和一条审计事件，未增加首登预授权或变更成员关系、角色和 Namespace 权限。重复绑定没有额外写入，退出后使用常规组织登录进入同一平台账号。
- 在最终本地构建上用 Windows Chrome 和 Ego 复验已绑定员工的流程。普通成员打开「绑定企业账号」，验证 SkillHub 密码，在 Keycloak 重新认证并在 SkillHub 显式确认，返回「我的组织」后原会话仍有效。
- 真实企业 IdP、子路径浏览器端到端和混合版本滚动部署未在本轮执行。开关默认关闭，实际开启前需确认部署版本一致及目标 IdP 支持重新认证并在签名的 ID Token 中返回可用的 `auth_time`。

### 自助绑定主线复验

- 候选同步到主线 `e76cdcb59`。99 项定向后端测试和 93 项 Web 测试通过，Web 类型检查、lint、生产构建、OpenAPI 生成和 OpenSpec 严格校验通过。
- 以本地候选容器、独立 PostgreSQL、Redis 和 Keycloak 验证组织列表的资格随运行状态变化。自助绑定默认关闭时，组织登录仍可发现已启用的连接，组织列表隐藏绑定入口。
- 开启后在 Windows Chrome 经 Ego 用独立未绑定成员完成首绑。另一 HTTP 样本验证了取消、换账号、错误密码、跨会话、重放、单条绑定与审计、幂等和退出后进入同一平台账号。
- 暂停连接后，已建立的企业会话返回 401，个人会话查询不到自助绑定资格，身份绑定保留。恢复活跃版本后连接可用。
