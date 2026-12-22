# skillhub API 设计

## 0. 标识类型约束

- 所有 API 中出现的用户标识一律为 `string`。
- 该约束覆盖路径参数、query 参数、请求体字段、响应 DTO 字段，以及统一响应结构中的业务数据内容。
- 任何旧草案中的整型用户标识写法都已失效，前后端正式契约只允许字符串用户标识。

## 1. 响应结构规范

除文件下载、文件内容读取这类二进制流接口外，所有 JSON API 必须统一使用以下成功响应结构：

```json
{
  "code": 0,
  "msg": "成功",
  "data": {},
  "timestamp": "2026-03-12T06:00:00Z",
  "requestId": "req-123"
}
```

约束如下：

- `code`：成功时固定为 `0`；失败时固定为 HTTP 状态码，例如 `400`、`401`、`403`、`500`。
- `msg`：返回给调用方的用户可读提示文案，必须通过 Spring Boot `MessageSource` + i18n 机制生成，禁止在 controller 中硬编码。
- `msg` 的 locale 必须在响应封装层或全局异常处理层通过 `LocaleContextHolder` 从请求上下文自动获取，禁止在 controller/service 中显式传递 `Locale`。
- `data` 承载实际业务数据；列表、分页对象、详情对象、操作结果对象都必须放在 `data` 下。
- 分页响应统一使用 `{ items, total, page, size }`，禁止直接暴露 Spring `Page` 的 `content/pageable/sort/first/last` 等内部结构。
- `timestamp`：响应创建时间戳，由后端统一自动生成。
- `requestId`：请求链路 ID，由后端统一注入，便于日志追踪。
- Controller 层禁止直接返回 `Map`、裸 DTO、裸 `Page`、裸 `List` 作为 JSON 成功响应。
- 普通 JSON 接口应直接返回统一响应 DTO；仅文件下载、文件预览等需要自定义状态码或 header 的二进制接口保留 `ResponseEntity`。
- 删除、撤销、移动标签等操作也必须返回统一 JSON 结构；如无实体数据，返回 `data.message` 或 `data=null`，但外层结构不得变化。
- 错误响应与成功响应使用同一外层结构，不再使用单独的异常 JSON 结构。
- 异常链路中的 `msg` 也必须通过 Spring Boot 标准 i18n 机制生成；参数校验异常、领域异常、认证鉴权异常都必须进入统一的 `@RestControllerAdvice` 出口。
- 二进制流接口保持原始 HTTP 语义，不套 `code/data` 包装：
  - `/download`
  - `/file`
  - 其他返回 `application/octet-stream`、`application/zip` 等内容类型的接口

成功响应示例：

```json
{
  "code": 0,
  "msg": "发布成功",
  "data": {
    "skillId": 123,
    "version": "1.0.0"
  },
  "timestamp": "2026-03-12T06:00:00Z",
  "requestId": "req-123"
}
```

错误响应示例：

```json
{
  "code": 403,
  "msg": "需要命名空间管理员或所有者权限",
  "data": null,
  "timestamp": "2026-03-12T06:00:00Z",
  "requestId": "req-123"
}
```

## 7.1 Public API（匿名可访问）

### API Token 能力要求

Token 与会话共享资源／治理权限检查，但账号或空间角色不能扩大 Token 能力。
以下要求也适用于等价 `/api/web` 路由和内部组合操作；旧 `skill:publish` 按
[兼容规则](./03-authentication-design.md#51-token-能力上限与兼容)展开，不改写已存 scope。

| 入口 | Token 能力 |
|---|---|
| 上传、package-preview、CLI publish/validate、兼容 publish、送审、rerelease | `skill:submit` |
| `POST .../confirm-publish` | `skill:publish-private` |
| 可见范围写入、归档／恢复、yank、撤审、标签写入／删除、扫描重试 | `skill:manage` |
| 删除技能或内容版本 | `skill:delete` |
| `PUT/DELETE .../subscription`、我的空间及角色 | `skill:read` |
| `/api/v1/tokens` 创建／列表、吊销和续期 | `token:manage` |
| `GET /api/{v1,web}/notifications`、`GET .../unread-count` | `notification:read` |
| `PUT /api/{v1,web}/notifications/*/read`、`PUT .../read-all`、`DELETE .../*` | `notification:manage` |
| `GET /api/{v1,web}/reviews` 及审核详情、文件、同步资料读取接口 | `review:read` |
| `POST /api/{v1,web}/reviews/*/approve`、`reject`、`batch-preview`、`batch-decide` | `review:decide` |
| `POST /api/{v1,web}/reviews` 提交审核任务 | `skill:submit` |
| `POST /api/{v1,web}/reviews/*/withdraw` | `skill:manage` |
| 原要求 publish 的 Suite／Bundle 路由（含 Suite 标签和 Bundle operation GET） | 兼容 publish 展开 |
| Suite 删除 | `skill:delete`，不改变既有授权 |

普通技能读取保留旧路由授权，不统一新增 read 要求，资源可见性仍生效。
read + submit 可上传 PRIVATE 候选、送审和查询状态；确认／管理／删除返回 403，状态不变。
上传改变现有技能可见性还需 manage，必须在写入版本前拒绝。Token 超管上传不再自动发布。

Token 错误保留原信封并增加 `errorCode`、`errorArgs`：缺能力为
`error.apiToken.scope.missing`（例如 `['skill:publish-private']`），路由不支持为
`error.apiToken.endpoint.unsupported`，签发越权为 `error.apiToken.scope.escalation`（403），
未知 scope 为 `error.apiToken.scope.unknown`（400）。客户端不应解析本地化 `msg`。

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/v1/skills` | 搜索/列表（匿名仅返回 PUBLIC 技能） |
| GET | `/api/v1/skills/{namespace}/{slug}` | 技能详情（PUBLIC 匿名可访问） |
| GET | `/api/v1/skills/{namespace}/{slug}/versions` | 版本列表 |
| GET | `/api/v1/skills/{namespace}/{slug}/versions/{version}` | 版本详情 |
| GET | `/api/v1/skills/{namespace}/{slug}/versions/{version}/files` | 文件清单 |
| GET | `/api/v1/skills/{namespace}/{slug}/versions/{version}/file?path=...` | 读取单个文件（query param 避免路径中 / 的解析问题） |
| GET | `/api/v1/skills/{namespace}/{slug}/download` | 按原始 latest 指针选择版本，再检查下载权限；公开分发须已发布，管理预览例外见[生命周期读模型](./14-skill-lifecycle.md#32-lifecycle-projection) |
| GET | `/api/v1/skills/{namespace}/{slug}/versions/{version}/download` | 下载指定版本包 |
| GET | `/api/v1/skills/{namespace}/{slug}/resolve` | 解析技能版本（支持 query param: `version`、`tag`、`hash`） |
| GET | `/api/v1/skills/{namespace}/{slug}/tags/{tagName}/download` | 按标签下载（解析标签指向的版本后下载） |
| GET | `/api/v1/skills/{namespace}/{slug}/tags/{tagName}/files` | 按标签查看文件清单 |
| GET | `/api/v1/skills/{namespace}/{slug}/tags/{tagName}/file?path=...` | 按标签读取单个文件 |
| GET | `/api/v1/skills/{skillId}/reviews` | 公开评价分页列表；仅返回可见评价，管理员可见隐藏项 |
| GET | `/api/v1/namespaces` | 公开命名空间列表 |
| GET | `/api/v1/namespaces/{slug}` | 命名空间详情 |

版本列表支持 `page`（从 0 开始）、`size` 和可选 `downloadableOnly`（缺省 `false`）。`true` 仅返回已发布、下载就绪且未撤回的版本，先过滤和排序后分页，`total` 为过滤后的数量。公开列表按发布时间倒序、空时间靠后，再按创建时间和 ID 倒序稳定排序。管理者缺省读取保留生命周期分组和未发布历史。过滤不探测对象存储，实际下载仍可能因文件缺失或网络错误失败。

Public API 的可见性规则：
- `PUBLIC` 技能：若存在已发布版本，则已登录用户可访问；匿名访问仍受下载/resolve 端点的 namespace 类型限制
- `NAMESPACE_ONLY` 技能：仅该命名空间成员可访问（需登录）
- `PRIVATE` 技能：owner 本人 + 该 namespace 的 ADMIN 以上可访问（需登录）
- 若 `latest_version_id = null`，即使 `visibility=PUBLIC`，skill 也不会对外公开，只有 owner 可访问
- `hidden=true` 时，普通访客不可访问；仅 owner 或该 namespace 的 `ADMIN` / `OWNER` 可访问

### 技能详情的公共页面地址

`GET /api/v1/skills/{namespace}/{slug}` 的 `data.webUrl` 是可空的 URI 字符串，
指向该技能的 SkillHub 网页详情，而非作者自定义外站地址，也不是 CLI `resolve` 响应字段。
它只取自部署配置 `skillhub.public.base-url`（环境变量 `SKILLHUB_PUBLIC_BASE_URL`），
不根据请求的 Host 或转发头推测地址，不改变技能原有访问权限。

- 有效配置须为带主机的 HTTP(S) 地址，不能包含用户凭据、查询参数或片段。
- 配置缺省、空白或不符合上述校验时返回 `null`；客户端应隐藏该跳转入口，不拼造链接。
- 保留公开地址中的子路径，去掉结尾斜杠，再追加 `/space/{namespace}/{slug}`。
  两个路径段分别按 UTF-8 URL 编码，空格为 `%20`，段内斜杠为 `%2F`。
- 例如公开地址 `https://skills.example.com/portal/` 和技能 `team/demo`，
  返回 `https://skills.example.com/portal/space/team/demo`。

实现与边界测试：[SkillWebUrls](../server/skillhub-app/src/main/java/com/iflytek/skillhub/service/SkillWebUrls.java)、
[SkillWebUrlsTest](../server/skillhub-app/src/test/java/com/iflytek/skillhub/service/SkillWebUrlsTest.java)。

`GET /api/v1/skills/{namespace}/{slug}/versions/{version}` 的 `data` 字段除版本基础信息外，还必须包含：

- `parsedMetadataJson`：`SKILL.md` frontmatter 的完整 JSON 序列化结果
- `manifestJson`：版本文件清单摘要 JSON

### 开源技能仓库目录

「开源技能」页可切换到按仓库浏览。仓库列表与详情使用浏览器接口：

| 方法 | 路径 | 返回 |
|---|---|---|
| GET | `/api/web/github-repositories` | 仓库摘要、可见成员数和仓库总数 |
| GET | `/api/web/github-repositories/{repositoryId}` | 仓库摘要和该仓库的技能列表 |

两个接口使用从 0 开始的 `page`，`size` 默认为 12、最大 100。可选参数 `q` 在目录匹配仓库所有者或名称，在仓库详情匹配技能名称、标识或简介。详情中的 `total` 是过滤后的成员数，仓库摘要中的成员数不受本次搜索影响。仓库 ID 以字符串返回，仓库更名后仍可通过该 ID 访问。成员只包含 `@github` 下已有明确来源绑定、当前用户可访问且可下载的已发布技能。没有可见成员的仓库详情返回 404。成员列表用于浏览，整套安装需要额外的固定版本清单。

## 7.2 Auth API（登录与会话相关）

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/oauth2/authorization/github` | 发起 GitHub OAuth 登录（Spring Security 内置） |
| GET | `/login/oauth2/code/github` | GitHub OAuth 回调（Spring Security 内置） |
| GET | `/api/v1/auth/me` | 当前用户信息（未登录返回 401） |
| GET | `/api/v1/auth/providers` | 可用的 OAuth Provider 列表（前端渲染登录按钮用） |
| GET | `/api/v1/auth/methods` | 统一登录方式目录（密码/OAuth/direct/bootstrap 元数据） |
| POST | `/api/v1/auth/direct/login` | 显式走直连认证 provider 的兼容登录入口（默认关闭） |
| POST | `/api/v1/auth/session/bootstrap` | 显式尝试用外部被动会话换取 skillhub Session（默认关闭） |

`/api/v1/auth/providers` 响应示例：

```json
{
  "code": 0,
  "msg": "获取成功",
  "data": [
    { "id": "github", "name": "GitHub", "authorizationUrl": "/oauth2/authorization/github" }
  ],
  "timestamp": "2026-03-12T06:00:00Z",
  "requestId": "req-123"
}
```

前端根据此接口动态渲染登录按钮，新增 Provider 无需改前端代码。

`/api/v1/auth/methods` 返回统一登录方式目录。典型项包括：

- `PASSWORD`：现有本地账号密码登录
- `OAUTH_REDIRECT`：OAuth 跳转登录
- `DIRECT_PASSWORD`：默认关闭的直连认证兼容入口
- `SESSION_BOOTSTRAP`：默认关闭的被动会话引导入口

示例：

```json
{
  "code": 0,
  "msg": "获取成功",
  "data": [
    {
      "id": "local-password",
      "methodType": "PASSWORD",
      "provider": "local",
      "displayName": "Local Account",
      "actionUrl": "/api/v1/auth/local/login"
    },
    {
      "id": "oauth-github",
      "methodType": "OAUTH_REDIRECT",
      "provider": "github",
      "displayName": "GitHub",
      "actionUrl": "/oauth2/authorization/github"
    }
  ],
  "timestamp": "2026-03-12T06:00:00Z",
  "requestId": "req-123"
}
```

`/api/v1/auth/session/bootstrap` 请求示例：

```json
{
  "provider": "private-sso"
}
```

`/api/v1/auth/session/bootstrap` 协议约束：

- 开源版默认关闭，需显式开启 `skillhub.auth.session-bootstrap.enabled=true`
- 关闭时返回 `403`
- provider 不存在时返回 `400`
- 外部会话不存在或校验失败时返回 `401`
- 成功时返回与 `/api/v1/auth/me` 相同的用户结构，并建立标准 Session

`/api/v1/auth/direct/login` 请求示例：

```json
{
  "provider": "private-sso",
  "username": "alice",
  "password": "secret"
}
```

`/api/v1/auth/direct/login` 协议约束：

- 开源版默认关闭，需显式开启 `skillhub.auth.direct.enabled=true`
- 关闭时返回 `403`
- provider 不存在时返回 `400`
- 成功时返回与 `/api/v1/auth/me` 相同的用户结构，并建立标准 Session
- `/api/v1/auth/local/login` 继续保留，作为现有本地账号入口

### 组织网关登录

公开发现只返回协议 `GATEWAY`、显示名及本站发起地址。以下公开路径以 `/api/v1/auth/enterprise/gateway` 为前缀。

| 方法 | 路径 | 行为 |
|------|------|------|
| GET | `/{publicHandle}/start` | 可传站内 `returnTo`。创建浏览器挑战，303 到已批准的网关 |
| POST | `/{publicHandle}/callback` | 仅接受表单各一份 `state`、`assertion`，要求匹配的 Origin 和挑战 Cookie。禁止查询串和 Authorization。成功后 303 到同站确认页 |
| GET | `/confirmations/{attempt}` | 仅原浏览器可预览用途、组织、连接及脱敏主体 |
| POST | `/confirmations/{attempt}/accept` 或 `/cancel`（同一确认前缀） | CSRF 保护，一次性提交，成功返回 `data.returnTo` |

以下组织路径相对 `/api/v1/organizations/{organizationId}`。管理员使用浏览器会话及组织连接管理权限，写操作需 CSRF 令牌。

- `POST /login-connections/gateway` 提交 `displayName` 和 `configuration`（`issuer`、`audience`、`loginUrl`、`keys`）。每个公钥含 `kid`、`publicKey`、`expiresAt`。详情返回 `gatewayCallbackUrl`、`latestRevision.gatewayConfiguration` 和活动版本。
- `GET/POST /login-connections/{connectionId}/gateway-revisions` 分页查询历史或用 `expectedRevisionId` 和 `configuration` 保存新草稿。变更 issuer 或 audience 须另建连接。
- `POST /gateway-connections/{connectionId}/trial` 提交 `revision`（最新修订 ID）和可选 `returnTo`，使用返回的 `authorizationUrl` 在原浏览器试登。确认通过后才可调用通用连接激活接口。暂停、恢复及永久停用沿用连接生命周期接口。
- `GET/POST /login-connections/{connectionId}/gateway-registrations` 管理首登登记。创建时提交 `expectedRevisionId`、精确 `subject` 和 `membershipId` 或 `displayName` 其中之一。子路径 `GET /candidates` 查询待激活成员，`DELETE /{registrationId}` 撤销未使用的登记。
- 员工通过 `GET /gateway-self-link/options` 查询可绑定连接。向 `POST /gateway-self-link/{connectionId}/prepare` 提交 `method=PASSWORD` 和 `currentPassword`，或 `method=OIDC`。原账号验证和网关认证都通过后须本人确认。详见[签名格式和部署要求](09-deployment.md#862-身份代理与受信网关)。

### 自助账号合并

以下路径以 `/api/v1/account/merge` 为前缀。使用当前登录会话，写请求需携带 CSRF 令牌。主账号是保留的账号。请求编号不能替代登录证明。

| 方法 | 路径 | 适用账号与行为 |
|---|---|---|
| GET | `/overview` | 返回本人的 `userId`、`displayName`、登录标识 `identifiers`、是否受限 `restricted` 和有效请求 `requests`。每项包含请求编号 `mergeRequestId`、本人是否为主账号 `primary`、是否已批准 `verified`、`expiresAt` 和 `restricted`。受限请求隐藏 `otherUserId`。 |
| POST | `/initiate` | 主账号提交 `secondaryIdentifier`（本地用户名或公共 `provider:subject`），返回 `mergeRequestId`、`secondaryUserId`、`expiresAt`，30 分钟内有效。 |
| GET | `/requests/{mergeRequestId}` | 次账号查看待批准请求的 `primaryUserId`、`primaryDisplayName`、请求编号与到期时间。 |
| POST | `/verify` | 次账号提交 `mergeRequestId` 批准，主账号有 30 分钟可确认。 |
| POST | `/confirm` | 主账号提交 `mergeRequestId`，按[合并规则](03-authentication-design.md#41-多-provider-账号合并策略)迁移，吊销次账号 API Token 并停用次账号。 |
| POST | `/cancel` | 任一方提交 `mergeRequestId` 撤销未完成请求，受限后仍可取消。 |

未参与请求的账号查询或操作返回 `404`。过期、顺序错误或重复确认返回 `400`。双方任一账号有企业关联时，发起、查看批准详情、批准及确认返回 `409`，请在原账号的组织入口验证并确认绑定。两份本地凭证或公共绑定归属冲突也返回 `409`，不会部分迁移。

## 7.3 Authenticated API（需登录）

| 方法 | 路径 | 说明 |
|------|------|------|
| PUT | `/api/v1/skills/{skillId}/star` | 收藏 |
| GET | `/api/v1/skills/{skillId}/star` | 当前用户收藏状态 |
| DELETE | `/api/v1/skills/{skillId}/star` | 取消本人收藏（幂等） |
| PUT | `/api/v1/skills/{skillId}/rating` | 评分 |
| GET | `/api/v1/skills/{skillId}/rating` | 当前用户评分状态 |
| GET | `/api/v1/skills/{skillId}/reviews/me` | 当前用户的评分与文字评价 |
| PUT | `/api/v1/skills/{skillId}/reviews/me` | 新增或更新当前用户评价（`score` 1-5，`reviewText` 最长 2000） |
| DELETE | `/api/v1/skills/{skillId}/reviews/me` | 删除文字评价并保留星级评分 |
| GET | `/api/v1/me/stars` | 我的收藏列表 |
| GET | `/api/v1/me/skills` | 我发布的技能列表 |

收藏与评分同样支持 `/api/web` 路由。上述 `GET` / `PUT star`、`GET` / `PUT rating`
在读取状态或写入前，按技能详情的对象可见性策略检查当前用户、空间角色和平台角色。
存在但不可访问的技能返回 `403`，不存在返回 `404`；拒绝不会新增收藏、评分或统计事件。
合法的所有者、空间管理员及超级管理员仍按现有访问策略处理，不统一禁止私有技能互动。

`GET /me/stars` 在数据库计数、排序与分页之前过滤当前无权访问的技能。
技能转私有、被隐藏或用户失去空间角色后，旧收藏不能继续返回技能名称、摘要等信息。
收藏关系仍保留，恢复访问后可再次显示；不因当前不可访问而自动删除历史收藏或评分。
`DELETE star` 只操作当前用户自己的收藏，可在失去访问权限后继续幂等清理，不返回目标技能信息。
本次不改变归档技能和未发布技能的既有可见性规则，也不增加数据库业务约束。

### 已上传版本与审核提交

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/v1/skills/{namespace}/{slug}/versions/{version}/withdraw-review` | 撤回提审（PENDING_REVIEW → UPLOADED，同时删除关联的 PENDING review_task） |
| POST | `/api/v1/reviews` | 提交指定 `skillVersionId` 进入审核队列 |
| POST | `/api/v1/skills/{namespace}/{slug}/submit-review` | 提交 `UPLOADED` 或兼容 `DRAFT` 版本；body 为 `version`、`targetVisibility`（`PUBLIC` / `NAMESPACE_ONLY`） |
| POST | `/api/v1/skills/{namespace}/{slug}/confirm-publish` | 确认发布 PRIVATE 技能的 `UPLOADED` 或兼容 `DRAFT` 版本；body 为 `version` |

### 标签管理

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/v1/skills/{namespace}/{slug}/tags` | 列出标签 |
| PUT | `/api/v1/skills/{namespace}/{slug}/tags/{tagName}` | 创建/移动自定义标签（`latest` 为系统保留标签，不可通过此接口操作） |
| DELETE | `/api/v1/skills/{namespace}/{slug}/tags/{tagName}` | 删除自定义标签（`latest` 不可删） |

### 技能可见范围

已发布技能可独立调整范围，不上传新 ZIP、不创建内容版本。
`GET/POST /api/v1/skills/{namespace}/{slug}/visibility`（Web 同时支持 `/api/web`）提供当前范围及申请提交；
Token 写入需 `skill:manage`，仍需维护权限。扩大范围走统一审核，缩小立即生效。
请求、响应、扫描和冲突说明见[可见范围使用指南](./skill-visibility.md)。

### 技能生命周期管理

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/v1/skills/{namespace}/{slug}/archive` | 归档技能（namespace ADMIN 或 owner） |
| POST | `/api/v1/skills/{namespace}/{slug}/unarchive` | 恢复归档（namespace ADMIN 或 owner） |
| DELETE | `/api/v1/skills/{namespace}/{slug}/versions/{version}` | 删除 DRAFT/UPLOADED/REJECTED/SCAN_FAILED 版本；不能删除最后一个版本 |
| POST | `/api/v1/skills/{namespace}/{slug}/versions/{version}/yank` | 撤回已发布版本；Token 需 `skill:manage`，仍需维护权限 |
| POST | `/api/v1/skills/{namespace}/{slug}/versions/{version}/rerelease` | 从已发布版本重新发出一个新版本（namespace ADMIN 或 owner） |

当前代码中的 skill 生命周期读模型不再依赖 `latestVersionStatus` / `viewingVersionStatus` 一类拼装字段，而统一使用以下 projection：

- `headlineVersion`：projection 的默认主展示候选；前端可按选中版本或管理预览选择展示内容，不保证每个页面都直接显示该字段
- `publishedVersion`：当前最新已发布版本；能否安装仍需通过可见性与安全门禁
- `ownerPreviewVersion`：owner / namespace 管理者可见、比当前已发布版本更新的未发布版本（排除 `YANKED`）；无已发布版本时取最新候选
- `resolutionMode`：`PUBLISHED` / `OWNER_PREVIEW` / `NONE`

其中：

- 默认公开版本展示、安装与搜索以最新已发布版本为候选；显式版本和自定义标签可选择其他 `PUBLISHED` 版本，仍须通过对应入口的授权与就绪检查
- owner 详情页在没有可展示发布版本时，才允许 `headlineVersion` 落到 `ownerPreviewVersion`
- 提升到全局可选择属于来源 skill 的任一 `PUBLISHED` 版本，包括历史版本；不要求等于 `publishedVersion.id`
- `hidden` 是独立治理覆盖层，不属于生命周期状态机
- 常规版本详情与文件预览在技能可见性校验后，允许 owner / namespace `ADMIN` / `OWNER` 查看非发布版本；这不授予安装或下载权限。显式下载另对 `UPLOADED` / `PENDING_REVIEW` 放行有权管理的用户，其他未发布状态不放行。完整边界见 [生命周期文档](./14-skill-lifecycle.md)。

发布成功响应中的 `data` 至少包含以下字段：

- `skillId`
- `namespace`
- `slug`
- `version`
- `status`
- `fileCount`
- `totalSize`

发布状态约束：

- 普通用户上传 PRIVATE 技能：启用扫描时先进入 `SCANNING`，扫描完成后进入 `UPLOADED`；关闭扫描时直接进入 `UPLOADED`。
- 普通用户上传 PUBLIC / NAMESPACE_ONLY 技能必须启用扫描，先进入 `SCANNING`，扫描完成后进入 `PENDING_REVIEW`。扫描执行失败与扫描发现风险是不同结果，不能把进入待审等同于通过安全验收。
- `SUPER_ADMIN` 会话保留免人工审核直发行为，不绕过扫描和安装门禁；
  Token 上传 PRIVATE 不直发，需显式确认且具备 `skill:publish-private`。
- 撤回审核保留版本记录，将 `PENDING_REVIEW → UPLOADED`；`DRAFT` 是兼容状态，不是当前撤回目标。
- 确认私有发布、提交审核、扫描重试及安装门禁见 [生命周期文档](./14-skill-lifecycle.md)，不要只根据发布响应的 `status` 判断可安装性。

### 组织目录来源与预览

组织路径为 `/api/v1/organizations/{organizationId}/directory-reconciliation`。读取需要 `VIEW_DIRECTORY_CONNECTIONS`，写入、试读和重试需要 `MANAGE_DIRECTORY_CONNECTIONS`。使用浏览器会话的 POST 请求附带 CSRF 凭证。所有连接、历史和运行 ID 都在当前组织及来源内解析。

| 方法 | 相对路径 | 说明 |
| --- | --- | --- |
| GET | 根路径 | `enabled` 保留飞书开关语义。`profiles` 为可选的部署配置。`sources` 包含各来源的协议、可用性、范围、计划、上次成功读取与应用时间、耗时、告警和失败次数。`receipts` 是每个 SCIM 连接最近一次已认证推送的接收时间及 HTTP 处理结果 |
| POST | 根路径 | 保留原飞书创建请求 `{"groupId":"..."}` |
| POST | `/profiles/{key}` | 使用部署者为本组织提供的 LDAP、AD、钉钉或企业微信配置。试读完整范围成功后才创建草稿。浏览器不提交凭证或上游地址 |
| POST | `/{connectionId}/test`、`/activate`、`/suspend` | 对该来源试读、启用或暂停。测试及启用返回本次读取的 `memberCount` |
| POST | `/{connectionId}/schedule` | `{"minutes":60}` 设置预览周期，允许 15 至 10,080 分钟。`{}` 暂停。部署开关与来源计划均默认关闭 |
| POST | `/{connectionId}/preview` | 手动读取或重试。成功的读取结果为 `READY` 或 `NO_CHANGES`。`FAILED` 携带 `errorCode`，用该次运行 `id` 作为诊断编号 |
| GET | `/{connectionId}/runs` | 最近 20 次结果，当前预览排在首位。旧预览不可应用。`scheduled` 标识自动读取，`expiresAt` 表示预览到期时间 |
| POST | `/{connectionId}/runs/{runId}/apply` | 一般预览无需请求体。`requiresRemovalReview=true` 时复核后提交 `{"groupId":"2,3","originalMembers":5,"removedRelationships":7}`，三项须与本次范围、人数和关系数相符 |

确认仅应用当前来源的目录差异，重放已应用的运行不重复执行。预览超过 15 分钟、重新读取不符、配置或本地版本变化、全员移出未复核时返回 409，重新预览。操作者失去权限时返回 403。团队授权映射另行确认。SCIM 写请求仍使用原有 Bearer 路径。详见[目录部署与故障处理](./09-deployment.md#124-只读目录与定时预览)。

审批时如果目录内容已变化，服务拒绝旧差异。启用计划的来源会自动重新预览，管理员仍须确认新差异。若复核读取失败，409 响应带有目录诊断类别，运行记录展示具体原因。权限不足或范围不完整时停止自动重试。

## 7.4 Token API（需登录）

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/v1/tokens` | 创建 API Token |
| GET | `/api/v1/tokens` | 列出我的 Token |
| DELETE | `/api/v1/tokens/{id}` | 吊销 Token |
| PUT | `/api/v1/tokens/{id}/expiration` | 修改到期时间，仍受调用 Token 能力和到期时间上限约束 |

列表只返回当前用户未撤销的凭证（包含已过期凭证），使用从 0 开始的 `page`、`size`，缺省为 0、10。
可选 `query` 按名称做不区分大小写的字面包含搜索，忽略首尾空白，`%`、`_` 不作为通配符。
可选 `status=ALL|ACTIVE|EXPIRED`，缺省 `ALL`；`ACTIVE` 包含永不过期或尚未到期的凭证，
`EXPIRED` 为到期时间小于等于服务端当前时间。筛选先于分页，`total` 为筛选后的总数，非法状态返回 400。

创建请求可显式传 `scopes` 数组；同名创建轮换旧 Token，拒绝不会吊销旧凭据。
能力在兼容别名展开后比较，创建／轮换／续期都不能越过调用 Token 的能力或到期时间。
省略 scopes 默认签发 read + publish + delete + namespace:manage（隐含 namespace:read），
响应 `deprecatedDefault=false`；不默认授予 token:manage，操作仍受账号与空间角色约束。
显式空数组不授予能力。创建／列表响应提供 `capabilities` 和 `legacyCompat`。

`GET /api/cli/v1/auth/whoami` 返回当前身份和 `capabilities`（排序数组，session 为 null）、
`legacyCompat`、`expiresAt`，不需要 token:manage，也不返回其他 Token。
`GET /api/{v1,web}/me/namespaces` 及 `/page` 需 read，可查询空空间的 `currentUserRole`。
设备码与浏览器 CLI 登录固定签发 read + submit，不接受隐式删除授权。

## 7.5 CLI API（Bearer Token 认证，CLI 主流程由 Device Flow 获取凭证）

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/cli/v1/auth/whoami` | 当前 Bearer Token 对应的用户信息 |
| POST | `/api/cli/v1/skills/{namespace}/publish` | 上传技能包（结果受可见性、扫描和发布权限影响，见发布状态约束） |
| POST | `/api/cli/v1/skills/{namespace}/publish/validate` | 只校验技能包（multipart），不创建版本；返回 `valid`、错误/警告与解析出的 slug/version |
| GET | `/api/cli/v1/skills/{namespace}/{slug}/resolve` | 解析版本 |
| GET | `/api/cli/v1/skills/{namespace}/{slug}/download` | 下载技能包 |
| DELETE | `/api/cli/v1/skills/{namespace}/{slug}` | 删除调用者有权限删除的技能；返回实际执行的范围与动作 |

### 按任务发现技能（验证环境）

设置 `skillhub.discovery.enabled=true` 后，`POST /api/v1/skills/discover` 接受会话或具有 `skill:read` 的 API token。会话请求沿用 CSRF 保护，配额与市场搜索共享。请求字段为 `task`（去除首尾空白后 1 至 1000 个字符）、每页 `limit`（1 至 20，默认 8）、候选窗口 `topK`（10 至 500，默认 100），以及可选的 `cursor`、`namespace`、`source`（`all`、`platform`、`github`）和说明语言 `locale`。

`data.items` 按本页连续 `rank` 排列，包含 `namespace`、`slug`、`latestVersion`、`displayName`、`summary`、`source`、`matchType`、`fitReason`。仅返回当前可见且可下载的已发布版本。无匹配返回 200 和空数组。如果 `data.nextCursor` 存在，仍可用同样的任务、身份和查询选项续查，即使本页为空。候选顺序变化后，旧游标返回 400，请重新搜索。服务端需设置 `SKILLHUB_DISCOVERY_ENABLED=true` 才能启用该接口；构建 Web 市场任务模式时还需使用 `VITE_SKILLHUB_DISCOVERY_ENABLED=true` 开启按任务查找入口。

普通配置使用词法召回，无需安装 pgvector。验证环境可设置 `skillhub.discovery.mode=vector`，并在 PostgreSQL 安装与主版本匹配的 pgvector 扩展文件。应用数据库用户需要初始化 `vector` 扩展和 `skill_discovery_embedding` 表的权限。两路召回均在用户可见范围内检索，各取最多 `topK` 条，合并去重后保留前 `topK` 条。

向量配置使用 `skillhub.discovery.embedding.` 前缀。`endpoint` 为完整的 `/v1/embeddings` 地址，`model` 默认为 `intfloat/multilingual-e5-base`，`dimensions` 默认为 768，`revision` 指定实际部署的权重修订，`threshold` 使用独立开发集选定的余弦相似度阈值。模型服务负责按 E5 约定截断至 512 个 token 并进行平均池化。应用为任务添加 `query: ` 前缀，为技能名称、slug、简介和关键词添加 `passage: ` 前缀，校验并归一化返回的向量。

默认允许回环推理。启用 `external=true` 后，配置的远端 HTTPS 服务会收到用户提交的任务和可索引技能的元数据，包括空间成员可见的技能。`secret` 通过部署环境注入，仅用于请求该服务。模型、修订、维度或前缀变化会生成新的索引代际；可先在独立验证实例完成回填，再切换流量。保留原实例与旧代际可回滚。索引尚未就绪或推理失败时接口返回 503。

设置 `skillhub.discovery.embedding.task-examples=true` 后，向量检索会使用当前已发布版本的
[`x-astron-discovery-examples`](./07-skill-protocol.md#82-skillmd-规范)。示例在索引时随技能元数据发送给所配置的模型服务。
启用后会生成以 `|task-examples-v1` 结尾的原始代际。使用公共均值校准时，从该新代际重新导出校准文件。
关闭该选项并恢复原校准配置即可切回原代际。默认关闭。

可选的 `skillhub.discovery.embedding.calibration-file` 指向只读 JSON 文件。用 `psql -XAtq -v ON_ERROR_STOP=1 -v raw_generation="$RAW_GENERATION" -f scripts/export-discovery-calibration.sql` 从完整的原始代际导出。先写临时文件，确认非空后再部署。导出仅使用可公开列出的技能，两组分别包含输入中有 U+3400–U+9FFF 汉字的条目和其余条目。新实例对任务及技能向量减去对应组的均值，再归一化。文件内容的 SHA-256 隔离代际，已运行的实例保留启动时的均值。为新代际在独立开发集选择阈值，并用新的模型盲评留出集验证再切换流量。

在向量验证实例配置 `skillhub.discovery.filter.enabled=true`，可用本机交叉编码器筛选最多 20 个候选。`skillhub.discovery.filter.endpoint` 使用数字回环地址，例如 `http://127.0.0.1:8081/rerank`。接口按 Hugging Face Text Embeddings Inference 的格式接收 `query`、`texts`、`raw_scores: true`，返回完整的 `index` 和 `score` 数组。模型收到完整任务和可见候选的名称、摘要。`skillhub.discovery.filter.threshold` 是按该模型修订在开发集确定的原始分数下限。启用后，向量距离用于召回，模型分数用于筛选；完整坐标或 slug 精确匹配优先。筛选失败返回 503。

验证实例可开启 `skillhub.discovery.selector.enabled=true`，并配置 `skillhub.discovery.selector.model` 和
`skillhub.discovery.selector.endpoint`（例如 `http://127.0.0.1:8081/v1/chat/completions`）。使用支持
OpenAI Chat Completions 严格 JSON Schema 输出的指令模型。启用时需关闭交叉编码筛选。
服务端每次请求按召回顺序取最多 20 个有权限的候选，向本机模型发送任务、候选标题、版本说明和最多 1000 字符的 `SKILL.md` 正文开头。
模型判断技能支持的动作、输入和交付物。`fitReason` 使用带本地化标签的文档原文片段，选出的技能再次核验资格后返回。
精确坐标和 slug 直接查询。模型未选中技能时返回 200 空列表，超时或输出不符合约束时返回 503。
选择器与 embedding 通过 Spring AI 的 OpenAI 客户端调用；传输层禁止重定向并限制响应大小，`skillhub.discovery.embedding.endpoint` 需指向以 `/embeddings` 结尾的地址。
Web、DSH 和 CLI 使用相同的接口和结果字段。该选项默认关闭。

### ClawHub CLI 协议兼容层

一期不仅提供 skillhub 自有 CLI API，还必须暴露一组兼容 ClawHub CLI 的 registry API。

- 目标：让现有 ClawHub CLI 可通过配置 registry base URL 直接对接 skillhub
- 范围：一期聚焦覆盖 ClawHub CLI 所依赖的核心接口：查询、版本解析、下载、发布、whoami
- 要求：兼容层优先保持 ClawHub CLI 既有请求/响应语义；若内部领域模型不同，通过 adapter 层完成协议转换，而不是要求客户端适配 skillhub 私有协议
- 要求：兼容层纳入 OpenAPI 或独立兼容协议文档，并作为正式对外契约维护
- 要求：兼容层与 skillhub 自有 `/api/v1/**` 并存，二者共享同一套权限、审计、限流与领域服务
- 非目标：前端页面不直接依赖兼容层；兼容层用于服务已有 ClawHub CLI 和相关自动化脚本

兼容层最少需要覆盖的能力类别：

- Registry metadata：技能查询、技能详情、版本列表、标签/默认版本解析
- Artifact resolution：按技能坐标或版本解析下载地址/下载流
- Publish workflow：包上传与发布结果返回
- Integrity check：版本存在性校验、摘要/哈希比对、whoami/token 上下文确认

如 ClawHub CLI 的现有协议与 skillhub 自有接口存在差异，文档以“兼容 ClawHub CLI 协议”为准，skillhub 内部 API 可继续保持当前风格。

## 7.6 Admin API（需对应平台角色）

Admin API 按最小权限拆分，不再统一要求 SUPER_ADMIN：

### 平台治理接口

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/v1/promotions` | 待审核提升申请列表（需 `SKILL_ADMIN` / `SUPER_ADMIN`；路由不在 `/admin/*` 下） |
| GET | `/api/v1/promotions/{id}` | 提升申请详情（提交人本人或 `SKILL_ADMIN` / `SUPER_ADMIN` 可读） |
| GET | `/api/v1/promotions/source/{sourceSkillId}/state` | 来源团队技能的提升状态和关联全局版本（服务端校验来源管理权限） |
| POST | `/api/v1/promotions/{id}/approve` | 通过提升申请（需 `SKILL_ADMIN` / `SUPER_ADMIN`） |
| POST | `/api/v1/promotions/{id}/reject` | 拒绝提升申请（需 `SKILL_ADMIN` / `SUPER_ADMIN`） |
| GET | `/api/v1/promotion-revocations/pending` | 待审撤销申请（需平台技能管理员） |
| GET | `/api/v1/promotion-revocations/history?page=0&size=20` | 已审核撤销申请历史，服务端分页（需平台技能管理员） |
| GET | `/api/v1/promotion-revocations/{id}` | 撤销申请详情（提交人或平台技能管理员） |
| GET | `/api/v1/promotion-revocations/source/{sourceSkillId}/history` | 来源技能的撤销申请历史（按来源权限读取） |
| POST | `/api/v1/promotion-revocations/{id}/approve` | 审核通过撤销并删除全局派生技能 |
| POST | `/api/v1/promotion-revocations/{id}/reject` | 拒绝撤销申请 |
| POST | `/api/v1/promotion-revocations/source/{sourceSkillId}/direct` | 平台技能管理员直接撤销，仍写申请及审计 |
| POST | `/api/v1/admin/skills/{id}/hide` | 隐藏技能（仅 `SUPER_ADMIN`） |
| POST | `/api/v1/admin/skills/{id}/unhide` | 恢复技能（仅 `SUPER_ADMIN`） |
| POST | `/api/v1/admin/skills/versions/{versionId}/yank` | 撤回已发布版本（`SKILL_ADMIN` / `SUPER_ADMIN`） |
| POST | `/api/v1/admin/skill-reviews/{reviewId}/hide` | 隐藏用户评价（`SKILL_ADMIN` / `SUPER_ADMIN`） |
| POST | `/api/v1/admin/skill-reviews/{reviewId}/restore` | 恢复用户评价（`SKILL_ADMIN` / `SUPER_ADMIN`） |

### 用户治理（需 USER_ADMIN / SUPER_ADMIN）

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/v1/admin/users` | 用户列表 |
| GET | `/api/v1/admin/users/{id}` | 用户详情 |
| PUT | `/api/v1/admin/users/{id}/role` | 修改用户角色（USER_ADMIN 不可分配 SUPER_ADMIN，也不可修改已有 SUPER_ADMIN 的角色状态） |
| POST | `/api/v1/admin/users/{id}/approve` | 审批待准入用户 |
| POST | `/api/v1/admin/users/{id}/disable` | 封禁用户 |
| POST | `/api/v1/admin/users/{id}/enable` | 解封用户 |

### 审计（需 AUDITOR / SUPER_ADMIN）

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/v1/admin/audit-logs` | 审计日志查询 |

## 7.7 Namespace 管理 API（需命名空间 OWNER 或 ADMIN）

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/v1/namespaces` | 创建命名空间 |
| PUT | `/api/v1/namespaces/{slug}` | 更新命名空间信息 |
| GET | `/api/v1/namespaces/{slug}/members` | 成员列表 |
| POST | `/api/v1/namespaces/{slug}/members` | 添加成员 |
| PUT | `/api/v1/namespaces/{slug}/members/{userId}/role` | 修改成员角色 |
| PUT | `/api/v1/namespaces/{slug}/members/{userId}/team-auto-publication` | 授予或撤销普通成员的团队内自动发布，`{"granted":true\|false}`；仅网页会话 + CSRF，任何 API Token 均拒绝 |
| DELETE | `/api/v1/namespaces/{slug}/members/{userId}` | 移除成员 |
| GET | `/api/v1/reviews?namespaceId={id}` | 该空间待审核列表；条目含 `decisionMethod`（`HUMAN` / `SYSTEM_AUTOMATIC`）、`decisionScanTaskId`、`autoPublicationGrantId` |
| POST | `/api/v1/reviews/{id}/approve` | 空间管理员审核通过 |
| POST | `/api/v1/reviews/{id}/reject` | 空间管理员审核拒绝 |
| POST | `/api/v1/promotions` | 首次提升或再次提交已发布团队版本；后者自动关联原全局技能，均需平台审核 |
| POST | `/api/v1/promotion-revocations` | 来源 owner 或 namespace 管理员申请撤销提升 |

## 7.8 `latest` 语义说明

`latest` 自动跟随最新已发布版本，不可手动移动。

- 对外 `latest` 以 `publishedVersion` 表示的最新已发布版本为准；`skill.latest_version_id` 是内部指针，PRIVATE 上传流程可能指向未发布版本，不能单凭该指针判断已发布或可安装。
- `yank` 当前最新已发布版本时，需要同步重算 `latest_version_id` 指向下一个最新的 `PUBLISHED` 版本；若不存在则允许为 `null`
- `latest` 标签是系统保留、API 不可手动移动的标签。当前 `SkillTagService.listTags` 通过读取授权后，直接按原始 `latest_version_id` 合成该标签，不检查目标版本状态；PRIVATE 未发布指针也可能出现在授权用户的标签列表中。这是列表现状，不代表该版本可以公开下载，解析与下载仍须执行各自门禁。
- 自定义标签（如 `beta`、`stable-2026q1`）：允许人工创建和移动，用于固定安装通道

| 场景 | 使用字段 | 说明 |
|------|---------|------|
| 搜索索引内容 | `publishedVersion` | 外部协议仍叫 latest，但内部语义必须等价于最新已发布版本 |
| `/download`（不带版本号） | `latest_version_id`，再做下载权限和版本检查 | 公开分发只允许可安装的发布版本；管理者受限下载与公开分发分开判断 |
| CLI `install @team/skill` | `publishedVersion` | 等同于 `@latest` |
| CLI `install @team/skill@beta` | `skill_tag` 查询 | 自定义标签指向的版本 |

## 7.9 Resolve 接口说明

`GET /api/v1/skills/{namespace}/{slug}/resolve` 用于解析技能版本，支持以下 query param：

| 参数 | 类型 | 说明 |
|------|------|------|
| `version` | string | 精确版本号（如 `1.2.0`） |
| `tag` | string | 标签名（如 `beta`、`latest`） |
| `hash` | string | fingerprint 哈希，用于判断本地版本是否与 registry 同步 |

解析优先级：
1. `version` 和 `tag` 不可同时传，同时传返回 `400 Bad Request`
2. 仅传 `version`：精确匹配版本号
3. 仅传 `tag`：查询 `skill_tag` 表获取 `target_version_id`
4. 仅传 `hash`：遍历已发布版本，比对 fingerprint
5. 均不传：返回最新已发布版本；实现上可由 `latest_version_id` 或等价 published projection 解析

响应：

```json
{
  "code": 0,
  "msg": "获取成功",
  "data": {
    "skillId": 456,
    "namespace": "team-name",
    "slug": "my-skill",
    "version": "1.2.0",
    "versionId": 123,
    "fingerprint": "sha256:abc123...",
    "downloadUrl": "/api/v1/skills/team-name/my-skill/versions/1.2.0/download"
  },
  "timestamp": "2026-03-12T06:00:00Z",
  "requestId": "req-123"
}
```

`hash` 匹配时额外返回 `"matched": true`，不匹配时返回最新版本信息 + `"matched": false`。

## 7.10 ClawHub CLI 兼容层 API

兼容层 API 基地址为 `/api/v1`，通过 `/.well-known/clawhub.json` 发现。这一组 `/api/v1/*` 只服务 ClawHub 协议的旧客户端，不是 SkillHub CLI 的主流程；CLI 的规范端点在 7.5 的 `/api/cli/v1/*`。兼容层使用 canonical slug（双连字符映射规则，详见 `00-product-direction.md` 1.1 节）。

认证方式：`Authorization: Bearer <token>`。Bearer Token 可来自 CLI Device Flow 或平台 API Token。

### Well-known 发现

```
GET /.well-known/clawhub.json

响应：
{
  "apiBase": "/api/v1"
}
```

### 兼容层端点

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/v1/whoami` | 当前用户信息 |
| GET | `/api/v1/search` | 搜索技能 |
| GET | `/api/v1/resolve` | 通过 slug + version 解析版本 |
| GET | `/api/v1/download/{slug}/{version}` | 下载技能 zip 包 |
| POST | `/api/v1/publish` | 上传技能（multipart/form-data；状态与安装门禁见发布状态约束） |

### 兼容层请求/响应格式

**GET `/api/v1/whoami`**

```json
{
  "handle": "username",
  "displayName": "User Name",
  "role": "user"
}
```

**GET `/api/v1/search?q={keyword}&page={page}&limit={limit}`**

```json
{
  "results": [
    {
      "slug": "my-skill",
      "name": "My Skill",
      "description": "...",
      "author": { "handle": "username", "displayName": "User Name" },
      "version": "1.2.0",
      "downloadCount": 100,
      "starCount": 50,
      "createdAt": "2026-01-01T00:00:00Z",
      "updatedAt": "2026-03-01T00:00:00Z"
    }
  ],
  "total": 1,
  "page": 1,
  "limit": 20
}
```

注意：兼容层返回的 `slug` 为 canonical slug 格式（全局空间直接返回 skill slug，团队空间返回 `namespace--skill`）。

**GET `/api/v1/resolve?slug={slug}&version={version}`**

```json
{
  "slug": "my-skill",
  "version": "1.2.0",
  "downloadUrl": "/api/v1/download/my-skill/1.2.0"
}
```

**GET `/api/v1/download/{slug}/{version}`**

返回指定版本的 zip 文件流。默认版本解析由 `resolve` 接口负责。

**POST `/api/v1/publish`**

```
Content-Type: multipart/form-data
Parts:
  - file: zip 包
```

一期同步响应，返回发布结果：

```json
{
  "slug": "my-skill",
  "version": "1.0.0",
  "status": "published"
}
```

### 兼容层适配说明

- 兼容层是独立的 Controller 层，内部调用与 native API 相同的领域服务
- 请求进入时将 canonical slug 转换为 `(namespace_id, skill_slug)` 坐标
- 响应返回时将内部坐标转换为 canonical slug
- 兼容层不暴露 namespace 概念，对 ClawHub CLI 透明
- 发布时如果 canonical slug 包含 `--`，解析为团队空间发布；否则发布到全局空间
- 兼容层的认证复用 skillhub Bearer Token 体系，ClawHub CLI 通过登录或配置 token 后即可使用

## 7.11 Rate Limiting

分两阶段实施：

### Phase 1：Ingress 层基础限流

通过 Nginx Ingress `limit-req` 按 IP 全局限流，覆盖认证、搜索、下载等匿名可访问接口，防止基本的滥用和爬虫。

### Phase 2：应用层精细限流

基于 Redis 滑动窗口，按用户/端点分类的精细限流。

| 端点类别 | 限流策略 |
|---------|---------|
| 搜索 API | 已登录 60 次/分钟，匿名 20 次/分钟（按 IP） |
| 下载 API | 已登录 120 次/分钟，匿名 30 次/分钟（按 IP） |
| 发布 API | 10 次/小时（按用户） |
| 认证 API | 30 次/分钟（按 IP） |

触发限流时返回 `429 Too Many Requests` + `Retry-After` Header。

## 7.12 API 设计原则

### Native API（`/api/v1/*`）

- 统一响应包裹：`{ code, message, data, timestamp }`
- 分页格式：`{ items, total, page, size }`
- 错误码体系：业务错误码 + HTTP 状态码配合
- 版本策略：URL path 版本 `/api/v1/`
- 幂等性：写操作通过 `X-Request-Id` + Redis 去重（TTL 24h）

### Compatibility API（`/api/v1/*`）

- 响应格式完全遵循 ClawHub 协议，不套统一响应包裹
- 错误响应遵循 ClawHub 格式：`{ error: string, message: string }`
- 分页格式遵循 ClawHub 格式：`{ results, total, page, limit }`

### OpenAPI 文档分离

生成两份独立的 OpenAPI spec：
- `openapi-native.json`：skillhub Native API，用于前端 SDK 生成
- `openapi-compat-clawhub.json`：ClawHub 兼容层 API，用于兼容性测试和文档


### GitHub repository current-version installation plan

`GET /api/cli/v1/github-repositories/{repositoryId}/install-plan` and its Web equivalent `GET /api/web/github-repositories/{repositoryId}/install-plan` return `{repositoryId, owner, name, members}` inside `ApiResponse`. Each member contains `skillId`, `namespace`, `slug`, `displayName`, `version`, `versionId`, `fingerprint` and an application-relative exact-version `downloadUrl`.

The read-only plan selects the current eligible published pointers for the complete repository, independently of catalog pagination, filters or historical snapshots. A repeatable-read transaction fixes membership, version IDs and file hashes for this response. At most 1000 members are supported; an oversized plan is rejected with HTTP 400 rather than truncated. No eligible accessible members yields HTTP 404, without exposing inaccessible or unpublished names/counts. Public content allows anonymous reads; a supplied API Token explicitly requires `skill:read`. Namespace/source visibility, hidden/archived state and published/download-ready/non-yanked version checks still apply. Downloads recheck current authorization and version availability. This endpoint creates no installation task, Suite, installation ledger or database state.
