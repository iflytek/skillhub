# skillhub 部署架构与运维

对象存储可选部署、凭证和迁移说明见[对象存储手册](object-storage.md)。
可选前端动作统计默认关闭。Docker／Compose 和 Helm 只填配置即可接入 Umami，
详见[前端动作统计接入指南](frontend-analytics-integration.md)。

### CLI 设备授权地址

`skillhub login --no-open --registry https://skills.example.com` 先按 `--token`、
`SKILLHUB_TOKEN`、该 registry 已保存凭据的顺序解析 Token。未解析到 Token 时进入设备码授权；
已保存凭据收到 HTTP 401 时，CLI 会报告并继续进入设备码授权，新登录成功前不删除旧凭据。
显式提供的 Token 被拒绝时不会自动替换，CLI 会指出来源并说明如何去掉它后重试；`--no-open`
只禁止自动打开浏览器，不会跳过 Token 解析。

设备码流程中，CLI 请求 `/api/v1/auth/device/code`，用户打开返回的 `/device` 页面并登录、确认授权，
CLI 再轮询兑换 Token。完成后用 `skillhub whoami --registry https://skills.example.com`
确认登录身份；不要分享设备码、用户码或 Token。

- `DEVICE_AUTH_VERIFICATION_URI` 未设置、为空或仅含空白时，服务端使用
  `SKILLHUB_PUBLIC_BASE_URL` 加 `/device`，保留子路径并移除末尾重复斜杠。
  例如 `https://skills.example.com/portal/` 对应 `https://skills.example.com/portal/device`。
- 若公开地址也未设置，保留兼容的 `/device` 相对地址，由 CLI 按 registry 的源解析。
  正式部署、子路径部署或 Web/API 分离部署应设置正确的 Web 公开地址。
- 显式指定有效的 HTTP(S) 地址或根相对路径时原样使用，支持自定义页面和查询参数。
  非法地址会阻止服务启动，错误提示只包含配置项名称，不回显配置值。
  宿主机进程修改配置后需重启；Compose 部署修改 `.env.release` 后需重建受影响容器，
  `docker compose restart` 不会更新容器环境变量。
- Compose 的空配置交由后端处理；Helm 的 `deviceAuthVerificationUri` 默认对应
  `<publicBaseUrl>/device`，也可显式覆盖。

对已运行的单机交付栈，仅修改设备授权地址时，先编辑原部署目录中的 `.env.release`：

- 源码部署：在包含 `Makefile` 和 `scripts/validate-release-config.sh` 的仓库根目录，
  先执行 `make validate-release-config`，修正错误后再重建。
- 一键脚本部署：进入脚本输出的 `Runtime dir`（即该实例的 `--home` 目录）。脚本仅下载
  Compose 清单和环境模板，不提供上述 Make 校验入口，不要在该目录执行 `make`。

以下重建命令适用于未自定义项目名、未使用 override 的标准栈：

```bash
docker compose --env-file .env.release -f compose.release.yml up -d --no-deps --force-recreate server
```

若原部署使用了 `-p`、`COMPOSE_PROJECT_NAME` 或额外的 `-f` 文件，重建时必须保留原项目名、
环境文件及按原顺序排列的全部 `-f` 参数，不能直接照抄以上基础命令；否则可能操作另一实例
或丢失 override 中的配置。此操作只重建已有后端容器，不重新下载部署文件。

首次部署仍使用完整栈的 `up -d`。若同时修改公开地址等其他服务也使用的配置，
应一并重建相应服务。验证设备授权地址时，使用未传 `--token`、未设置 `SKILLHUB_TOKEN`，
且该 registry 没有保存凭据的 CLI 环境，再执行上述登录命令并核对返回地址；
已有 Token 的登录成功不能证明设备授权地址已更新。不要仅凭配置文件内容判断已生效。

`/cli/auth` 是旧版浏览器 loopback 回调入口，需要客户端附带回调参数；它不是输入设备码的页面。
不要将设备授权地址设成这个旧入口。此次配置保护不改变旧客户端回调流程。

## 1 运行模型

按用途选择运行方式；以下重点介绍源码开发和单机交付，Kubernetes 另见[部署指南](skillhub/guide/kubernetes.md)：

- 开发环境：`make dev-all`
  - 前端和后端运行在宿主机
  - `docker-compose.yml` 只负责 PostgreSQL、Redis、MinIO
- 单机交付环境：`docker compose --env-file .env.release -f compose.release.yml up -d`
  - 前端和后端都运行在容器内
- 使用 GitHub Actions 发布到 GHCR 的镜像
- 默认发布多架构镜像：`server` / `web` 覆盖 `linux/amd64`、`linux/arm64` 与
  `linux/riscv64`，`scanner` 暂保持 `linux/amd64` 与 `linux/arm64`
  - PostgreSQL、Redis 与应用容器一起通过 Compose 启动

`make staging` 仍用于从源码构建的容器回归验证，见[开发工作流](dev-workflow.md)，不等同于正式交付。正式单机部署使用 `compose.release.yml`，不使用 `docker-compose.prod.yml`。

## 一键部署后的邮件配置

邮件是已有 Registry 的可选能力，不改变 `runtime.sh up` 的部署顺序，也不要求为邮件创建第二套 Compose 项目。业务邮件要求所用发行包含[对应改动](https://github.com/iflytek/skillhub/pull/1004)；未启用邮件时无需配置 SMTP 凭据。

一键安装后记录 **Runtime dir** 和 **Lifecycle commands**。邮件配置只编辑该实例原有的 `.env.release`，权限保持 `600`，不重新复制示例覆盖原文件。默认未指定 `--home` 时，脚本使用 `${TMPDIR:-/tmp}/skillhub-runtime`；正式实例固定持久目录，后续保持同一 home、文件来源和镜像选项。运行目录没有源码 Make 校验工具，不能在该目录照抄 `make validate-release-config`。

| 配置 | 所属位置 | 生效方式 |
|---|---|---|
| SMTP、TLS、授权码、发件人 | 原运行目录 `.env.release` | 编辑后重跑输出中的同实例 up 命令，不能只 restart |
| 平台开关、摘要周期、邮件站点地址 | 系统配置 → 业务邮件通知 | 环境仅首次初始化缺失设置；已有策略以数据库为准 |
| 收件证明、即时／摘要类别 | 用户通知设置 | 每个账号自行验邮并订阅；站内通知不要求验邮 |

已有环境先在后台关闭业务邮件，再配置 SMTP 并重跑原 up；核对后端健康和 SMTP 配置后，在协调窗口重新启用平台邮件，再用未验邮测试账号获取验证码，或用已验邮测试账号触发新业务事件，验证即时收件、窗口摘要和邮件链接。平台关闭时不能测试通知验证码或业务邮件；重新启用期间，既有合格订阅用户的新事件也可能发信，不能把受控启用当作测试账号隔离。测试失败则再次在后台关闭，按状态排查，不盲目重试 UNKNOWN；通过后恢复测试偏好并按部署安排正常开放。SMTP 更新也影响共用连接的密码重置邮件，两类发件地址分别配置。旧空 SSL_TRUST 由修复脚本清除，明确主机例外保留；不使用空值或通配信任代替 JVM 证书验证。

升级使用匹配的脚本／配置来源与镜像版本；`--ref` 不等于 `--version`。默认 `--aliyun` 模式的三个核心文件来自 OSS，可选统计／Collector 配置通过代理按 `--ref`／`SKILLHUB_REF` 下载，默认 `main`。发布前用 `scripts/render-release-bundle.sh <tag> <目录>` 渲染同一 tag 的三件套，核对 SHA-256 后一起上传并回读摘要；`compose.release.yml` 与 `.env.release.example` 头部由渲染脚本写入 `# skillhub-bundle-version: <tag>`，`runtime.sh` 下载后比较两个标记：不一致直接拒绝启动，与固定 `--version` 不一致也拒绝；标记缺失或仍是占位符时只告警，说明对象存储仍是旧版文件，应先发布带标记的三件套。仓库侧 `scripts/check-release-env-parity.py` 在 CI 和发布工作流中校验 Compose 引用的每个变量都在模板中有对应项，避免模板再次落后。生产环境仍应固定已审核 tag 或提交并配套选择镜像版本，不能仅凭 Git ref 推定 OSS 核心文件版本。代理可能有缓存；基础格式检查不是来源真实性校验，使用代理须信任第三方。显式自定义来源保留原有语义。新版模板不会覆盖现存 `.env.release`，也不会覆盖入库平台策略。关闭邮件不会撤回已授权或已被 SMTP 接受的发送，不要删除队列或数据卷作为停用步骤。

完整命令、SMTP 参数、升级保留、密码轮换和故障矩阵见[一键部署邮件接入流程](notification-email.md)；仅密码重置邮件见[SMTP 配置指南](19-smtp-password-reset-email-setup.md)。

## 2 单机交付拓扑

```
┌──────────────┐
│ Browser / CLI│
└──────┬───────┘
       │
       ▼
┌──────────────┐
│   Web/Nginx  │  published image
└──────┬───────┘
       │ /api/*
       ▼
┌──────────────┐
│ Spring Boot  │  published image
└───┬────┬─────┘
    │    │
    ▼    ▼
 PostgreSQL  Redis
```

说明：
- Web 容器提供静态资源，并将 `/api/*`、`/oauth2/*`、`/.well-known/*` 反代到后端
- 后端默认运行 `docker` profile，不再启用本地 mock 登录
- PostgreSQL / Redis 默认只绑定 `127.0.0.1`
- 对象存储推荐使用外部 S3 / OSS，通过环境变量注入

## 3 Profile 约定

| Profile | 用途 | 说明 |
|---------|------|------|
| `local` | 本地源码开发能力 | 启用 mock 登录、开发种子账号、调试日志 |
| `docker` | 容器运行时能力 | 启用容器运行时相关能力，不会自动打开首登管理员 |

单机交付环境使用 `SPRING_PROFILES_ACTIVE=docker`，原因如下：

- 生产环境不应开启 `X-Mock-User-Id` 这一类本地开发旁路能力
- 容器环境仍然保留 `docker` profile 的运行时能力，首个管理员账户初始化不依赖该 profile，通过环境变量控制
- 数据库、Redis、OSS、站点公网地址全部改为环境变量优先

如需启用首登管理员，来源于以下环境变量：

- `BOOTSTRAP_ADMIN_ENABLED=true`（发布模板默认已开启）
- `BOOTSTRAP_ADMIN_USERNAME`（默认 `admin`）
- `BOOTSTRAP_ADMIN_PASSWORD`（默认 `ChangeMe!2026`）

建议：

- 生产环境务必修改 `BOOTSTRAP_ADMIN_PASSWORD`（`validate-release-config.sh` 会拒绝默认值）
- 本地密码（含 bootstrap、注册、改密和重置）按 UTF-8 字节计最多 72 字节；中文等非 ASCII 字符占 3 字节，超过时注册/改密返回密码过长错误，bootstrap 密码超限会阻止启动。旧版已保存的更长密码仍可登录，修改时才需要符合新上限；旧版生成的哈希（包括超过 72 字节的密码）在新版本仍可登录，新策略写入的密码都不超过 72 字节，回退旧版本同样可以校验，因此升级或回退都不需要重置密码或迁移数据
- 完成首次登录后立即修改管理员密码
- 如果已有外部身份源，通常不需要启用 bootstrap admin
- `SKILLHUB_PUBLIC_BASE_URL` 应配置为最终 HTTPS 域名，避免 OAuth / Cookie / 设备码链接异常

## 4 开发环境

开发入口保持不变：

```bash
make dev-all
```

行为：

- `docker-compose.yml` 启动 PostgreSQL、Redis、MinIO
- `server` 在宿主机通过 Maven Wrapper 启动
- `web` 在宿主机通过 Vite 启动

常用命令：

```bash
make dev
make dev-all
make dev-down
make dev-all-down
make dev-all-reset
```

可选的 GitHub 公开 Skill 采集服务在宿主机前台运行。先为 Java 和 Go 设置同一枚本地服务密钥，再启动 `make dev-all` 与 `make dev-github-sync`；后者按 `Ctrl-C` 停止，不影响 Java 和其他开发依赖。默认使用本地存储，Go 临时目录为 `.dev/github-sync-tmp`。如需使用 S3/MinIO，应按[同步运行手册](github-sync-operations.md)配置两侧的存储地址和允许上传主机。

```bash
export SKILLHUB_GITHUB_SYNC_SERVICE_TOKENS="<本机生成的至少 32 字符密钥>"
export SKILLHUB_GITHUB_SYNC_SERVICE_TOKEN="$SKILLHUB_GITHUB_SYNC_SERVICE_TOKENS"
make dev-all
make dev-github-sync
```

## 5 单机交付环境

### 5.1 启动

```bash
cp .env.release.example .env.release
# 编辑 .env.release：设置数据库/管理员密码、公开地址、存储和固定镜像版本
make validate-release-config
docker compose --env-file .env.release -f compose.release.yml up -d
```

公开 GitHub Skill 采集服务使用独立的 `github-sync` profile，默认不启动。设置同一条至少
32 字符的服务密钥到 `SKILLHUB_GITHUB_SYNC_SERVICE_TOKEN` 与 Java 认可的
`SKILLHUB_GITHUB_SYNC_SERVICE_TOKENS` 后，才能显式启动；S3/MinIO 模式还需设置
`SKILLHUB_GITHUB_SYNC_ALLOWED_S3_HOSTS` 为内部上传主机及端口。配置和当前实现边界见
[Go 服务说明](../github-sync-go/README.md)，启停、后台操作与排障见
[管理员运行手册](github-sync-operations.md)。

使用 S3/MinIO 时，给 Java 服务设置正值的 `SKILLHUB_GITHUB_SYNC_STAGING_CAPACITY_LIMIT_BYTES`，
表示 GitHub 同步隔离暂存前缀可使用的字节预算。未设置且暂存区已有对象时容量告警为 `1`；
扫描前缀不完整或读取失败时同样告警。预算应结合对象存储容量与试运行数据确定，
具体指标和扫描边界见 [内部协议说明](api/github-sync-internal.md#暂存容量监控)。

如需在后台配置公开读取 GitHub Token，Java 服务还需设置
`SKILLHUB_GITHUB_SYNC_CREDENTIAL_KEYS`（例如 `v1=<32 字节随机密钥的 Base64>`）和
`SKILLHUB_GITHUB_SYNC_ACTIVE_CREDENTIAL_KEY_VERSION`（例如 `v1`）。两项缺省时保留匿名读取能力，后台不能保存 Token。轮换时同时保留旧、新版本密钥，待旧密文被替换后再移除旧版本；不要把密钥或 Token 写入 Compose 文件、仓库或命令历史。管理接口和状态见 [GitHub 同步管理接口](api/github-sync-admin.md)。

默认访问地址：

- Web UI: `SKILLHUB_PUBLIC_BASE_URL`
- Backend API: `http://localhost:8080`

### 5.2 连接外部 Redis Cluster

发布 Compose 默认仍使用内置单机 Redis。连接外部 Redis Cluster 时，在
`.env.release` 中设置标准 Spring Boot 配置，不需要额外的模式开关：

```dotenv
SPRING_DATA_REDIS_CLUSTER_NODES=redis-0.example.com:6379,redis-1.example.com:6379,redis-2.example.com:6379
SPRING_DATA_REDIS_CLUSTER_MAX_REDIRECTS=5
SPRING_DATA_REDIS_USERNAME=skillhub
SPRING_DATA_REDIS_PASSWORD=replace-with-secret
SPRING_DATA_REDIS_SSL_ENABLED=true
SPRING_DATA_REDIS_CONNECT_TIMEOUT=5s
SPRING_DATA_REDIS_TIMEOUT=3s
```

Cluster 节点返回给客户端的所有地址必须能从 `server` 容器访问。Redis Cluster
只支持数据库 `0`；不要为 Cluster 设置非零的
`SPRING_DATA_REDIS_DATABASE`。配置 Cluster 节点后，Spring Boot 自动忽略单机
`host`/`port`，Compose 中的内置 Redis 容器仍会启动，但不会被 Server 使用。

对真实 Cluster 运行功能检查：

```bash
REDIS_CLUSTER_TEST_NODES=redis-0.example.com:6379,redis-1.example.com:6379,redis-2.example.com:6379 \
REDIS_CLUSTER_TEST_USERNAME=skillhub \
REDIS_CLUSTER_TEST_PASSWORD=replace-with-secret \
make test-redis-cluster
```

该检查覆盖 Spring Data 读写、Spring Session 保存/读取/删除和 Redisson Stream。

### 5.3 连接外部 Redis Sentinel

Sentinel 使用标准 Spring Boot 配置。数据节点和 Sentinel 可以使用不同 ACL：

```dotenv
SPRING_DATA_REDIS_SENTINEL_MASTER=mymaster
SPRING_DATA_REDIS_SENTINEL_NODES=sentinel-0.example.com:26379,sentinel-1.example.com:26379,sentinel-2.example.com:26379
SPRING_DATA_REDIS_USERNAME=skillhub
SPRING_DATA_REDIS_PASSWORD=replace-with-data-node-secret
SPRING_DATA_REDIS_SENTINEL_USERNAME=sentinel-user
SPRING_DATA_REDIS_SENTINEL_PASSWORD=replace-with-sentinel-secret
SKILLHUB_REDIS_SENTINEL_CHECK_SENTINELS_LIST=true
```

Sentinel 配置优先于 Cluster 和单机 `host`/`port`。在 Kubernetes 等 Sentinel
返回地址与客户端入口不一致的环境中，可以将
`SKILLHUB_REDIS_SENTINEL_CHECK_SENTINELS_LIST` 设为 `false`。

### 5.4 关键文件

- `compose.release.yml`
  - 使用发布镜像，不在用户机器上执行本地构建
  - 负责拉起 PostgreSQL、Redis、server、web
  - PostgreSQL、Redis 默认只绑定到 `127.0.0.1`
  - Web 和后端都支持运行时环境变量注入，不需要为每个环境重建镜像；S3/OSS 的
    `SKILLHUB_STORAGE_S3_*` 变量会透传到 server
  - 头部 `# skillhub-bundle-version: <tag>` 标记由发布脚本渲染；修改后必须重新发布
    整套三件套，不能只替换其中一个文件
- `.env.release.example`
  - 运行时变量模板（`API_PORT` 默认 8080、`WEB_PORT` 默认 80，均可按主机端口规划覆盖）
  - 包含镜像名、镜像版本、端口、数据库凭证、外部 OSS、站点公网地址和首登管理员参数
  - 交接与移除转换开关默认开启（`SKILLHUB_HANDOVER_ENABLED`、`SKILLHUB_OWNERSHIP_CONVERSION_ENABLED`），详见 8.4
  - 标记必须与 `compose.release.yml` 相同；Compose 引用的每个变量都要在模板中有对应项
    （注释形式也算），由 `scripts/check-release-env-parity.py` 在 CI 和发布工作流中检查
- `scripts/validate-release-config.sh`
  - 在启动前校验 `.env.release`
  - 可提前拦截占位值、URL 格式错误、缺失的 OSS 凭据、危险的明文默认值
- `scripts/render-release-bundle.sh`
  - 以发布 tag 渲染 `compose.release.yml`、`.env.release.example`、`runtime.sh`，
    校验两份标记一致并输出 `release-bundle.json` 摘要
- `scripts/verify-release-bundle.sh`
  - 校验两份带标记文件的版本一致，可用于上传前检查和故障排查

发布三件套时执行：

```bash
./scripts/render-release-bundle.sh v0.2.31 dist/release-bundle
# 上传 dist/release-bundle 下的三个文件后，回读对象存储内容并比对 release-bundle.json 的 SHA-256
```

发布工作流 `publish-images.yml` 会在 release 事件中渲染并上传 `release-bundle-<tag>`
制品；如果仓库配置了以下 OSS secrets，还会自动上传到 OSS 根目录和 `<tag>/` 目录，并
逐个回读校验 SHA-256：

- `ALIYUN_OSS_ENDPOINT`（例如 `https://oss-cn-beijing.aliyuncs.com`）
- `ALIYUN_OSS_BUCKET`
- `ALIYUN_OSS_ACCESS_KEY_ID`
- `ALIYUN_OSS_ACCESS_KEY_SECRET`

未配置 secrets 时工作流会保留制品并输出警告，不会把旧文件当作新版本静默发布。本地可用
`python3 scripts/publish-release-bundle.py --dry-run dist/release-bundle <tag>` 校验渲染结果。

`runtime.sh` 下载后比较 `compose.release.yml` 与 `.env.release.example` 的标记：两者不同时
直接拒绝启动；标记与固定 `--version` 不一致时同样拒绝。标记缺失或仍是
`@SKILLHUB_RELEASE_TAG@` 时只告警，表示对象存储仍是无标记的旧版文件，应先发布新三件套。

阿里云 OSS 等不支持 AWS chunked encoding 的对象存储，需要在 `.env.release` 中设置：

```dotenv
SKILLHUB_STORAGE_S3_DISABLE_CHUNKED_ENCODING=true
```

该变量由 `compose.release.yml` 透传到 server；修改后需要重新创建 server 容器：

```bash
docker compose --env-file .env.release -f compose.release.yml up -d --force-recreate server
```

### 5.5 镜像标签约定

- `edge`
  - `main` 分支最新构建
  - 用于内部持续验证
- `vX.Y.Z`
  - 对应 Git tag
  - 用于稳定版本交付
- `latest`
  - 仅在语义化版本 tag 发布时更新

推荐：

- 默认快速启动：`SKILLHUB_VERSION=latest`
- 团队内部试用：`SKILLHUB_VERSION=edge`
- 对外演示或严格可复现环境：固定为某个 `vX.Y.Z`

## 6 GitHub Actions 发布流程

发布工作流文件：`.github/workflows/publish-images.yml`

触发条件：

- `release.published`
- 手动 `workflow_dispatch`

流程：

1. 检出代码
2. 登录 GHCR
3. 分别构建 `server`、`web`、`scanner` 与 `github-sync-go` 的 Dockerfile
4. 推送镜像：
   - `ghcr.io/iflytek/skillhub-server`
   - `ghcr.io/iflytek/skillhub-web`
   - `ghcr.io/iflytek/skillhub-scanner`
   - `ghcr.io/iflytek/skillhub-github-sync`
5. 写入 `edge` / `vX.Y.Z` / `latest` / `sha-*` 标签
6. 同时发布多架构 manifest：`server` / `web` 覆盖 `linux/amd64`、`linux/arm64` 与
   `linux/riscv64`，`scanner` 与 `github-sync` 覆盖 `linux/amd64`、`linux/arm64`

## 7 配置管理

### 后端框架升级与可选模型连接

后端使用 Java 21、Spring Boot 4.1.3 和 Spring AI 2.0.3。关键词搜索可在默认配置下运行。模型客户端默认关闭。

启用服务端模型连接时，设置 `SKILLHUB_AI_ENABLED=true`、`SKILLHUB_AI_BASE_URL`（OpenAI 兼容 API 的完整前缀，例如 `http://gateway:3425/v1`）和 `SKILLHUB_AI_MODEL`（网关公布的模型 ID）。需要认证的网关通过服务端密钥配置提供 `SKILLHUB_AI_API_KEY`。请求超时由 `SKILLHUB_AI_TIMEOUT` 控制，默认 `30s`。

按任务查找默认关闭。设置 `SKILLHUB_DISCOVERY_ENABLED=true` 并重启 `server` 后启用 `POST /api/v1/skills/discover`；Web 市场的任务模式还需在构建 Web 时设置 `VITE_SKILLHUB_DISCOVERY_ENABLED=true`。普通关键词搜索不依赖该开关，关闭后按任务查找不可用，已存技能与版本不受影响。

升级前记录服务端镜像摘要、环境配置、Redis 会话命名空间和 Flyway 当前版本，备份数据库并核对恢复流程。Flyway 会执行目标镜像包含的所有待执行迁移。`v0.2.30` 的最后一个迁移是 V139；`v0.2.31` 依次执行 V140–V145（V145 为任务发现示例迁移）；`v0.2.32` 依次执行 V146–V156（11 个 SQL 迁移，无 Java 迁移）。回退服务包时保留数据库、Redis 和对象存储，恢复旧应用配置并核对登录、下载及写入。回退应用不会撤销已执行的迁移。

升级验收在隔离环境覆盖了 PostgreSQL 16/17 的新建与旧库迁移。Java 21 服务复用了旧版创建的 Redis 登录会话；切回旧服务包后，同一用户和关键词搜索均返回 HTTP 200。模型验收使用合成任务，覆盖真实网关选取指定候选、超时、无效 JSON、未知和重复候选 ID。

在以 `v0.2.30` 为基线的隔离演练中，从 `v0.2.30` 标签构建的服务包在 PostgreSQL 16、Redis 7 与 MinIO 上完成了跨版本读写验证。旧库的 139 条迁移校验和全部保留。新旧实例共存期间，两端分别签发的会话与只读 Token 均能在另一端使用，私有技能 ZIP 的 SHA-256 一致，新版撤销的 Token 在旧版返回 401。回退应用后旧版能够创建用户和私有技能。校验和异常测试在恢复出的独立数据库副本上进行；篡改 V139 的校验和会阻止新服务启动。

合入组织 LDAP 登录前的 OpenAPI 对照中，框架升级前后均使用 OpenAPI 3.0.1，602 个路径和 703 个 HTTP 操作全部保留。Springdoc 对 44 个重名操作重新分配了 `operationId` 后缀。依赖生成方法名的外部 SDK 应比较新旧客户端。套件工作台条目与所有权转换条目使用独立组件。

### 7.1 请求限流配置

限流默认开启。未配置分类覆盖时，各接口使用代码中 `@RateLimit` 声明的默认值，现有部署无需调整。

可通过环境变量关闭全部限流，或按分类覆盖额度和时间窗口：

```bash
SKILLHUB_RATELIMIT_ENABLED=false
SKILLHUB_RATELIMIT_CATEGORIES_SEARCH_ANONYMOUS=100
SKILLHUB_RATELIMIT_CATEGORIES_SEARCH_AUTHENTICATED=300
SKILLHUB_RATELIMIT_CATEGORIES_SEARCH_WINDOW_SECONDS=60
```

支持的配置字段为 `authenticated`、`anonymous` 和 `window-seconds`。分类名称来自接口的
`@RateLimit(category = "...")`，例如 `search`、`download`、`publish` 和 `resolve`。只设置其中一个字段时，
其他字段仍回退到接口默认值。

Docker Compose 用户需要显式传入变量，宿主机环境变量不会自动注入容器：

```yaml
services:
  server:
    environment:
      SKILLHUB_RATELIMIT_CATEGORIES_SEARCH_ANONYMOUS: "100"
      SKILLHUB_RATELIMIT_CATEGORIES_SEARCH_AUTHENTICATED: "300"
      SKILLHUB_RATELIMIT_CATEGORIES_SEARCH_WINDOW_SECONDS: "60"
```

修改后重启 server 容器生效。超过额度时接口返回 HTTP `429`；该配置只调整阈值，不改变 Redis 限流算法或响应格式。

前端运行时配置通过 `web/runtime-config.js.template` 注入。与认证兼容层相关的新变量如下：

- `SKILLHUB_WEB_AUTH_DIRECT_ENABLED`
  - 是否在前端打开账号密码兼容接入层
  - 默认应为 `false`
- `SKILLHUB_WEB_AUTH_DIRECT_PROVIDER`
  - 前端调用 `/api/v1/auth/direct/login` 时使用的 provider，例如 `private-sso`
- `SKILLHUB_WEB_AUTH_SESSION_BOOTSTRAP_ENABLED`
  - 是否在前端打开企业 SSO 被动会话兼容入口
  - 默认应为 `false`
- `SKILLHUB_WEB_AUTH_SESSION_BOOTSTRAP_PROVIDER`
  - 前端调用 `/api/v1/auth/session/bootstrap` 时使用的 provider，例如 `private-sso`
- `SKILLHUB_WEB_AUTH_SESSION_BOOTSTRAP_AUTO`
  - 是否在登录页加载后自动尝试一次 bootstrap
  - 建议私有版初期保持 `false`
- `SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED`
  - 控制组织标识、邮箱查找和共享登录入口。启用企业钉钉或企业微信后，Web 容器会打开该入口。
  - 登录方式由后端按协议开关、组织白名单和连接状态返回。

注意：

- 前端密码兼容层打开之前，后端仍必须同步打开 `skillhub.auth.direct.enabled=true`
- 前端开关打开之前，后端仍必须同步打开 `skillhub.auth.session-bootstrap.enabled=true`
- 组织 OIDC 入口打开之前，后端必须同步打开 `SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED=true`，并配置回调地址、密钥和组织 allowlist
- 前后端任一侧未开启，都不会破坏原有登录方式；只会使该兼容入口不可用或不显示

开发环境：

- 本地命令与 `docker-compose.yml`
- 非敏感默认值可直接落库或写入本地配置

单机交付环境：

- 使用 `.env.release` 管理 Compose 变量
- 如果 GHCR 包保持私有，用户需要先 `docker login ghcr.io`
- 推荐将敏感变量放入 CI/CD Secret 或主机上的受控 `.env.release`
- 外部对象存储通过 `SKILLHUB_STORAGE_S3_*` 注入
- 前端反代和运行时 API 地址通过 `SKILLHUB_API_UPSTREAM` / `SKILLHUB_WEB_API_BASE_URL` 注入
- `SKILLHUB_TRUST_FORWARDED_PROTO` 默认保持 `false`。只有 Web 容器仅能经由可信
  TLS 终止代理访问，且该代理会覆盖客户端传入的 `X-Forwarded-Proto` 时才设为
  `true`；否则客户端可伪造协议并影响 OAuth 回调、重定向和安全 Cookie 判断
- Web 代理从收到的 `Host` 生成后端的 `Host` 和 `X-Forwarded-Host`，保留显式端口；
  客户端传入的 `Forwarded` 和 `X-Forwarded-Port` 会被清除，`X-Forwarded-Host`
  会被覆盖。外层代理必须保留完整公网 `Host`（含非默认端口，例如 Nginx 的
  `proxy_set_header Host $http_host;`），不能只靠这些被覆盖的转发头补端口。
  主机名可包含内部下划线，支持 IPv4 和括号 IPv6；歧义的 Host（含逗号、空白、
  用户信息、路径或非数字端口）会被拒绝。升级 Web 镜像并重新创建 Web 容器后生效。
- 如果通过网关部署在 `/skillhub/` 等子路径，需同时配置：
  - `SKILLHUB_WEB_BASE_PATH=/skillhub/`
  - `SKILLHUB_WEB_API_BASE_URL=/skillhub`
  - `SKILLHUB_PUBLIC_BASE_URL=https://example.com/skillhub`
  网关可以在转发到 Web 容器前将该前缀重写掉，但公网 URL 仍必须保留前缀，确保 OAuth、CLI 和 registry 链接正确。
- 如果要开放真实登录，再补充对应 Provider 的 client id/secret：
  - GitHub：`OAUTH2_GITHUB_CLIENT_ID` / `OAUTH2_GITHUB_CLIENT_SECRET`
  - GitLab：`OAUTH2_GITLAB_CLIENT_ID` / `OAUTH2_GITLAB_CLIENT_SECRET`（自建实例再设 `OAUTH2_GITLAB_BASE_URI`）
  - 飞书：`OAUTH2_FEISHU_CLIENT_ID` / `OAUTH2_FEISHU_CLIENT_SECRET`。
    Endpoint 默认配置为：
    - `OAUTH2_FEISHU_AUTHORIZATION_URI=https://accounts.feishu.cn/open-apis/authen/v1/authorize`
    - `OAUTH2_FEISHU_PROTOCOL_VERSION=v3`
    - `OAUTH2_FEISHU_TOKEN_URI=https://accounts.feishu.cn/oauth/v3/token`
    - `OAUTH2_FEISHU_USER_INFO_URI=https://open.feishu.cn/open-apis/authen/v1/user_info`
    - `OAUTH2_FEISHU_REDIRECT_URI=`（可选；Compose 默认根据
      `SKILLHUB_PUBLIC_BASE_URL` 生成 `/login/oauth2/code/feishu`，Helm/K8s 未设置时由
      Spring 使用 `{baseUrl}`；经过特殊反向代理或本地动态端口时应显式设置完整回调 URL）

    Lark 国际版、私有化部署或企业网关可分别覆盖这三个完整 endpoint；历史的
    `OAUTH2_FEISHU_AUTHORIZE_URI` / `OAUTH2_FEISHU_BASE_URI` 仍可作为 base-URI
    兼容回退。`OAUTH2_FEISHU_TOKEN_URI` 必须指向支持 JSON authorization-code
    exchange 的 endpoint。`OAUTH2_FEISHU_PROTOCOL_VERSION` 只允许 `v2` 或 `v3`，
    默认 `v3`，不会自动 fallback。
  - 钉钉：`OAUTH2_DINGTALK_CLIENT_ID` / `OAUTH2_DINGTALK_CLIENT_SECRET`
    （分别填应用的 AppKey 与 AppSecret）。在钉钉开发者后台登记
    `https://<公网域名>/login/oauth2/code/dingtalk`，并为用户信息接口开通所需权限。
    同时将钉钉开发者后台的“服务器出口 IP”配置为实际运行 SkillHub 后端并调用
    DingTalk API 的机器公网 IP；仅将回调域名或反向隧道服务器 IP 加入白名单并不能
    改变本地后端的出站 IP。使用 SSH 反向隧道做本地预览时，应临时加入本机出站 IP，
    或让后端出站流量经过已加入白名单的服务器；生产环境应只配置生产后端的固定出口 IP。
    `OAUTH2_DINGTALK_REDIRECT_URI` 可在动态端口或特殊反向代理场景显式覆盖；Compose
    默认根据 `SKILLHUB_PUBLIC_BASE_URL` 生成回调，Helm/K8s 未设置时由 Spring 使用
    `{baseUrl}`。国际版或网关场景可覆盖 `OAUTH2_DINGTALK_AUTHORIZE_URI` 与
    `OAUTH2_DINGTALK_BASE_URI`。

  留空即不展示该入口，无需改配置文件。注意：飞书和钉钉的邮箱都由企业管理员导入、
  未经用户确认，因此 `emailVerified` 恒为 false；若在 `application.yml` 中把
  `skillhub.access-policy.mode` 设为 `EMAIL_DOMAIN`，该策略会拒绝所有未验证邮箱，
  这两个入口的登录将一律失败。启用它们时请保留默认的 `OPEN` 或改用其他准入模式。

  启用飞书前，使用一个测试租户完成一次真实回调验收。不要把真实 client secret
  写入仓库、报告或聊天记录；只在受控的 `.env.release`、CI Secret 或 Kubernetes
  Secret 中注入：

  1. 在飞书自建应用中登记
     `https://<公网域名>/login/oauth2/code/feishu`，并开启用户信息所需权限；如果使用
     本地预览，则把 `OAUTH2_FEISHU_REDIRECT_URI` 设置为预览 Web 地址对应的完整回调 URL。
  2. 在受控环境设置 `OAUTH2_FEISHU_CLIENT_ID`、`OAUTH2_FEISHU_CLIENT_SECRET`，确认
     `OAUTH2_FEISHU_PROTOCOL_VERSION` 与 token endpoint 匹配，然后运行：

     ```bash
     make validate-release-config
     docker compose --env-file .env.release -f compose.release.yml up -d
     curl -fsS http://127.0.0.1:8080/actuator/health
     curl -fsS http://127.0.0.1:8080/api/v1/auth/methods
     ```

  3. 在登录页选择“飞书”，确认浏览器跳转到配置的授权域名；完成授权后应回到
     `/login/oauth2/code/feishu`，最终进入 `/` 或原始的 root-relative `returnTo`。
  4. 用同一个飞书账号再次登录，确认仍绑定同一个 SkillHub 账号；再用已禁用的
     SkillHub 账号登录，预期跳转 `/access-denied`，且不创建新 Session。
  5. 检查日志中只有 provider、HTTP 状态、错误码和阶段信息，不应出现 client secret、
     authorization code、access token、`open_id` 或上游错误文本：

     ```bash
     docker compose -f compose.release.yml logs --tail=200 server \
       | rg -i 'client_secret|authorization code|access[_-]?token|open_id|secret|token'
     ```

  本地 mock 回调只能证明 SkillHub 与协议形状的集成，不能替代上述真实租户验收。
  没有可用飞书租户时，应将该项记录为“未验证”，不要宣称 Feishu 登录已通过。

  钉钉登录使用同样的验收边界，但协议配置不同：在钉钉开发者后台创建企业内部
  H5 微应用，使用应用的 AppKey/AppSecret，进入“钉钉登录与分享”登记
  `https://<公网域名>/login/oauth2/code/dingtalk`，并开通个人信息读取权限。
  验收前设置：

  ```dotenv
  OAUTH2_DINGTALK_CLIENT_ID=<AppKey>
  OAUTH2_DINGTALK_CLIENT_SECRET=<AppSecret>
  OAUTH2_DINGTALK_REDIRECT_URI=https://<公网域名>/login/oauth2/code/dingtalk
  ```

  登录请求必须包含 `scope=openid` 和 `prompt=consent`，但配置文件不能声明 `openid`
  scope；实现会把它们仅写入外发授权 URL，避免 Spring 将回调路由到 OIDC。验收时应
  确认 token 请求为 JSON body，userinfo 请求使用 `x-acs-dingtalk-access-token`，重复
  登录仍绑定同一 `unionId`。上游失败时日志只记录 HTTP 状态、错误码、requiredScopes
  和 requestId，不记录 AppSecret、authorization code、access token、unionId 或完整错误正文。
  没有钉钉测试应用凭据时，这些只能标记为“协议测试通过、真实厂商往返未验证”。

### 7.1 钉钉配置示例

以下示例中的 `AppKey`、`AppSecret`、公网地址和出口 IP 都必须替换为部署环境的真实值。
不要把 `AppSecret` 提交到 Git、镜像或 HTML 报告。

#### Docker Compose release

在受保护的 `.env.release` 中设置：

```dotenv
# 浏览器访问地址，不带末尾斜杠
SKILLHUB_PUBLIC_BASE_URL=https://skills.example.com
SESSION_COOKIE_SECURE=true

# 钉钉企业内部 H5 微应用
OAUTH2_DINGTALK_CLIENT_ID=dingxxxxxxxx
OAUTH2_DINGTALK_CLIENT_SECRET=<从密钥管理系统注入>
OAUTH2_DINGTALK_REDIRECT_URI=https://skills.example.com/login/oauth2/code/dingtalk
OAUTH2_DINGTALK_AUTHORIZE_URI=https://login.dingtalk.com
OAUTH2_DINGTALK_BASE_URI=https://api.dingtalk.com
OAUTH2_DINGTALK_DISPLAY_NAME=钉钉
```

启动和检查：

```bash
make validate-release-config
docker compose --env-file .env.release -f compose.release.yml up -d
curl -fsS http://127.0.0.1:8080/actuator/health
curl -fsS http://127.0.0.1:8080/api/v1/auth/methods
```

钉钉后台必须同时配置：

1. “钉钉登录与分享”回调 URL：与 `OAUTH2_DINGTALK_REDIRECT_URI` 完全一致。
2. `Contact.User.Read` 个人信息读取权限，并将应用发布到当前版本。
3. 服务器出口 IP：填写运行 SkillHub 后端并访问 `api.dingtalk.com` 的真实公网出口。
4. 测试账号必须属于应用所属组织，并在应用可用范围内。

#### Helm 私有化部署

推荐使用 Kubernetes Secret，不把密钥写入 `values-production.yaml`：

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: skillhub-production-secret
  namespace: skillhub
type: Opaque
stringData:
  bootstrap-admin-password: "<固定随机密码>"
  skillhub-download-anon-cookie-secret: "<至少32字符随机值>"
  oauth2-dingtalk-client-id: "dingxxxxxxxx"
  oauth2-dingtalk-client-secret: "<从密钥管理系统注入>"
```

`values-production.yaml` 只放非敏感配置：

```yaml
images:
  registry: ghcr.io/iflytek
  tag: <固定发布版本>
  pullPolicy: IfNotPresent
publicBaseUrl: https://skills.example.com
session:
  cookieSecure: true
ingress:
  enabled: true
  className: nginx
  hosts:
    - host: skills.example.com
      paths:
        - path: /
          pathType: Prefix
  tls:
    - hosts:
        - skills.example.com
      secretName: skillhub-tls
oauth2:
  dingtalk:
    authorizeBaseUri: https://login.dingtalk.com
    apiBaseUri: https://api.dingtalk.com
    redirectUri: https://skills.example.com/login/oauth2/code/dingtalk
    displayName: 钉钉
```

安装或升级：

```bash
kubectl create namespace skillhub --dry-run=client -o yaml | kubectl apply -f -
kubectl apply -f skillhub-production-secret.yaml
helm upgrade --install skillhub ./charts/skillhub \
  --namespace skillhub \
  -f values-production.yaml \
  --set existingSecret=skillhub-production-secret
```

如果使用 Chart 自己创建 Secret，也可以在受保护的 values 文件中设置
`secrets.oauth2DingtalkClientId` 和 `secrets.oauth2DingtalkClientSecret`；生产环境优先使用
External Secrets、Sealed Secrets 或其他密钥注入方案。

#### 原生 Kubernetes/Kustomize

在 `deploy/k8s/base/secret.yaml.example` 对应的 Secret 中提供：

```yaml
stringData:
  oauth2-dingtalk-client-id: dingxxxxxxxx
  oauth2-dingtalk-client-secret: "<从密钥管理系统注入>"
```

再通过环境变量或 overlay 设置公开地址和回调：

```yaml
env:
  - name: SKILLHUB_PUBLIC_BASE_URL
    value: https://skills.example.com
  - name: OAUTH2_DINGTALK_REDIRECT_URI
    value: https://skills.example.com/login/oauth2/code/dingtalk
```

Kubernetes 集群节点或出口网关的公网 IP 必须加入钉钉服务器出口 IP 白名单。Ingress 只负责浏览器
回调可达性，不会替代后端出站 IP 白名单。
密码重置验证码使用独立发件人及安全流程，参见[SMTP 配置指南](19-smtp-password-reset-email-setup.md)；业务邮件按[邮件通知接入流程](notification-email.md)配置平台策略及用户订阅。

## 8 OIDC 登录配置

SkillHub 复用 Spring Security OAuth2 Client 的 OIDC 支持。前端不需要单独
配置回调页；登录页会从 `/api/v1/auth/methods` 读取后端暴露的
`OAUTH_REDIRECT` 方法并跳转到 `/oauth2/authorization/{registrationId}`。

生产环境接入 OIDC 时，为后端增加一组 OAuth2 client registration 配置即可。
下面以 `oidc` 作为 registration id：

```bash
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_CLIENT_ID=replace-me
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_CLIENT_SECRET=replace-me
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_PROVIDER=oidc
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_AUTHORIZATION_GRANT_TYPE=authorization_code
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_REDIRECT_URI={baseUrl}/login/oauth2/code/{registrationId}
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_SCOPE=openid,profile,email
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_CLIENT_NAME=OIDC
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_OIDC_ISSUER_URI=https://idp.example.com/realms/skillhub
```

要接入多个 OIDC IdP，使用不同 registration id，例如 `okta`、`keycloak`，
并把上面的环境变量中的 `OIDC` 替换为对应大写 id。registration id 会作为
`identity_binding.provider_code`，请保持稳定。

> **警告：Registration ID 冲突**
>
> 每个 OIDC 提供商必须使用唯一的 registration ID。Registration ID 作为
> `identity_binding.provider_code` 存储在数据库中，用于将外部身份映射到平台
> 用户。如果两个不同的 IdP 使用了相同的 registration ID（例如都使用 `oidc`），
> 会导致不同 IdP 的用户 `sub` 值空间混用，可能出现身份绑定错误或账户冲突。
>
> 建议使用有意义的 registration ID，例如 `okta`、`keycloak`、`azure-ad`，
> 而不是通用的 `oidc`。一旦投入使用，不要更改 registration ID，否则现有用户
> 将无法登录。

Docker Compose 发布模板默认只透传常用变量。若使用 OIDC，请通过 compose
override 或部署平台环境变量把上述 `SPRING_SECURITY_*` 变量注入 `server`
容器。Kubernetes 部署同理，将这些变量放入 `backend-deployment.yaml` 的
`server` 容器环境变量或统一的配置管理系统中。

### 8.1 企业 OIDC 登录连接管理

企业登录连接从组织管理页面配置。启用前，为所有后端实例从部署环境的密钥管理系统注入一套相同的加密配置：

| 环境变量 | 用途 |
|---|---|
| `SKILLHUB_ENTERPRISE_OIDC_ENABLED` | 默认 `false`。设为 `true` 后，授权的组织管理员可以配置和测试连接。 |
| `SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID` | 写入新密钥时使用的加密密钥标识。 |
| `SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS` | 逗号分隔的 `id:Base64` 项，每个值解码后必须为 32 字节。保留仍有关联密文的旧密钥。 |
| `SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST` | 逗号分隔的私有身份源确切主机名。默认空，使用标准 TLS 校验。 |
| `SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED` | 默认 `false`。设为 `true` 后，试点组织的组织 OIDC 或飞书连接可以发起员工登录。 |
| `SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED` | 默认 `false`。设为 `true` 且登录开关已打开后，试点成员可以为已有账号绑定组织 OIDC 或飞书身份。 |

Compose 使用 override 注入这些后端环境变量。Kubernetes 可通过 Secret 引用注入加密密钥。
管理开关开启后仍需通过一次密钥录入确认加密配置有效。配置缺失或格式无效时，服务拒绝写入密钥。

组织所有者可以委派身份管理员和密钥管理员角色。身份管理员创建草稿，密钥管理员核对发行方（issuer）和客户端 ID 后录入客户端密钥。测试通过后，身份管理员可以激活该版本。连接探测校验 OIDC 元数据和 JWKS，凭据是否可用于授权码交换由后续员工登录验收确认。飞书组织连接使用同一套企业登录开关和组织白名单；其身份事实以连接内 `open_id` 为主体，租户必须命中连接的租户允许列表，邮箱始终标记为未验证。

这一阶段的激活仅选定连接版本。匿名企业登录入口仍需后续登录功能启用。关闭管理开关会停止连接写入和探测，保留组织功能和已保存的版本。

#### 8.1.1 钉钉与企业微信内部应用

使用企业内部应用。公共钉钉登录只识别平台账号，不提供组织成员资格。部署前完成数据库备份，在所有实例使用相同的加密密钥、共享 Redis、会话命名空间和 HTTPS 公开地址。先把身份核心设为 `ACTIVE`，启用 `SKILLHUB_ENTERPRISE_OIDC_ENABLED`，填写 `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST`（组织 ID）和与外部基址完全相同的 `SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI`。先在一个测试组织开放。下列开关默认关闭，可独立于 OIDC 员工登录启用。

| 应用 | Compose 环境变量 | Helm 值 | 成员核验 |
|---|---|---|---|
| 钉钉企业内部应用 | 复用 `SKILLHUB_ENTERPRISE_OIDC_ENABLED`、`SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED` 和 `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST` | 复用企业 OIDC 登录开关与组织白名单 | 配置企业内部应用 AppKey/AppSecret，登记连接回调地址并开通个人信息和成员读取权限。按该应用返回的 `unionId` 预登记，邮箱和手机号不作为已验证身份。详见 8.2.4。 |
| 企业微信内部自建应用 | `SKILLHUB_ENTERPRISE_WECOM_LOGIN_ENABLED` | `server.enterpriseOidc.wecomLoginEnabled` | 配置 CorpId 和数字 AgentId。开通[企业微信授权登录](https://developer.work.weixin.qq.com/document/path/98171)，设置回调域名、可信出口 IP 和应用可见范围，允许应用读取成员。按内部 `UserId` 预登记，访客 OpenId 不可使用。 |

1. 身份管理员进入「组织 → 身份接入 → 登录连接」，新建企业应用并填写显示名称。把详情中的回调地址登记到钉钉，或在企业微信配置对应的可信域名。密钥管理员核对企业和应用后单独录入密钥，页面不回显密钥。
2. 测试凭证后，使用授权范围内的企业成员本人试登，核对脱敏结果，再显式启用该版本。试登不授予访问权限。更换企业或应用须另建连接。轮换密钥后重新测试和试登，失败时保留上一活动版本。
3. 新员工先预登记，再通过组织短名、已验证邮箱域名或组织分享链接选择应用。确认组织、账号及目标资源后登录。已有成员从「我的组织」绑定，需开启 `SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED` 并用当前密码或既有企业 OIDC 验证本人，后者还需要启用原 OIDC 登录。目录同步不代替绑定或权限审批。
4. 用同一员工重登，核对账号 ID 与团队文件权限。离职先停用成员，标识可能重用时先撤销原关联并在新连接重新登记。紧急止损先暂停连接，在各节点用旧会话请求受保护资源；恢复后须重新登录。确认独立连接正常后才收回部署开关。不要在代理日志记录授权码、回调查询串和 Cookie。

#### 8.1.2 主动目录读取配置

定时预览由 `SKILLHUB_IDENTITY_DIRECTORY_PULL_SCHEDULING_ENABLED` 控制，默认关闭。开启后还需按来源配置计划。定时读取不应用差异。SCIM 推送沿用原路径，团队授权映射仍须单独确认。

把 `skillhub.identity.directory-pull.profiles` 放入仅部署管理员可修改的 Spring 配置文件 `directory.yml`。仅向后端只读挂载，不把含凭证的配置保存到 Git、ConfigMap 或 Helm values。Compose 可在私有 override 中为 `server` 增加如下配置。

```yaml
services:
  server:
    environment:
      SPRING_CONFIG_IMPORT: file:/etc/skillhub/directory/directory.yml
    volumes:
      - ./private/directory.yml:/etc/skillhub/directory/directory.yml:ro
```

Helm 设置 `server.directoryPull.profilesSecretName` 指向包含 `directory.yml` 的现有 Secret，按需启用 `server.directoryPull.schedulingEnabled`。原生 Kubernetes 使用同一 Secret 和文件路径，在后端 overlay 中挂载并声明上述导入变量。所有节点使用同一份配置，变更时按来源更新版本并重启后端，核对新预览后才批准。回退前先暂停相应计划并关闭调度。

### 8.1.3 强制企业登录策略与设置链接

强制企业登录由组织管理员在组织「身份与登录」页配置，默认保持可选登录。开启前须有活动企业连接、探测通过且当前修订完成实时试登，并使用本组织企业登录验证当前会话。平台 `SUPER_ADMIN` 可在「组织登录应急暂停」页录入原因执行应急暂停或恢复可选登录。连接激活新修订、暂停、恢复或停用会自动暂停强制策略并回退可选登录，不会自动恢复；回退镜像或恢复数据库前先确认策略状态和审计记录。

临时设置链接只保存令牌 SHA-256 摘要，令牌只能换取一次设置会话，支持域名验证、OIDC 连接草稿与只写密钥、目录只读和预留目录密钥范围；不能激活连接、修改策略、管理成员或读取已有密钥。设置会话沿用共享 HTTP 会话基础设施，生产部署必须保证 Redis 会话命名空间与节点一致。V157 `organization_login_policy`、V158 `organization_setup_link` 和 V159 `organization_setup_link.redeemed_at` 只新增表和列，不改动既有连接、绑定、成员和授权表；回退镜像前先撤销活动设置链接并暂停强制策略，确认旧版本可读取迁移后的表结构，数据库迁移不通过换镜像回滚。

### 8.2 企业 OIDC 登录试点

员工登录有独立试点开关和组织名单。后端的 `SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI` 使用外部 HTTPS 地址，子路径部署时包含与 Web 一致的前缀。身份源登记该公开地址下的 `/api/v1/auth/enterprise/{publicHandle}/callback`。

员工从组织登录发起认证，返回后会看到组织和企业账号。即使身份源复用已有登录会话，也要在 SkillHub 点击「继续登录」才建立会话。「换个账号」会请求身份源重新认证，取消会保留未使用的首登预授权。试点配置和验收边界见 [企业 OIDC 登录设计](../openspec/changes/enterprise-identity-r1c-oidc-login/design.md)。

对于已由 SCIM 供给、尚未登录的员工，身份管理员（`IDENTITY_ADMIN`）可在组织的目录管理页打开「OIDC 首次登录」。选择员工及已启用的组织 OIDC 连接，填写身份源为该客户端签发的精确 `sub` 值。请从身份源核对该值，邮箱、用户名和 SCIM `externalId` 都不能代替此项核对。登记有误时，可在员工首登前撤销。

登记前核对页面显示的活动 issuer 和客户端 ID。如果连接配置在选中后更新，请重新选择并核对新版本，再提交。暂停或移除目录员工、关闭目录供给后，身份管理员仍可在此撤销尚未使用的登记。SCIM 恢复已绑定员工时沿用其原有账号，员工可以在组织和账号仍有效时重新登录。

撤销会保留记录。同一连接及 issuer 下已撤销的 `sub` 无法再次登记，确认撤销前应核对身份源。滚动升级时，等所有处理 OIDC 登录的后端实例均支持 V139 后再开始登记。首登产生 `CONSUMED` 状态后，旧版本无法读取该状态，回退前需评估这些记录。

如果员工第一次登录就需要使用团队 Skill，请在首登前将目录成员加入目标群组，在组织的 Namespace 映射中选择团队和角色，预览并应用。打开员工详情，核对待首登批准和目标角色。只有预览记录时，员工尚未获得批准。

滚动升级时，等 V141 迁移完成、所有处理映射和企业登录的实例均已升级后，再开始提前授权。V141 创建待首登批准表，并在同一迁移内安装让仍有效的批准在 SCIM 员工改名或轮换目录凭证后继续有效的触发器。升级前已失效的批准需要重新预览并应用。员工移出组后又加入、员工或目录连接暂停后又恢复，也需要重新批准。

员工通过登记的 OIDC 身份完成认证并确认后，SkillHub 激活原目录成员记录。经提前批准且届时仍有效的映射在首次会话即可使用。验收普通 `MEMBER` 时，选择已发布、可见范围为 `NAMESPACE_ONLY`（仅命名空间）的 Skill，打开详情并读取 `SKILL.md`。`PRIVATE` 的读取另有所有者或管理角色要求。已获权员工移组后，再次预览并应用以收回目录授权，独立手工授权继续生效。

#### 8.2.1 企业员工接入试点操作手册

试点前由发布负责人和组织所有者确认组织 ID、身份管理员、密钥管理员、目录来源负责人、Namespace 管理员、合成验收账号、观察窗口及停止负责人。记录候选版本、部署前各实例的有效配置以及数据库备份和恢复验证结果。实际企业试点的组织、负责人、账号和窗口待确认。放行标准见[企业身份实施路线图](../openspec/changes/enterprise-identity-platform/rollout-plan.md)。

V140 为 `identity_session_origin` 增加按组织和登录连接查询最近认证时间的索引，并补充会话的连接修订、CAS 与 SAML 撤销快照列。PostgreSQL 在创建索引期间允许读取，但会阻塞该表的写入。企业会话历史较多时，先在相近数据量的副本上测量迁移耗时，再安排低流量升级窗口。

##### 配置并启用

1. 部署候选版本并确认全部服务端和 Web 实例已更新。确认身份核心已按独立流程进入 `ACTIVE`，旧登录仍可使用，服务端健康，且启用前可通过既有管理员会话管理组织。
2. 后端注入 `SKILLHUB_ENTERPRISE_OIDC_ENABLED=true`、`SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED=true`、`SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI` 和 `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST`。目录使用 `SKILLHUB_IDENTITY_DIRECTORY_ENABLED=true`、`SKILLHUB_IDENTITY_DIRECTORY_GROUPS_ENABLED=true`、`SKILLHUB_IDENTITY_DIRECTORY_ORGANIZATION_ALLOWLIST`。两个名单均加入试点组织 ID，并保留已批准的既有组织。Web 运行时设 `SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED=true`。

   Compose 通过 override 向 `server` 和 `web` 注入对应变量。Helm 使用 `server.extraEnv` 和 `web.extraEnv`，机密采用部署系统的 Secret 注入。滚动更新实例，从外部 HTTPS 入口核对 Web 的 `runtime-config.js`，并确认试点组织和范围外组织的登录、目录入口符合预期。参考[服务端配置绑定](../server/skillhub-app/src/main/resources/application.yml)、[Web 运行时配置](../web/docker-entrypoint.d/30-runtime-config.sh)和 [Helm 配置](../charts/skillhub/values.yaml)。

3. 在组织内为每个身份源分别建立 OIDC 连接和独立保密客户端。启用 Authorization Code、PKCE S256 及 `openid profile email`，登记连接返回的精确 HTTPS 回调。核对发现文档的 `issuer`、授权端点、Token 端点和 JWKS，确保浏览器与服务端均能验证相应证书及主机名。Keycloak 使用 realm 的发行方。Casdoor 使用其发现文档返回的发行方，并在应用中检查实际签发的 `sub`。私网身份源使用确切主机名加入允许名单。密钥管理员录入 client secret，身份管理员探测并激活。参阅 [Keycloak OIDC endpoints](https://www.keycloak.org/securing-apps/oidc-layers) 和 [Casdoor OIDC client](https://casdoor.org/docs/how-to-connect/oidc-client/)。
   企业登录使用组织连接的发现文档和 Token 端点。客户端须支持通过表单提交 client secret（`client_secret_post`），并返回可使用发现文档中 JWKS 验签的 ID Token。参考[企业登录协议适配器](../server/skillhub-auth/src/main/java/com/iflytek/skillhub/auth/connection/oidc/OidcLoginProtocolClient.java)。
4. 在组织目录页面创建并激活专用入站 SCIM 连接，将连接的 SCIM 基址及初始令牌交给目录负责人。在验收中使用专用 SCIM 来源和合成员工，登记 `externalId`、来源、成员 ID 和测试群组。以该客户端实签的 `sub` 和当前活动连接版本在「员工」页登记首登。预授权所用身份源、客户端和 subject 必须取自同一次核对。

##### 观察和验收

1. 针对每个身份源，从员工页核对目录成员和待首登状态。用独立浏览器会话在身份源实际认证并在 SkillHub 确认。核对原成员 ID、账号关联和会话用户 ID，注销再登录后仍为同一账号。记录连接 ID、活动版本、成员 ID、请求 ID、时间及结果，保存脱敏证据。
2. 建立群组到 Namespace 的映射并预览。核对员工页中的目录群组和待应用影响，确认后应用，再从员工页和私有 Skill 的实际读请求核对授权。移组后再次预览，核对目录事实已变、已应用权限仍待收回。预览过期或报冲突时重新生成并核对，再应用和复查。用原员工会话读取两个私有 Skill，确认目录授权收回后，只有独立手工授权覆盖的访问仍生效。
3. 从原 SCIM 来源暂停已关联员工，检查员工页状态、既有会话的受保护请求与新的登录请求。恢复同一 SCIM 资源后再次验证成员 ID 和会话用户 ID。暂停 OIDC 连接，确认其登录入口和新认证受阻，恢复连接后再次核对登录。另用尚未首登的合成成员验证关闭目录供给后仍可撤销待用登记。
4. 观察窗口内记录登录拒绝、异常身份合并、会话权限仍存、跨组织访问、意外授权变更、SCIM 错误和映射失败。出现越权、账号冲突、身份或授权漂移、撤权失败时立即停止扩大名单并执行止损。用组织、连接、成员和请求 ID 关联审计与应用日志。避免在证据中保存密码、令牌、授权码和完整身份声明。

##### 停止、回退与授权回收

1. 暂停受影响的 OIDC 连接并停止发送新员工首登通知，验证新登录受阻。需要按组织关闭入口时，从后端企业 allowlist 中移除该组织并滚动应用。需要全局停止企业登录时关闭 `SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED`。只有所有组织均退出时才关闭共享 Web 入口。用组织外及仍在试点的账号分别核对实际范围。
2. 停止常规上游写入，按来源暂停需要立即停止访问的成员，核对已登录会话的受保护请求。逐个撤销未使用的首登登记，保留已有身份关联及审计记录。目录供给关闭后，身份管理员仍可撤销待用登记。
3. 保持目录连接和映射处于活动状态，由目录负责人从试点群组移除试点员工。预览并显式应用对应映射，核对目录授权已撤回、现存手工授权符合预期，再停用映射或目录连接。若试点映射永久退役，可由有权管理员归档映射并核查归档记录中的撤权结果。然后从目录 allowlist 中移除试点组织，撤销试点 SCIM 凭据与身份源客户端密钥，核对连接停用及凭据失效。参考[映射操作](../server/skillhub-app/src/main/java/com/iflytek/skillhub/service/organization/NamespaceEntitlementAppService.java)。
4. 按发布记录恢复开关和名单并复查有效配置。应用镜像回退前检查数据库兼容性及本节所述 V139 `CONSUMED` 状态。发现不兼容时，使用当前候选执行配置回退，另按审批执行数据恢复方案。保留数据库和审计证据，记录恢复批准、实际执行及操作后的访问验证结果。

#### 8.2.2 组织飞书登录接入

组织飞书登录复用企业登录试点开关和组织白名单，不使用公共飞书 OAuth 配置。启用前先确认所有后端实例的 `SKILLHUB_ENTERPRISE_OIDC_ENABLED=true`、`SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED=true`、`SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI` 和 `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST` 一致，且 Web 运行时从外部 HTTPS 入口读取到 `SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED=true`。子路径部署时，回调地址必须包含与 Web 一致的路径前缀。

在组织管理页为每个租户创建飞书登录连接，填写飞书自建应用的 App ID 和 App Secret，明确允许的租户 `tenant_key`。自定义授权、Token 或 user-info 端点仅用于 Lark 国际版、私有化网关或本地参考服务；外网端点必须使用 HTTPS，历史 base-URI 兼容回退不得在新部署中使用。密钥管理员录入 App Secret 后，连接探测会执行真实 token exchange 和 user-info 检查，只有探测通过且版本被激活后，员工登录入口才可用。

飞书回调地址必须是 `SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI` 下的 `/api/v1/auth/enterprise/{publicHandle}/callback`。在飞书自建应用中登记该地址，并开启 `contact:user.base:readonly` 等登录所需权限。员工完成飞书授权后会先进入组织和企业账号确认页，只有点击「继续登录」才建立 SkillHub 会话。重复登录、换绑、缺失 `open_id`、错误租户或回调无效都必须失败且不写入身份；失败路径只记录可定位的请求 ID、连接和阶段，不记录 App Secret、授权码、access token 或完整身份声明。

启用前用独立合成账号完成一轮真实飞书回调验收，核对首登、重复登录、已有账号绑定、连接暂停与恢复。没有可用飞书租户时，该项应记录为「未验证」，不要把协议夹具或本地参考服务验收称为真实飞书接入。

#### 8.2.3 企业登录故障诊断

按「配置生效 → 服务健康 → 外部往返 → 会话与撤权」的顺序排查，避免用重启掩盖配置不一致。

1. 核对 `.env.release` 和所有实例环境：`SKILLHUB_ENTERPRISE_OIDC_ENABLED`、`SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED`、`SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED`、`SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI`、`SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST`、`SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST` 必须在各后端实例一致。运行 `make validate-release-config`，确认密钥信封格式、回调地址与公共 HTTPS 地址匹配。
2. 从外部 HTTPS 入口读取 Web 运行时配置，确认 `authEnterpriseOidcEnabled` 与后端登录开关一致；从服务端核对连接的 `publicHandle`、活动版本、状态、探测结果和 `lastTestedRevisionId`。
3. 调用 `/api/v1/auth/methods` 和 `/actuator/health`，确认登录入口与服务健康。检查企业连接详情中的 `health.failureReason`；OIDC 连接关注元数据、JWKS 和 issuer/audience，飞书连接关注 App ID/Secret、租户和回调地址。
4. 结合 `requestId`、组织 ID、连接 ID、成员 ID 和阶段定位日志。失败日志应包含 HTTP 状态、业务错误码、阶段和请求 ID，不应包含 App Secret、client secret、授权码、access token、`open_id` 或完整上游错误正文。飞书授权页不可达时先核对公网回调地址、TLS 终止和出站网络；服务端无法访问上游时再核对 DNS、TLS 信任、私网主机允许名单和出口策略。
5. 绑定失败先核对会话、成员权限版本、证明过期、目标连接与活跃版本；登录失败先暂停或停用对应连接，停止扩大白名单，再按迁移版本和数据库兼容性决定是否回退镜像或执行配置回退。

#### 8.2.4 组织钉钉登录接入

组织钉钉登录面向企业内部应用，默认关闭并复用现有企业登录试点开关、组织白名单、身份核心和密钥信封，不新增独立的 `SKILLHUB_AUTH_ENTERPRISE_DINGTALK_*` 变量，也不使用公共钉钉登录的 `OAUTH2_DINGTALK_*` 配置。启用前确认所有后端实例的 `SKILLHUB_ENTERPRISE_OIDC_ENABLED=true`、`SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED=true`、`SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI` 与 `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST` 一致，Web 运行时从外部 HTTPS 入口读取到 `SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED=true`，并确认身份核心为 `ACTIVE`。子路径部署时回调地址必须包含与 Web 一致的路径前缀。若需启用已有账号本人绑定，另行设置 `SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED=true`，并在服务端与 Web 全部更新完成后再开启。

在组织管理页创建或修订钉钉连接，填写企业内部应用的 `appKey`，由密钥管理员通过既有密钥录入接口写入 `appSecret`，值只保存在连接密钥信封中，修订 JSON、响应、日志和审计 detail 不包含密钥。授权端点、Token 交换、用户信息、企业访问令牌和成员查询默认使用钉钉官方地址：

| 用途 | 默认地址 |
| --- | --- |
| 浏览器授权 | `https://login.dingtalk.com/oauth2/auth` |
| 用户令牌交换 | `https://api.dingtalk.com/v1.0/oauth2/userAccessToken` |
| 通讯录个人信息 | `https://api.dingtalk.com/v1.0/contact/users/me` |
| 企业访问令牌 | `https://api.dingtalk.com/v1.0/oauth2/accessToken` |
| 企业成员查询 | `https://oapi.dingtalk.com/topapi/user/getbyunionid` |

私有网关或本地参考服务可在连接里覆盖上述端点；覆盖值必须为 HTTPS，仅回环测试地址允许 HTTP，且不允许用户信息、查询串或 fragment。自定义端点解析到私网地址或回环地址时，主机名必须显式列在 `SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST` 中，否则连接探测和登录会被拒绝；回环地址仅用于本地验证。端点覆盖不改变以 `appKey` 绑定的身份域；已激活连接不能修改 `appKey`，需要更换应用时创建新连接并重新登记/绑定员工。钉钉连接启用前必须先在待启用修订上完成一次成功的真实试登；仅 AppKey/AppSecret 探测通过不能解锁启用。

钉钉应用需在开发者后台安全设置中登记与公开回调基址一致的 `/api/v1/auth/enterprise/{publicHandle}/callback`（含子路径），并申请成员信息读权限和 `Contact.User.Read` 通讯录个人信息读权限。SkillHub 发起浏览器授权时使用 `scope=openid` 和 `prompt=consent`；回调后使用授权码请求 `userAccessToken`，再以 `x-acs-dingtalk-access-token` 读取用户信息中的 `unionId`，最后以应用凭据请求企业内部应用访问令牌，并调用 `topapi/user/getbyunionid` 校验 `result.contact_type` 为 `0`（企业内部员工）。错误码 `60121`、外部联系人、缺失 `unionId`、非预期企业成员或上游失败均拒绝登录；`openId` 和 `userId` 不作为回退主体。

`unionId` 是唯一稳定主体并按组织、连接和 `https://api.dingtalk.com/apps/{appKey}` 身份域定位。邮箱和手机号虽然可能出现在钉钉响应中，但始终视为未验证，不参与账号合并、接管或冲突判定；首登必须先由管理员预登记准确的 `unionId`，已有账号必须用本地密码或原绑定组织 OIDC 新鲜验证并在确认页显式绑定。企业访问令牌仅在进程内按连接修订与密钥摘要短时缓存，到期或修订/密钥变更后丢弃，不持久化、不进入会话或日志。钉钉登录、绑定、登记、修订和拒绝沿用既有审计动作，detail 只包含组织、连接、修订、结果分类、脱敏主体预览和请求 ID，不写入授权码、访问令牌、企业令牌、`state`、原始响应或完整身份属性。

启用前建议用参考服务或一次“实时试登”验证授权、回调、首登、重复登录、已有账号绑定、连接暂停/恢复、本地退出与跨节点撤权；页面反馈只显示本地化分类和请求 ID。真实企业接入必须由企业管理员提供并登记的应用 `appKey`/`appSecret`，用实际企业成员完成验收；本地参考服务或协议夹具不能替代真实企业验收。V150 迁移仅新增 `login_connection_revision.dingtalk_config`、`login_connection.dingtalk_revoked_at` 和 `identity_session_origin.dingtalk_connection_revoked_at`，不改动既有修订和绑定；回退到旧镜像前先暂停钉钉连接并确认旧版本可读取迁移后的表结构，保留修订、绑定与审计，不执行破坏性数据库回退。

### 8.3 组织 OIDC / 飞书首次绑定

服务端的 `SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED` 默认关闭。要在组织 OIDC、飞书或钉钉试点启用员工本人绑定，沿用该试点的组织名单、企业登录开关及 ACTIVE 身份核心，为服务端单独配置此开关。滚动升级时，待服务端和 Web 全部完成更新后再启用。需要回退时先关闭该开关，正在进行的绑定会失效，已建立的绑定沿用现有登录规则。

「我的组织」只向符合试点条件且有可用企业连接的有效成员展示「绑定企业账号」。员工从该入口选择连接后，可以重新验证当前 SkillHub 本地密码，也可以使用已有的组织 OIDC 新鲜认证作为原账号证明。飞书和钉钉组织连接同样支持这两种证明：本地密码路径适用于有本地密码的账号；没有本地密码、已通过组织 OIDC 登录的账号，可让 SkillHub 发起一次带 `prompt=login` 和 `max_age=0` 的原 OIDC 重认证，再进入飞书或钉钉授权。绑定证明会校验浏览器会话、成员权限版本、证明过期、目标连接和活跃版本；飞书回调会校验飞书租户与 `open_id`，钉钉回调会校验应用与企业成员归属，并要求在确认页显式确认。确认后保留当前 SkillHub 会话，下次可使用所关联的组织身份登录。

#### 8.3.1 默认加入团队 Namespace

`SKILLHUB_NAMESPACE_ENROLLMENT_ENABLED` 默认关闭。所有负责激活、绑定、鉴权和管理操作的服务端实例完成升级后，再在 `.env.release` 设置 `SKILLHUB_NAMESPACE_ENROLLMENT_ENABLED=true` 并重启 `server`。升级不自动为已有账号入会。功能开启后，在组织或平台管理端创建策略，选择已有且启用的团队 Namespace，再核对作用范围并启用。所有默认入会和回填均授予 `MEMBER`。

- 在组织的企业接入总览选择「新员工默认团队」配置组织策略。有效的企业绑定和组织成员关系决定入会资格。已有个人账号第一次完成本组织的已验证绑定也可以命中。创建、管理和回填要求组织所有者同时是各受影响 Namespace 的所有者。
- 部署级策略由平台超级管理员管理。选择外部身份范围时，逐项确认服务端配置的来源。启用全部账号范围时，确认业务确实需要覆盖本地注册和来源不明的活跃账号。该范围只能依据 SkillHub 当前记录的账户和绑定状态判断，企业需要随组织离职自动撤权时使用组织策略。
- 对存量用户先预览，复核账号、目标和跳过原因，再确认应用。组织员工还须有该组织内的有效企业身份绑定。操作页显示各目标结果和可重试项。已永久撤权的员工须逐人重新选择和确认。
- 回填预览有效期为 30 分钟。过期后可重新生成。未生成确认批次的预览及账号与团队明细在过期 24 小时后分批清理。默认每分钟清理一次，每轮至多处理 16 份预览并删除 500 条明细。默认入会开关关闭期间也会继续清理。已确认批次及其明细、授权和审计保留。
- 临时暂停组织成员会使该组织来源的团队角色失效。恢复原成员与原绑定时可恢复原授权。离职、换绑、明确撤权、策略归档或移除目标后，原授权不会自动恢复。确认归档或移除前复核影响人数。手工和目录授权各自沿用原规则。
- 换代补发前先完成 V142 迁移及全部服务端实例的升级。在已归档的组织策略上创建并启用后继策略，预览和确认换代补发。批量补发仅适用于前后策略共有的团队以及仅因旧策略归档失去授权、资格仍连续有效的员工。旧授权在归档时终止，合格员工在新授权提交后恢复访问。个人撤权、离职、换绑或历史证据不足的员工需单独复核。
- 暂停策略或关闭部署开关时，核对旧预览无法再写入，新员工不再自动入会。已经生效的授权仍按当前身份资格判断。切回旧镜像前先停止新增与在途操作并核对影响。旧镜像不识别默认入会来源，因此该来源的成员权限会暂时不可用。保留数据库与审计，重新升级时复核策略是否仍有效。

验收使用独立的合成账号和已发布的 `NAMESPACE_ONLY` Skill。分别检查首次会话能否读取 `SKILL.md`、停用后原企业和公共会话的新请求是否失去该来源权限，以及独立手工或目录角色是否仍生效。已签发的下载 URL 仍按原有有效期处理。场景见 [默认入会 OpenSpec](../openspec/changes/add-default-namespace-membership/specs/default-namespace-membership/spec.md)。

### 8.4 Skill 交接与成员离开后的责任转换

应用本身的两个开关仍默认 `false`（裸跑 jar 时行为不变），但**发布清单已经开启**：
`compose.release.yml`（`${SKILLHUB_HANDOVER_ENABLED:-true}`）、Helm 的
`server.handoverEnabled` / `server.ownershipConversionEnabled`（默认 `true`）、以及
`deploy/k8s/base` 的 ConfigMap。需要保持旧行为时在对应清单里显式设为 `false`。

| 环境变量 | 用途 |
|---|---|
| `SKILLHUB_HANDOVER_ENABLED` | 应用默认 `false`，发布清单默认 `true`。开启后浏览器会话可以发起、接受、拒绝和撤销 Skill 交接。Token 始终不允许。 |
| `SKILLHUB_OWNERSHIP_CONVERSION_ENABLED` | 应用默认 `false`，发布清单默认 `true`。开启后后台任务才会把移除成员登记的责任真正转换。关闭时只登记不转换，登记产生的临时限制仍然生效。 |
| `SKILLHUB_OWNERSHIP_CONVERSION_BATCH_SIZE` | 默认 `50`。每轮处理的登记项上限。 |
| `SKILLHUB_OWNERSHIP_CONVERSION_INTERVAL_MS` | 默认 `60000`。两轮之间的固定间隔。 |
| `SKILLHUB_OWNERSHIP_CONVERSION_INITIAL_DELAY_MS` | 默认 `30000`。启动后首次执行前的延迟。 |

升级不会转换任何历史 Skill：所有者已不是成员的历史记录保持用户所有，出现在命名空间管理的「责任待处理」列表里，由 OWNER/ADMIN 或 SUPER_ADMIN 显式处理并留审计。转换只处理移除事件登记时列出的记录，且只在 `ownership_revision` 未变化时生效。

已有部署升级到带本节点的版本时，转换开关会在启动后约 30 秒开始处理积压的移除登记，每 60 秒一批、每批 50 项。升级前先看命名空间成员页的「责任转换进度」了解待处理量；不希望自动处理时，在升级前把 `SKILLHUB_OWNERSHIP_CONVERSION_ENABLED` 设为 `false`，观察完登记量再打开。

**回滚边界**：只要还没有任何 `ownership_type = 'NAMESPACE'` 的 Skill，回退到旧版本二进制是安全的。一旦出现第一条命名空间所有的 Skill，旧二进制不再受支持（它假设 `owner_id` 永远非空）；此时受支持的回退方式是在当前二进制上关闭这两个开关，已转换的记录仍然可读。

下载链接不受交接影响：移除或交接前签发的预签名 URL 在 `SKILLHUB_STORAGE_S3_PRESIGN_EXPIRY`（默认 `PT10M`）内仍可用，之后的新请求按当前授权判断。

### 8.5 组织 LDAP / Active Directory 登录

组织 LDAP 连接默认关闭。使用本文的企业密钥封装配置，在所有服务端实例完成 V143 和应用升级后，先为指定组织启用。登录流量进入 SkillHub 的入口须使用 HTTPS。连接到目录使用 `ldaps://` 或强制 StartTLS 的 `ldap://`。私有 CA 通过部署方受管 JVM TrustStore 安装，保留主机名验证。批准的域名应由部署方管理，并用出站网络策略限制目录目标。

给服务端设置 `SKILLHUB_IDENTITY_CORE_MODE=ACTIVE`、`SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST`（组织 ID）、`SKILLHUB_AUTH_ENTERPRISE_LDAP_ENABLED=true` 与 `SKILLHUB_AUTH_ENTERPRISE_LDAP_ALLOWED_ORGANIZATIONS`（组织短名，逗号分隔）。自助绑定另需 `SKILLHUB_AUTH_ENTERPRISE_LDAP_SELF_LINK_ENABLED=true`。部署方通过 Spring 配置提供批准的目录身份域及确切端点，例如：

```yaml
skillhub:
  auth:
    enterprise:
      ldap:
        approved-endpoints:
          company-directory:
            - ldaps://directory.example.com:636
            - ldap://directory.example.com:389
          staff-outpost:
            - ldaps://ldap.example.org:636
        approved-authentik-endpoints:
          staff-outpost:
            - ldaps://ldap.example.org:636
```

将该文件只读挂载到服务端，通过 `SPRING_CONFIG_ADDITIONAL_LOCATION` 加载。Compose 用 override 注入服务端配置和挂载。Helm 可通过 `server.extraEnv`、配置挂载及 `web.extraEnv` 注入。Web 设 `SKILLHUB_WEB_AUTH_ENTERPRISE_LDAP_ENABLED=true` 显示组织目录登录；组织范围仍由服务端核验。

使用 authentik LDAP Outpost 时，在所有节点升级完成后，才将同一身份域与端点同时加入 `approved-endpoints` 和 `approved-authentik-endpoints`。仅对直接查询、直接绑定的 Provider 启用。确认服务账号拥有该 Provider 的目录查询权限，内置 `cn`、`uid` 和用户类别未被自定义属性覆盖。必须确认员工不能改写身份标识、改登录名时标识保持不变、删除重建后标识不会复用。无法确认时不要批准该映射。

1. 身份管理员创建 LDAP 草稿，配置批准的身份域、端点和搜索根。OpenLDAP 与 AD 默认登录属性分别为 `uid` 和 `sAMAccountName`。authentik 填完整用户子树，如 `ou=users,dc=example,dc=org`，用 `cn` 查询员工。密钥管理员录入只读服务账号密码。测试 TLS、服务账号和搜索根后，用完整登录名检查唯一用户及其标识。authentik 每次重测后均须通过员工检查才能激活，其他两类目录可选。
2. 在连接的 LDAP 首登登记中精确查询员工，核对唯一结果后确认。无平台账号的员工可通过管理员逐人登记首登。已有账号的成员从「我的组织」重新验证 SkillHub 本地密码和所选 LDAP 身份后绑定，无需共享目录密码给管理员。
3. 在同一组织核对首登、重复登录、账号冲突及停用。LDAP / AD 禁用阻止下一次认证。需要立即收回已有访问时，停用 SkillHub 成员、暂停连接或撤销绑定。LDAP 登录和绑定不触发组织默认 Namespace 入会。
4. 切换配置时测试版本后激活。回退同一目录身份域时，从版本历史重新探测已批准版本再激活；原有身份绑定和审计保留。全局止损关闭 LDAP 开关，组织止损暂停对应连接。需要回退到不识别 LDAP 的旧应用时，先隔离流量并核对旧应用能否读取既有连接版本及会话记录。保留迁移备份及登记审计。
5. 更换目录类型或身份域时新建连接，分别完成登记或本人绑定，试登成功后再停用旧入口。降级前暂停新类型的连接，核实旧节点能否读取保留的配置和身份记录。
6. 恢复暂停的 authentik 连接前，确认原生效版本的基础检查和员工检查均已通过。若重测提示目标未获核准，核对两份许可清单，恢复核准后在原版本依次完成两项检查。其他草稿的检查结果不能用于恢复该版本。

详细行为见 [LDAP / AD 登录规范](../openspec/changes/add-enterprise-ldap-login/specs/enterprise-ldap-login/spec.md)。

#### LDAP 只读目录同步

先备份数据库，在全部节点应用 V147–V149 及相应程序后再开启。保持同一份只读挂载的 Spring 配置、密钥环和 TLS 信任库。通过前述配置挂载方式设置以下示例，替换组织 ID、服务地址和搜索根。Compose 默认关闭 `SKILLHUB_IDENTITY_LDAP_SYNC_ENABLED`。目录读取与登录分别核准，组织 ID 使用数据库主键。目录服务账号仅授予所选范围读取权限，绑定密码由密钥管理员在控制台录入。

```yaml
skillhub:
  identity:
    ldap-sync:
      enabled: true
      min-interval-minutes: 15
      lease-seconds: 300
      page-size: 200
      max-pages: 100
      max-users: 10000
      max-groups: 2000
      max-edges: 50000
      profiles:
        staff:
          organization-id: replace-with-organization-id
          authority: corporate-directory
          type: OPENLDAP
          url: ldaps://directory.example.org:636
          base-dn: ou=people,dc=example,dc=org
          group-base-dn: ou=groups,dc=example,dc=org
          login-attributes: [uid]
          profile-attributes: [cn, displayName, mail, departmentNumber, employeeNumber]
          member-attributes: [member]
          revision: "1"
          # login-connection-id: replace-with-approved-ldap-login-id
```

一个组织的同一身份域只配置一次。确认用户和组标识不可改写、改名保持、重建不复用。OpenLDAP 使用 entryUUID，ACTIVE_DIRECTORY 使用 objectGUID。AD 仅在确认禁用人员仍可见时配置 `disable-attribute: userAccountControl`。AUTHENTIK 只认内置 uid，分页或组标识不可证明时保留独立登录。CUSTOM 由部署方指定 `user-class` 和 `stable-attribute`，读取组还需 `group-class` 与 `group-id-attribute`。可选的 `disable-attribute` 和 `disable-value` 必须明确表示禁用。仅在已核实同域和相同标识解释时指定登录连接 ID。登录侧 CUSTOM 另在 `skillhub.auth.enterprise.ldap.approved-custom-profiles.<authority>` 核准组织短名 organization、url、base-dn、login-attributes、user-class、stable-attribute 和原有端点许可。

用实际只读服务账号验证人员和组都能翻到最后一页。`page-size` 只控制每页条数，目录服务还可能限制一次查询的累计条数。若 OpenLDAP 在固定条数后返回 `sizeLimitExceeded`，请目录管理员核对该账号的 `size.prtotal` 和查询上限。按批准的目录规模设置有限额度，保留只读权限。SkillHub 会将未读完的对账标记为失败，不应用部分结果，也不会因此自动暂停成员。

先小范围人工对账。周期由管理员单独开启，默认每 30 秒检查到期来源，所有节点由数据库租期去重。读取权限调整时递增 revision，暂停、复查并重新启用，单独批准范围后再对账。回退时先关周期与自动暂停，暂停来源，核对已写入成员、引用、未使用登记和团队授权。关闭读取不撤权。需要撤销配对时在全部节点撤下对应审批并核对未消费登记。已有 LDAP 目录记录时不得直接降级至不识别此协议的版本。

### 8.6 组织 CAS 登录

组织 CAS 默认关闭。所有服务端实例都支持 V143 和 CAS 会话来源后，再为指定组织启用。若从更早的内部试点版本升级，曾暂停过的连接上的旧会话需重新登录。开启前确认公共 HTTPS 地址和子路径、CAS 服务端信任证书及出站网络策略。

在 Compose 的 `.env.release` 中设置：

```dotenv
SKILLHUB_PUBLIC_BASE_URL=https://skills.example.com/skillhub
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-organization-id
SKILLHUB_AUTH_ENTERPRISE_CAS_ENABLED=true
SKILLHUB_AUTH_ENTERPRISE_CAS_ALLOWED_ORGANIZATIONS=acme
SKILLHUB_AUTH_ENTERPRISE_CAS_APPROVED_ENDPOINT_ENTRIES=company-cas=https://sso.example.com/cas
```

身份核心名单使用实际组织 ID，CAS 名单使用组织短名。多个批准项用逗号分隔，每项填写身份域和完整 CAS 基址。自助关联另需 `SKILLHUB_AUTH_ENTERPRISE_CAS_SELF_LINK_ENABLED=true`。Helm 使用 `server.enterpriseCas` 中的 `enabled`、`selfLinkEnabled`、`allowedOrganizations`、`approvedEndpoints`，通过 `server.extraEnv` 设置身份核心模式和名单。Kustomize 在 `skillhub-config` 设置 `enterprise-cas-*` 和 `public-base-url`，在 overlay 注入身份核心环境变量，并同步外部网关及 Web 子路径。私有 CAS 信任链应安装在部署方管理的 JVM TrustStore 中。

启用 CAS 前运行 `make validate-release-config`，核对身份核心为 `ACTIVE`、两种组织名单、批准项 HTTPS 基址格式和公共 HTTPS 地址。Helm 渲染时也会检查启用 CAS 所需的公共 HTTPS 地址。随后核对批准端点的实际 DNS、证书信任和上游注册。

1. 组织身份管理员创建 CAS 草稿，选择 CAS 2.0 或 3.0，并设定稳定身份标识。只有上游保证 principal 不变且不复用时才以 principal 为标识。CAS 3.0 可选择恰好一个不可变属性，例如企业的持久用户 ID。核对 Casdoor 的 `user.Name` 与实际放行属性再选择规则。
2. 从连接管理页复制公开 Service 回调。在 Apereo CAS 的 Service Registry 或 Casdoor 应用的 Redirect URIs 注册该连接专用路径。允许 SkillHub 追加 `state`。在可配置匹配规则的上游限制协议、主机、端口、回调路径及允许的查询参数。Casdoor 的完整 URL 规则可以匹配子域且忽略查询串，故应使用部署方控制的专用 HTTPS 主机，确保其他上游应用无法为此 Service 签发身份域外的票据。
3. 探测通过后激活版本。探测验证 TLS、端点和 CAS 拒绝响应结构。另用隔离员工登录验证上游 Service 注册和 subject 实际可用。
4. 由具备权限的管理员从企业身份记录获取员工的精确 subject，登记到所选组织的待首登成员。已有平台账号的员工从「我的组织」重验本地密码、完成 CAS 校验并确认绑定。CAS 邮箱只用于检测账号冲突。
5. 验首登、重复登录、撤销成员或绑定、暂停并恢复连接。用同一员工核对平台账号及组织授权。SkillHub 退出结束本地会话。换 CAS 账号时可先结束上游浏览器会话，再回到 SkillHub 发起登录。

入口代理、APM 或负载均衡须从 CAS 回调访问日志和 Referer 记录中移除票据及事务参数。启用前用一次性测试账号检查部署日志链路。短期止损可暂停连接，恢复后旧会话需要重新登录。全局停用前暂停现有 CAS 连接，保证恢复开关时旧会话仍已撤销。

回退到不识别 CAS 的服务端前，先隔离流量、暂停连接并确保旧版本使用新的隔离会话存储或旧 CAS 会话已全部失效。核对旧版本对保留的 CAS 修订、绑定和审计记录的读取行为。不要仅靠更换镜像回退。

详细行为见 [组织 CAS 登录规范](../openspec/changes/add-organization-cas-login/specs/enterprise-cas-login/spec.md)。

#### 8.6.1 组织 SAML 登录

服务端和 Web 默认关闭 SAML。先备份 PostgreSQL 和企业密钥环，完成 V143 迁移和全部节点升级，保留可用的原管理员登录方式。试点期间使用独立组织、IdP 应用和测试员工，所有后端节点连接同一数据库及 Redis，保持时钟同步。

以外部地址 `https://skills.example.com/skillhub` 为例，Compose 的 `.env.release` 配置如下。两个组织名单分别填组织 **ID** 和 **短名**，保留其他协议已有的组织。批准项是 IdP 元数据中完整的 HTTPS Redirect SSO URL，逐项精确匹配（包括端口、路径、查询串及尾斜杠），多个值用逗号隔开。

```dotenv
SKILLHUB_PUBLIC_BASE_URL=https://skills.example.com/skillhub
SKILLHUB_WEB_BASE_PATH=/skillhub/
SKILLHUB_WEB_API_BASE_URL=/skillhub
SESSION_COOKIE_SECURE=true
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-organization-id
SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED=true
SKILLHUB_AUTH_ENTERPRISE_SAML_ALLOWED_ORGANIZATIONS=acme
SKILLHUB_AUTH_ENTERPRISE_SAML_APPROVED_ENDPOINTS=https://idp.example.org/realms/acme/protocol/saml
```

- Compose 将公开地址传给 `SKILLHUB_AUTH_ENTERPRISE_SAML_PUBLIC_BASE_URL`。运行时 Web 开关 `SKILLHUB_WEB_AUTH_ENTERPRISE_SAML_ENABLED` 默认跟随后端；独立 Vite 开发环境使用 `VITE_AUTH_ENTERPRISE_SAML_ENABLED`。只有后端决定哪些组织和连接可用。按 8.1 向所有后端注入同一套 `SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID` 和 `SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS`。生成的连接签名私钥由该密钥环加密保存；密钥环备份与数据库备份分别保管，保留解密旧修订所需的密钥。运行 `make validate-release-config`（SAML 检查需要 Python 3）。
- Helm 设置 `publicBaseUrl`、`web.basePath`、`web.apiBaseUrl`、`session.cookieSecure` 和 `server.enterpriseSaml` 下的 `enabled`、`allowedOrganizations`、`approvedEndpoints`、`envelopeSecretName`。Secret 包含 `active-key-id` 和 `keys` 两项。通过 `server.extraEnv` 注入上述身份核心模式和组织 ID 名单。Kustomize 在 `skillhub-config` 设置 `enterprise-saml-*`、`public-base-url`、`web-base-path`、`web-api-base-url`、`session-cookie-secure`、`identity-core-mode` 和 `enterprise-organization-allowlist`，在 `skillhub-secret` 注入 `enterprise-envelope-active-key-id` 和 `enterprise-envelope-keys`。Web 自动使用 Pod 所在命名空间解析后端 Service。若集群 DNS 域不是 `cluster.local`，设置 Helm 的 `web.clusterDomain` 或 Kustomize 的 `web-cluster-domain`。变更环境变量或 Secret 后滚动更新并核对全部实例。
- 入口须将整个 `/skillhub/` 前缀原样送到 Web。由 Web 去除一次前缀，向后端传 `X-Forwarded-Prefix: /skillhub`。TLS 网关必须覆盖客户端的转发头；仅在 Web 只接受该网关访问时设置 `SKILLHUB_TRUST_FORWARDED_PROTO=true`（Helm 用 `web.extraEnv`，Kustomize 用 `trust-forwarded-proto`）。允许浏览器从 IdP 向导出元数据中精确的 ACS 发送表单 POST，保留方法和请求体。ACS 成功后浏览器以 GET 打开同一前缀下的 `/login/organization-confirmation`，再用原浏览器确认。保持全站 SameSite=Lax 与同站操作的 CSRF 校验。
- SAML 确认请求使用当前页面的源。API 基址可留空，让浏览器沿用 Web 生效的子路径，也可填写公开 HTTPS 基址的路径部分（如 `/skillhub`）或原样填写完整公开基址（如 `https://skills.example.com/skillhub`）。根路径部署使用空值或完整公开基址。Compose 和 Helm 拒绝其他显式 API 基址。Web 路径留空时使用镜像内置路径，通用镜像默认使用 `/`。公开地址带子路径时，请显式设置 Web 路径（如 `/skillhub/`），或确认固定基址镜像内置相同路径。
- Compose 预检和 Helm 渲染检查安全会话 Cookie。启用 SAML 后，后端也会拒绝在会话 Cookie 未配置为 Secure 时启动。Kustomize 试点 overlay 须设置 `session-cookie-secure: "true"`，并在浏览器中确认会话 Cookie 含 Secure。

**验证入口日志**

- Web Nginx 使用脱敏的访问日志。Helm 对启用 SAML 且名为 `nginx` 的 IngressClass 设置 `nginx.ingress.kubernetes.io/enable-access-log: "false"`。Helm 使用自定义 ingress-nginx 类名时，通过 `ingress.annotations` 设置同一注解；Kustomize 或独立 Ingress 在试点 overlay 添加该注解。入口控制器的上游错误日志需要单独配置。
- 由入口管理员使用专用试点 IngressClass 和控制器，在其 ConfigMap 中配置 `error-log-level: "emerg"`，并验证安装版本在上游失败时的日志行为。其他控制器使用等效的请求信息脱敏或抑制设置。
- 在隔离试点用合成标记核对正常往返与上游不可用两种情况下的入口控制器日志和日志采集端。确认网关、WAF、IdP、APM 和浏览器采集都省略请求体、URL 参数、Referer、Cookie 及确认路径；检查包括失败请求。全部通过后再接入真实用户。排障时使用脱敏日志中的状态和请求关联号。

**注册 IdP 并完成试登**

1. 组织身份管理员创建 SAML 草稿，导出 SP 元数据。将该连接的 Entity ID、HTTP-POST ACS 和公开签名证书交给 IdP 管理员。每个组织、每条连接分别注册；门户入口使用 SkillHub 的组织登录链接。
2. **Casdoor v4.33.0 示例**：新建专用应用，在 SAML 设置登记上述 SP 标识、ACS 与受众。SSO 入口选择 Redirect，响应选择未压缩的 HTTP-POST，显式选择 RSA-SHA256 或 RSA-SHA512 签名，可同时签断言。NameID 模板选 `$user.id`，先确认该值不变且不回收。核对导出的 IdP 元数据包含此应用正确的 Redirect SSO URL。
3. **Keycloak 26.7.3 示例**：新建 SAML client，以 SP Entity ID 作为 Client ID，以精确 ACS 作为 Master SAML Processing URL 和允许的重定向地址，启用 Force POST Binding、Client Signature Required，并导入 SP 签名证书。选择 RSA-SHA256 或更强的受支持 RSA 签名算法，启用 Sign Documents 或 Sign Assertions；使用经核实不变的 persistent NameID 或唯一员工 ID 属性。导出 realm 的 SAML IdP descriptor。若还需原账号 OIDC 重验，按 8.2 注册独立的保密 OIDC 客户端，员工原账号须已有活动绑定。重验 ID token 应包含可信的 `auth_time` 和 `iat`。若 IdP 给出的秒级认证时间与发起时间落在同一秒，员工可从原账号重新发起绑定。
4. 从受信渠道取得单一 IdP 描述符，预览 issuer、Redirect SSO URL、证书用途、有效期和 SHA-256 指纹，独立核对指纹后批准。选择稳定 NameID 或单值属性并确认不变、不复用的语义。以原管理浏览器对该草稿走完一次真实 IdP 登录和同站确认，核对仍为原管理员且账号、成员数未变，然后显式发布该修订。元数据解析成功时仍需试登。
5. 用受信员工记录的精确主体预登记新员工，再从组织链接发起首登，确认后核对账号、组织成员及资源权限；改名、改邮箱后重登应仍为同一账号。已有员工从自己的原账号会话发起绑定，完成本地密码或原绑定组织 OIDC 的新鲜重验，再完成目标 SAML 认证和本人确认。无原账号证明时保留原登录方式，由管理员按原方式恢复。验证不同团队资源拒绝与组织范围隔离。

SkillHub 在 Java 21 上使用 Keycloak SAML core/common 26.8.2（Java 11 字节码）。Bouncy Castle 1.87 为每条连接生成 RSA 3072 位、有效期 730 天的 SP 签名证书。IdP 签名使用至少 2048 位 RSA，签名及摘要使用 SHA-256、SHA-384 或 SHA-512；每条连接最多固定两张 IdP 签名证书。协议校验最大年龄 5 分钟、时钟容差 60 秒，核对 IdP、Redis 及全部应用节点的时间。升级这些依赖前审阅 Keycloak 和 Bouncy Castle 的安全公告，在候选版本上重跑协议夹具及 Casdoor、Keycloak 两个真实 IdP 的签名往返和换证场景。

**换证、排障与回退**

- **IdP 签名证书**：先发布含旧、新两张有效签名证书的 IdP 元数据，独立核对并批准两个指纹，重新试登后启用。待 IdP 切换，验证新签名后再发布只信任新证书的修订。修改 issuer 或稳定主体规则需建新连接并重新登记或绑定。
- **SP 请求签名证书**：由有密钥管理权限的管理员生成新草稿密钥，导出的元数据可包含活动和草稿公钥。先向 IdP 分发新证书，保留旧公钥；对新草稿真实试登、发布，再移除 IdP 对旧证书的信任。上游若只支持一个 SP 公钥，在维护窗口暂停员工登录并同步切换。发生泄露时立即暂停受影响连接、双方按指纹撤销受损证书，核对在途确认和旧会话访问已失效。SkillHub 同时撤销该连接内包含同一公钥的所有证书，恢复前请使用新密钥重新试登。
- **失败定位**：页面未显示组织时核对 Web 运行配置、两份组织名单、活动修订与连接状态；ACS 返回 404/405 时核对外部主机、显式端口、前缀和 POST 路由；确认失败时核对原浏览器、事务时限、Redis 和时钟。签名失败时核对指纹、有效期、issuer、受众与精确 ACS。在组织、修订、请求 ID 和脱敏错误类别下关联诊断，勿保存 XML 断言、表单、令牌、私钥或浏览器网络导出。管理员可在连接详情的「审计诊断」按需展开该连接的事件（动作、结果、类别、修订、请求关联号和时间），该视图按组织与连接隔离，不返回审计详情原文；缺少修订的历史事件只显示「修订不可用」。
- **回退**：常规切换失败可继续使用活动修订。要恢复历史配置，复制仍可信的历史修订为草稿，重新试登后发布。全局停止前逐一暂停现有连接，验证不同节点上的新登录、在途确认、旧会话均已失效，再关闭 SAML 开关并滚动更新。保留原组织其他登录方式、登记、审计、修订和密钥；恢复连接后重新登录。回退旧应用镜像前先隔离会话并验证旧版本读取当前迁移后的数据及 SAML 会话的兼容性；数据恢复须使用已演练的数据库及密钥环备份。

以上 IdP 版本用于说明配置步骤。协议夹具、实际 IdP 往返、企业试点和正式发行物升级应分别记录验收结果。

#### 8.6.2 身份代理与受信网关

**已有身份代理时优先选择组织 OIDC**

1. 例如在 Keycloak 的独立 realm 中添加上游 OpenID Connect 身份提供方。将 Keycloak 显示的代理回调精确登记在上游，启用签名和 issuer 校验，仅允许试点租户及已分配应用的员工。首次代理登录流程遇到既有账号时要求原账号重新认证，禁止仅凭同邮箱自动关联。将不可复用的上游主体稳定绑定到 realm 用户 ID，改名、改邮箱或更换登录别名后保持该用户 ID。
2. 在该 realm 创建 SkillHub 专属保密客户端，开启授权码流。按 8.1、8.2 创建组织 OIDC 连接，issuer 取 realm 发现文档原值，Client ID 为此客户端。只登记连接的完整 HTTPS 回调（含子路径和 publicHandle），不要填上游的代理回调。分别管理两跳的客户端密钥。Casdoor 也可在独立应用中启用上游身份提供方，按应用发现文档和实际 ID token 核对 issuer、受众和稳定 sub。
3. 在组织连接中测试元数据和 JWKS，再启用试点修订。用实际获准的上游测试员工完成两跳授权码往返，验证代理签发的 ID token 受众包含本应用的 Client ID，多受众时 azp 必须等于该 ID。检查 nonce、有效期和主体稳定性。按 8.3 登记的是代理签发给本应用的 sub。既有员工从原账号完成绑定和证明，检查原账号 ID、原成员和授权未变。更换受众、撤销应用分配、使用同邮箱其他主体或已绑定其他员工的主体均应验证拒绝，分别检查代理与 SkillHub 的拒绝阶段。记录测试版本、结果和请求 ID，不粘贴令牌。
4. 退出试点时先验证独立管理员登录方式，再暂停组织连接，检查旧会话和新登录，撤销代理的客户端凭据及上游应用授权。仅退出 SkillHub 不会终止代理或上游会话。仅在上游移除应用分配也不保证已建立的 SkillHub 会话立即失效，紧急情况须同步停用成员或暂停连接。保留审计和原身份记录，恢复前重新验证两跳。

**仅专用签名网关使用以下配置**

所有实例完成 V150 迁移，共用 PostgreSQL 和具备原子脚本支持的 Redis，校准服务器时钟。部署默认关闭。设置以下值后运行发布预检，确保浏览器和 API 同源且部署前缀一致。

```dotenv
SESSION_COOKIE_SECURE=true
SKILLHUB_PUBLIC_BASE_URL=https://skills.example.com/portal
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-id
SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ENABLED=true
SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ALLOWED_ORGANIZATIONS=acme
SKILLHUB_AUTH_ENTERPRISE_GATEWAY_PUBLIC_BASE_URL=https://skills.example.com/portal
SKILLHUB_AUTH_ENTERPRISE_GATEWAY_APPROVED_ENDPOINTS=https://gateway.example.com/login
SKILLHUB_WEB_AUTH_ENTERPRISE_GATEWAY_ENABLED=true
```

核心名单填内部组织 ID，网关名单填组织短名，登录地址逐个批准，多值用逗号分隔。Compose 默认沿用公开基址和服务端开关。Helm 在 `server.enterpriseGateway` 下设置 `enabled`、`allowedOrganizations`、`approvedEndpoints`，同时配置 `publicBaseUrl`、`session.cookieSecure` 和 `server.extraEnv` 的核心模式及组织 ID。原生 Kubernetes 见[配置项](../deploy/k8s/README.md)。

1. 在组织的登录连接中选择「添加网关连接」，配置固定 HTTPS issuer、该应用唯一的受众、完整 HTTPS 登录地址和一至两把受信 RSA 公钥。地址不得包含用户信息、查询串或片段。公钥为 2048–4096 位 RSA 的 DER SubjectPublicKeyInfo，标准 Base64 单行编码。使用不同 kid 和 UTC 到期时间。公钥可从受信的公钥文件通过 `openssl pkey -pubin -in gateway-public.pem -outform DER | openssl base64 -A` 转换。私钥始终留在网关。
2. 在网关把该应用的受众与控制面给出的完整回调 URL 一对一登记。SkillHub 发起登录并传递 `state`、`nonce`、`audience` 和 `redirect_uri`。网关只接受已登记组合，验证员工和应用分配后，在自己的登录地址同源页面用浏览器顶层表单 POST 到回调。浏览器须发送该网关的 Origin，保留挑战 Cookie。不要用后台请求或重定向携带断言。
3. 回调只收 `application/x-www-form-urlencoded` 的 `state` 和 `assertion`。state 原样返回。assertion 为不超过 8192 字符的紧凑 JWS。保护头仅含 `alg=RS256`、`kid` 和可选 `typ=JWT`。负载应包含精确的 `iss`、字符串 `aud`、永久不复用的员工 `sub`、原样 `nonce`、签发方范围内唯一的随机 `jti` 及整数秒 `iat`、`exp`。有效期最多 120 秒，未来签发时间或未生效的 `nbf` 会被拒绝。普通访问令牌和转发身份头不能完成登录。
4. 用原管理浏览器发起试登，核对脱敏主体并确认。挑战最多持续五分钟，确认必须在挑战、断言及公钥到期前完成。试登通过后显式启用最新版本。为新员工登记精确 sub，已有成员从原账号用本地密码或已绑定组织 OIDC 重新证明身份并自行绑定。使用独立浏览器验证首登、重登、取消、错误来源和错误受众。在两个节点重复提交同一断言、复用 jti、断开测试 Redis，均不得新增会话或成员。普通请求附带用户名、角色、邮箱、断言或转发头时原身份必须不变。
5. 边缘代理清除外部用户、角色、邮箱及断言头，仅由可信入口重建必要的转发信息。保留浏览器 Origin。所有网关、Ingress、WAF、APM 和采集端都须省略请求体、查询串、Cookie、Referer 和确认路径。参照 8.6.1 关闭敏感路径访问及上游错误日志，用合成标记分别检查成功和失败。内置 Web 代理对网关路径脱敏。按组织、连接、修订及请求 ID 查审计，禁止记录原始主体或签名断言。
6. 轮换时将新公钥加入草稿，与旧钥短期重叠，试登并启用后再切换网关签名。验证新签名，再移除旧钥、试登并发布，检查旧签名被拒。失败时保留活动修订，或将仍可信的历史配置复制为草稿重新试登。密钥泄露立即暂停连接，检查所有节点及在途确认，使用新钥重新试登后发布。常规退出先暂停、验证旧会话和其他组织独立登录，再关闭开关或永久停用并撤销网关应用。恢复后重新登录。

本地签名和共享存储回归可在 `server/` 执行 `mvn -pl skillhub-app -am -Dtest=GatewayAssertionVerifierTest,GatewayBrowserTransactionStoreIntegrationTest,EnterpriseLoginConfirmationControllerTest,IdentitySessionOriginGuardTest -Dsurefire.failIfNoSpecifiedTests=false test`。验签测试临时生成两对 RSA 密钥，Redis 测试依赖 Docker。分开记录本地协议测试、实际网关浏览器往返、代理真实上游与企业试点结果。

### 8.7 员工登录入口的试登与交付

1. 在「我的组织」打开目标组织的接入总览。确认对应协议对员工可用，再核对生效版本和探测结果。有连接管理权限且至少一种方式可用时，页面提供「打开员工登录页」和「复制组织登录链接」。
2. 用已经登记或绑定的测试员工，在独立浏览器会话打开复制的链接，选择协议并完成登录。回到总览刷新，检查该版本的成功登录时间。切换版本后，连接级历史可能仍有时间，当前版本需要单独试登。V140 之前的会话只计入连接级历史。
3. 将组织链接发给员工。链接只包含公开组织短名，打开时重新读取可用方式。已登录其他账号的员工可以继续使用当前账号，也可以显式退出后切换。员工从私有 Skill 页面选择登录并完成确认后返回原页面，访问权限由该资源重新核验。
4. 员工能登录却打不开 Skill 时，组织管理员可在员工详情核对目录组、Namespace 映射和已应用授权。取消或确认失效时，从同一标签页重新开始可恢复短时保存的组织与站内目标。上下文缺失时由员工重新选择组织。

### 8.8 企业域名验证与员工邮箱查找

1. 具备组织身份管理权限的管理员在企业接入总览打开「企业域名」，添加员工邮箱 `@` 后的完整域名。一个组织可以验证多个域名；父域和子域分别验证。新挑战使用的域名转换为 ASCII 后最多 230 字节，为 `_skillhub-verification.` 前缀留出空间。不同组织共用邮件后缀时，使用各自的组织登录链接。
2. 将页面给出的 **TXT 类型、完整记录名和本次记录值** 交给 DNS 管理员。例如，`example.com` 的记录名为 `_skillhub-verification.example.com`。如果 DNS 控制台自动拼接区域后缀，只填写相对名称 `_skillhub-verification`。在服务端所在网络使用 `dig +short TXT _skillhub-verification.example.com` 核对解析。配置摘录和截图应隐藏记录值。
3. DNS 生效后点击检查。记录值只在签发时展示，关闭页面后仍可继续检查。挑战有效期为 72 小时；过期或丢失时显式换发，更新 DNS 后重新检查。遇到解析超时先检查服务端 DNS 可达性，遇到不匹配先核对记录名、值及传播状态。
   DNS 检查默认每位已登录管理员每 60 秒最多 10 次。可用 `skillhub.ratelimit.categories.organization-domain-verify.authenticated` 调整次数，用 `skillhub.ratelimit.categories.organization-domain-verify.window-seconds` 调整窗口。HTTP 429 表示本次未查询 DNS，等待窗口恢复后可用原挑战重试。
4. 验证成功后，管理员可单独开启该域名的邮箱发现。开启前核对提示中的组织及登录方式；没有可用连接时，员工仍会看到无结果。使用隔离员工在普通企业登录页输入邮箱测试。命中组织后由员工选择协议；资源权限按现有成员与授权规则核准。限流提示出现时稍后重试。组织链接和短名入口仍可用。
   邮箱发现默认每个客户端 60 秒可查 20 次。通过 `skillhub.ratelimit.categories.enterprise-discovery.anonymous` 和 `window-seconds` 调整配额及窗口。反向代理部署可在 `skillhub.ratelimit.trusted-proxies` 配置实际入口代理的 CIDR，并让入口覆盖 `X-Real-IP`。未配置受信代理时，同一代理后的员工共享该代理的配额。
   若旧版已验证的域名（如 `corp`）不符合邮箱域名格式，组织仍保留归属。员工可使用组织登录链接；如需邮箱查找，请添加并验证员工邮箱中实际使用的完整域名。
5. 临时停止邮箱查找时关闭发现，保留已验证归属。转让域名或不再控制 DNS 时，停用该域名以释放归属；接收组织需重新验证并明确开启发现。停用域名不撤销员工的既有会话或资源授权，人员离职沿用成员停用与撤权流程。

## 9 裸金属上线清单

推荐顺序：

1. 准备服务器基础环境
   - 安装 Docker Engine 与 Docker Compose Plugin
   - 配置公网 HTTPS 入口，确保最终访问域名已经确定
   - 打开 `80` / `443`，避免直接暴露 `5432` / `6379`
2. 填写 `.env.release`
   - `SKILLHUB_PUBLIC_BASE_URL` 填最终 HTTPS 域名，且不要带尾部 `/`；子路径部署时必须包含外部路径前缀
   - `SKILLHUB_STORAGE_PROVIDER=s3`
   - 按云厂商 OSS / S3 兼容参数填写 `SKILLHUB_STORAGE_S3_*`
   - 设置非默认的 `POSTGRES_PASSWORD`
   - 模板默认已开启首登管理员，务必将 `BOOTSTRAP_ADMIN_PASSWORD` 改为强密码
   - 交接与移除转换默认开启；不需要时设置 `SKILLHUB_HANDOVER_ENABLED=false` / `SKILLHUB_OWNERSHIP_CONVERSION_ENABLED=false`
3. 启动前校验
   - 运行 `make validate-release-config`
   - 确认没有 `replace-me`、`change-this-*`、`ChangeMe!2026` 之类的占位值
4. 首次启动
   - 运行 `docker compose --env-file .env.release -f compose.release.yml up -d`
   - 检查 `docker compose --env-file .env.release -f compose.release.yml ps`
   - 检查 `curl -i http://127.0.0.1:8080/actuator/health`
5. 首登收尾
   - 仅在启用了 `BOOTSTRAP_ADMIN_ENABLED=true` 时，使用 `BOOTSTRAP_ADMIN_USERNAME` / `BOOTSTRAP_ADMIN_PASSWORD` 登录
   - 立即修改管理员密码
   - 如果后续完全走 OAuth，可将 `BOOTSTRAP_ADMIN_ENABLED=false`

## 10 可观测性

| 维度 | 方案 |
|------|------|
| 健康检查 | `web/nginx-health`、`server/actuator/health` |
| 请求关联 | 响应头和日志中的 `X-Request-Id` / `request.id` |
| 日志 | 文本或 ECS 风格 JSON，均输出到容器 stdout / stderr |
| Trace | `none`、Micrometer + OTel SDK、或外部 Java Agent 三选一 |
| 业务事实 | 默认关闭；生产 `runtime.sh business-logs-enable` / `business-logs-up`，本地 `make business-logs-demo-up`；[配置、实收查询、排障与停止](./business-event-logs.md) |
| 指标 | 默认仅 health/info；`SKILLHUB_ACTUATOR_EXPOSURE_INCLUDE=health,info,metrics,prometheus` 后重建 server，使用管理员会话查询 |

### 10.1 通用配置

默认配置不要求 Collector、SkyWalking 或 Elasticsearch：

```dotenv
SKILLHUB_TRACING_MODE=none
SKILLHUB_LOG_FORMAT=json
SKILLHUB_SERVICE_VERSION=v0.2.15
SKILLHUB_SERVICE_ENVIRONMENT=production
```

发布 Compose 默认使用 ECS 风格 JSON，由 Filebeat、Fluent Bit 或容器平台采集 stdout。
本地源码开发仍可使用 `SKILLHUB_LOG_FORMAT=text`。SkillHub 不直接连接 Elasticsearch。
JSON 日志使用以下稳定字段：

- `request.id`：SkillHub 请求、响应和审计关联 ID。
- `trace.id`、`span.id`：当前存在有效 Trace 时输出。
- `service.name`、`service.version`、`service.environment`。

`SKILLHUB_LOG_ASYNC_QUEUE_SIZE` 默认是 `1024`。JSON 日志队列是有界且非阻塞的；采集端
阻塞时允许丢弃日志以保护业务线程，数据库中的 `audit_log` 仍是审计事实来源。

### 10.2 三种 Tracing 模式

三种 Trace 模式只能选择一种，切换后需要重启。该限制不禁止独立配置业务 Logs；下表及本节的 endpoint 限制仅指 TRACE endpoint：

| 模式 | 适用场景 | 必需配置 |
|------|----------|----------|
| `none` | 不部署链路追踪 | `SKILLHUB_TRACING_MODE=none` |
| `otel-sdk` | 厂商中立 OTLP/Collector | 模式、采样率；需要导出时再配置 endpoint |
| `external-agent` | 使用 SkyWalking Agent 原生能力 | 模式、唯一的外部 Agent；不得配置 OTLP endpoint |

OTel SDK 模式的最小配置：

```dotenv
SKILLHUB_TRACING_MODE=otel-sdk
SKILLHUB_LOG_FORMAT=json
SKILLHUB_TRACING_SAMPLING_PROBABILITY=0.1
MANAGEMENT_OTLP_TRACING_ENDPOINT=http://otel-collector:4318/v1/traces
SKILLHUB_OTLP_TIMEOUT=5s
SKILLHUB_OTLP_COMPRESSION=gzip
```

未设置 `MANAGEMENT_OTLP_TRACING_ENDPOINT` 时，`otel-sdk` 仍可建立进程内 Trace，但不会
创建 OTLP Exporter，也不会尝试连接默认地址。`none` 或 `external-agent` 模式配置
endpoint 会启动失败。

External Agent 模式的应用侧配置：

```dotenv
SKILLHUB_TRACING_MODE=external-agent
SKILLHUB_LOG_FORMAT=json
```

部署平台还必须通过 JVM 启动参数挂载且只挂载一个 Agent。SkillHub 无法可靠识别任意
Java Agent，因此上线前应检查实际 `JAVA_TOOL_OPTIONS` 或容器启动命令，确认没有同时启用
OTel Agent、SkyWalking Agent 和应用内 `otel-sdk`。SkyWalking Agent 模式可以通过官方
Logback Toolkit 输出 `trace.id`；`span.id` 是否可用取决于 Agent 版本。

### 10.3 OTel Collector 接入 SkyWalking

下面是只转发 Trace 的最小 Collector 配置：

```yaml
receivers:
  otlp:
    protocols:
      http:
        endpoint: 0.0.0.0:4318

processors:
  batch: {}

exporters:
  otlp/skywalking:
    endpoint: skywalking-oap:11800
    tls:
      insecure: true

service:
  pipelines:
    traces:
      receivers: [otlp]
      processors: [batch]
      exporters: [otlp/skywalking]
```

SkyWalking OAP 10.3 还需要启用 OTLP Trace handler、Zipkin receiver 和 Zipkin query：

```dotenv
SW_OTEL_RECEIVER_ENABLED_HANDLERS=otlp-traces
SW_RECEIVER_ZIPKIN=default
SW_QUERY_ZIPKIN=default
```

应用使用 Collector 的 OTLP/HTTP `4318` 端口，Collector 使用 OAP 的 OTLP/gRPC
`11800` 端口。生产环境应按网络边界配置 TLS；上例中的 `insecure: true` 只适用于受控的
容器内部网络。

SkyWalking 10.3 会把 OTLP Trace 转换为 Zipkin Trace，并通过 Zipkin Query/Lens 查询。
这条路径不提供 SkyWalking Java Agent 的完整原生拓扑、慢 SQL 和 Profiling 能力。需要
这些能力时使用 `external-agent`，不要同时启用 `otel-sdk`。

### 10.4 日志与 Trace 联查

JSON 日志由采集器写入 Elasticsearch 后，在 Kibana 通过 `trace.id` 查询；同一个
`trace.id` 可在 SkyWalking 的 Zipkin Query/Lens 或 Agent 原生查询界面中定位调用链。
`request.id` 始终可以用于 SkillHub 内部日志和审计关联。

当采样率小于 `1.0` 时，日志仍是全量输出，因此部分日志虽有请求关联信息，但在
SkyWalking 中没有被保留的 Trace。这是头部采样的预期行为。

### 10.5 回滚

遇到观测后端异常时：

1. 将 `SKILLHUB_TRACING_MODE` 改为 `none`。
2. 删除 `MANAGEMENT_OTLP_TRACING_ENDPOINT`。
3. 需要进一步降低日志开销时，将 `SKILLHUB_LOG_FORMAT` 改为 `text`。
4. 滚动重启 Server。

关闭 Trace 和 JSON 日志不会改变请求、数据库或异步任务的业务语义。

开发者接入统一标准的最小步骤、内部/外部 HTTP Client 传播边界和扩展点见：
[可观测性开发者接入指南](./observability-developer-guide.md)。

## 11 安全扫描服务

如果要启用 `skill-scanner` 后端链路，当前仓库建议按下面的方式部署：

- 本地共享目录场景可以使用 `local` 模式
- Kubernetes 或分离部署场景应使用 `upload` 模式

当前 `deploy/k8s` 已按分离部署建模，因此推荐：

- `SKILLHUB_SECURITY_SCANNER_ENABLED=true`
- `SKILLHUB_SECURITY_SCANNER_URL=http://skillhub-scanner:8000`
- `SKILLHUB_SECURITY_SCANNER_MODE=upload`

相关文件：

- `deploy/k8s/scanner-deployment.yaml`
- `deploy/k8s/services.yaml`
- `deploy/k8s/backend-deployment.yaml`
- `scripts/verify-scanner.sh`
- `docs/security-scanning.md`

## 12 SCIM 2.0 组织目录

SCIM 是组织目录的 provisioning 接口，与 OIDC、OAuth、CAS、LDAP 登录连接分开配置。
支持同步 Users 和直接用户群组。Directory Connection 默认关闭，并且必须同时满足 `SKILLHUB_IDENTITY_DIRECTORY_ENABLED=true` 和组织 allowlist。

启用方式（仅用于隔离测试组织）：

```bash
export SKILLHUB_IDENTITY_DIRECTORY_ENABLED=true
export SKILLHUB_IDENTITY_DIRECTORY_ORGANIZATION_ALLOWLIST=<test-organization-id>
```

使用发布版 Docker Compose 时，将上述变量写入 `.env.release`，并用部署时的 `--env-file` 参数加载。配置变更需重建 Server 容器才会生效。默认两项开关均关闭。

### 12.1 SCIM Users

请求边界默认值如下，可按部署环境收紧：

| 配置 | 默认值 | 作用 |
|---|---:|---|
| `SKILLHUB_IDENTITY_DIRECTORY_MAX_REQUEST_BYTES` | `65536` | SCIM 写请求字节上限。Users 校验 Content-Length，Groups 同时校验实际字节数 |
| `SKILLHUB_IDENTITY_DIRECTORY_MAX_FIELD_LENGTH` | `256` | externalId、userName、群组显示名及资料字段的长度上限 |
| `SKILLHUB_IDENTITY_DIRECTORY_MAX_FILTER_LENGTH` | `512` | filter 表达式长度上限 |
| `SKILLHUB_IDENTITY_DIRECTORY_MAX_PATCH_OPERATIONS` | `32` | 单次 PATCH 操作数上限 |
| `SKILLHUB_IDENTITY_DIRECTORY_MAX_PAGE_COUNT` | `100` | 单页最多返回的资源数 |
| `SKILLHUB_IDENTITY_DIRECTORY_MAX_START_INDEX` | `10000` | 最大 SCIM 起始位置 |

组织管理员在组织详情创建并激活 Directory Connection 后，复制 SCIM endpoint 和一次性
bootstrap token。Token 只在创建或轮换响应中展示一次；数据库、审计和日志只保存哈希、版本
和提示信息。暂停连接会立即拒绝 SCIM 请求；轮换后旧 token 立即失效。

SCIM 客户端每次请求都应携带该目录连接的 Bearer 令牌。可复用 HTTP 客户端和 Cookie 容器，
无需浏览器登录或读取网页的 CSRF 令牌。浏览器会话、平台 API 令牌和其他连接的令牌都不能替代目录令牌。
首次接入时，连续同步至少两名员工和两个群组，核对各对象的创建、更新和删除结果。
检查每页的失败记录和目标目录的实际成员数，避免只看上游任务的完成状态。

资源更新返回 `ETag`，外部目录更新 `PUT`、`PATCH`、`DELETE` 时应回传 `If-Match`。
版本不匹配返回 `412`，避免旧事件覆盖新资料。重复创建同一 `externalId` 会复用同一目录
membership，不会创建平台账号、登录绑定或 Namespace 权限。

本地可重复验收使用：

```bash
SCIM_BASE_URL="<directory-connection-scim-v2-url>" \
SCIM_TOKEN="<one-time-token>" \
./scripts/scim-user-lifecycle-fixture.sh
```

脚本覆盖 ServiceProviderConfig、Users create/list/filter/replay/replace/PATCH/deactivate，
不会打印 token；验收完成后应暂停或禁用测试连接并清理临时组织和容器。该脚本是一次性
SCIM 客户端 fixture，不代表已经完成 OIDC 登录或厂商通讯录接入。

#### 离职撤权与时效

| 上游操作 | 需要确认的事件 | 预期结果 |
|---|---|---|
| 暂停员工账号 | 目录发送 Users PUT 或 PATCH，将 `active` 设为 `false` | 成员暂停，保留组关系。原企业会话下次请求受保护资源时被拒绝，恢复后需要重新登录 |
| 撤销应用分配 | 核对上游是否发送用户停用或删除。仅收到群组成员变更时，员工账号可能仍有效 | 原会话可能仍可读私有文件。对于群组映射，管理员需预览并应用变更，再验证访问结果 |
| 删除目录员工 | 目录发送 Users DELETE，确认返回 `204` | 成员进入 `DEPROVISIONED`，清理组关系。用原企业会话验证后续访问被拒绝，重新分配前核对残留的授权映射 |

撤权时间从上游操作开始计算，包含上游等待、传输、重试和 SkillHub 处理时间。
例如 authentik 2026.11.0 的默认 SCIM 任务计划为每四小时全量同步一次，请在上游 Schedules 中核实。
若移出应用范围只在全量同步时触发删除，刚错过一轮就可能再等近四小时，失败重试还会延长等待。

紧急离职时，先在员工仍处于同步范围内时停用账号，确认停用事件已送达，再撤销分配。
记录上游操作、SCIM 响应和首次拒绝访问的时间。用原企业会话重读受保护文件，核对员工状态、
权限及审计记录，并检查能否重新登录。若仍能访问，立即按组织的应急流程处置并排查同步队列。
暂停目录连接会阻断后续同步，不能代替停用员工。另行核对存量 API 令牌、手工授权和其他登录来源。

### 12.2 SCIM Groups 试点

沿用 Users 的 SCIM base URL、组织 allowlist 和活跃目录连接。在部署配置中添加
`SKILLHUB_IDENTITY_DIRECTORY_GROUPS_ENABLED=true` 后，已授权的目录客户端会在
`/ResourceTypes` 和 `/Schemas` 看到 Group。该开关默认关闭。

先同步 Users，再向 `/Groups` 提交群组。`members[].value` 使用 SkillHub 返回的 User ID。
客户端可传稳定的 `externalId` 用于创建重试。群组可改名、同名查询及分页，客户端可用
`excludedAttributes=members` 获取轻量列表，用 `count=0` 获取满足筛选条件的总数。
更新和删除时回传 `ETag` 作为 `If-Match`，避免并发覆盖。

`SKILLHUB_IDENTITY_DIRECTORY_MAX_GROUP_MEMBERS` 默认 `1000`，支持 `1–1000`。Groups 写入同时
受上表的请求体和 PATCH 操作数上限约束。请求没有 Content-Length 时仍按实际字节数限制。
目录用户暂停时保留群组关系，Users DELETE 会清理该用户的群组关系并更新受影响的版本。
关闭 Groups 开关可回退群组接口，已有群组仍保留，Users DELETE 继续清理成员关系。
群组记录提供目录归属，Namespace 授权需要后续显式映射。

本地使用隔离 PostgreSQL 和 Spring 测试有界验收，命令见
[SCIM Groups OpenSpec](../openspec/changes/enterprise-identity-p2-scim-groups/README.md)。

### 12.3 飞书目录对账试点

使用飞书中国站企业自建应用，为一个普通通讯录用户组授予只读权限。组内仅支持直属用户，
当前支持最多 100 人，应用的通讯录授权范围须显式包含该组。先在飞书后台发布应用权限，
再为 SkillHub 服务配置以下变量。凭证由部署 secret 提供。飞书 OAuth 登录沿用自己的应用配置。

| 变量 | 默认值 | 用途 |
| --- | --- | --- |
| `SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ENABLED` | `false` | 开启飞书目录试点 |
| `SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ORGANIZATION_ID` | 空 | 唯一允许接入的 SkillHub 组织 ID |
| `SKILLHUB_IDENTITY_FEISHU_DIRECTORY_APP_ID` | 空 | 飞书企业自建应用 ID |
| `SKILLHUB_IDENTITY_FEISHU_DIRECTORY_APP_SECRET` | 空 | 飞书企业自建应用凭证 |

身份管理员在组织详情添加用户组 ID。保存前验证实际读取权限。启用后点击「预览变更」，
核对差异再点击「应用变更」。预览在 15 分钟后失效。范围变化或分页读取失败会保留原有数据，
组员移出只清除该来源的组员关系。应用不授予 Namespace 权限。

暂停来源或关闭试点开关可以停止对账并保留数据。数据库应用 V137 并创建飞书连接后，
旧镜像可能无法读取 `FEISHU` 协议记录。回退试点应在支持 V137 的镜像上关闭开关。

### 12.4 只读目录与定时预览

先在所有实例应用 V149 并保持调度关闭。已有飞书来源、运行历史和原地址继续可用，升级前生成的预览需重新读取。每个拉取来源只属于一个组织，使用独立的目录只读凭证。登录连接、SCIM 令牌和拉取凭证分别维护。禁止在仓库、浏览器、代理日志和支持工单中保存凭证或带参数的厂商请求 URL。

在所有后端挂载相同的 Spring 配置文件，通过 `SPRING_CONFIG_ADDITIONAL_LOCATION` 指定文件地址。以下是示例结构。凭证用运行环境中的密钥替换，按实际启用的来源保留配置段。`profiles` 的键由小写字母、数字及短横线组成，最多 64 字符，`feishu` 保留给 12.3。每个键只可创建一个来源。密钥轮换或配置变更时递增 `revision`，先暂停来源，等各节点配置一致后再试读和启用。更换租户、搜索根、授权主体或选定范围时新建独立来源，原来源保留历史，禁止把旧范围的人员当成新范围的离组对象。

```yaml
skillhub:
  identity:
    directory-pull:
      scheduling-enabled: false
      profiles:
        engineering:
          enabled: true
          organization-id: ${DIRECTORY_ORG}
          protocol: LDAP
          revision: 1
          url: ldaps://directory.example.org:636
          base-dn: ou=Engineering,dc=example,dc=org
          bind-dn: cn=directory-reader,ou=Services,dc=example,dc=org
          secret: ${DIRECTORY_BIND_PASSWORD}
          groups: ['63152d69-aaaa-4e30-baf3-f160c370fb00']
        sales:
          enabled: true
          organization-id: ${DIRECTORY_ORG}
          protocol: WECOM
          revision: 1
          app-id: ${DIRECTORY_CORP_ID}
          agent-id: ${DIRECTORY_AGENT_ID}
          secret: ${DIRECTORY_AGENT_SECRET}
          groups: ['2', '3']
```

| 来源 | 只读账户、授权范围和完整性检查 | 同步方式 |
| --- | --- | --- |
| 飞书 | 使用 12.3 的独立应用。核对授权范围、普通组人数、成员分页和人员资料 | 每次全量比较 |
| LDAP | 搜索根须同时覆盖 `groupOfNames` 及人员。绑定账号可读取 `entryUUID`、`cn`、`member`、`objectClass`、`displayName`，支持关键分页控制。配置组的 `entryUUID`。缺失 `member` 无法区分隐藏属性和空组，拒绝读取 | 每次全量比较 |
| AD | 在上例使用 `protocol: AD` 和组 `objectGUID` 的小写 UUID 文本。按二进制 GUID 查找，读取直接 `member` 分段，并分页反查 `memberOf`。两者必须一致。使用无跨域引用的搜索根。嵌套组、计算机和搜索根外成员会中止读取 | 每次全量比较 |
| 钉钉 | 企业内部应用使用 `protocol: DINGTALK`，`app-id` 填 AppKey，`secret` 填 AppSecret，无需 `agent-id`。授予通讯录授权范围查询、部门详情、部门用户 ID 列表及部门用户详情只读权限。核对 `/auth/scopes`、`/topapi/v2/department/get`、`/topapi/user/listid` 与 `/topapi/v2/user/list` 的游标分页结果 | 每次全量比较 |
| 企业微信 | 自建应用使用 CorpID、AgentId、应用 Secret。可见范围须包含完整部门，授予读取应用、部门、成员列表和成员详情权限。核对 `agent/get`、`department/get`、`user/simplelist` 与 `user/list`，只取直属成员 | 每次全量比较 |
| SCIM 2.0 | 继续独立接收已授权的写请求。页面记录最近接收时间和处理 HTTP 状态。读取请求不会更新记录，长时间未推送不会删除成员 | 上游推送，无拉取计划、无人工审批 |

LDAP 和 AD 仅支持 `ldaps://主机:端口`。将企业 CA 加入后端 JVM 信任库，确保证书匹配主机名。拒绝明文、跳转、越界 DN 和缺失稳定标识。绑定账号须具有所选范围完整的读取权限。仅对授予完整目录可见性的专用账号开放，不能依赖服务器主动报告每一次 ACL 过滤。企业微信和钉钉填写部门数字 ID，逐个授权选定部门或授权完整根部门。只显示部分人员的应用不可用于对账。每个新来源最多选择 32 个组或部门，逗号拼接后最多 256 字符，共最多 1,000 名不同人员。跨部门保留各条直接关系，父部门不继承子部门成员。人员按同一来源的稳定 ID 区分，不按姓名或邮箱合并。

**管理员执行步骤**

1. 在组织「身份接入 → 目录来源 → 添加来源」选择预配置的范围。保存时实际读取组、成员和资料。核对人数，测试并启用。可通过 `POST /api/v1/organizations/{organizationId}/directory-reconciliation/profiles/{key}` 创建，后续操作沿用飞书的连接路径。仅查看权限的管理员可以查看记录和待审差异。
2. 部署者设置 `SKILLHUB_IDENTITY_DIRECTORY_PULL_SCHEDULING_ENABLED=true` 后，管理员仍需在每个来源的设置中单独启动计划。间隔 15 至 10,080 分钟。向 `/{connectionId}/schedule` 提交 `{"minutes":60}` 启动，提交 `{}` 暂停。新计划在下一次调度检查时开始读取。暂停、改变计划或暂停来源都会使旧预览失效。暂停来源后需重新启用并设置计划。
3. 在总览打开对应告警，核对最近成功读取、上次应用、下一次读取、人数和变更。分页游标仅用于本次请求。中断、失效或丢失通知后，下次重新读取全部范围，与上次已应用的数据比较。重复读取不会消除尚未批准的差异。查看「运行记录」可追溯最近 20 次结果。记录诊断编号，不要提交原始响应或员工资料。
4. 预览有效期为 15 分钟。任一个组移出全员时，复核范围、原人数和移出关系数量，勾选后才能应用。调用 `/{connectionId}/runs/{runId}/apply` 时须在请求体原样提交来源的 `groupId` 和预览的 `originalMembers`、`removedRelationships`。应用前会重新读取。若结果、来源修订、权限或本地数据变化，重新预览。移出只移除该来源的组关系，团队授权映射需要另行预览和批准。
5. 限流或暂时不可用时，系统按 1、2、4 分钟退避，遵守更长的 `Retry-After`。超过一周的等待时间或用尽重试次数时停止自动重试。权限变化、目录不完整或配置错误时检查应用授权、证书和可见范围，修复后手动点击「预览变更」恢复。重复故障按来源和原因归并。执行节点中断后，其他节点可在 90 秒租约到期后接替。后台任务只发布预览，不能应用差异。
6. 紧急离职时立即在成员管理中暂停该员工，验证新请求被拒，再检查上游计划、SCIM 处理结果与授权映射。已签发的下载链接仍受原到期时间限制。退出试点时先暂停各来源与计划，再关闭部署开关，保留目录数据、审计和迁移。旧版本不能识别新协议时不得直接回退。

兼容性验证须区分 OpenLDAP、Samba AD 及 Windows Server AD。Samba AD 结果不能替代微软 AD 实测。钉钉和企业微信的生产应用授权、通讯录可见性和真实限流须在实际企业租户另行核验。

## 13 数据迁移

Flyway 仍是唯一 schema 变更入口：

- 路径：`server/skillhub-app/src/main/resources/db/migration/`
- 命名：`V{version}__{description}.sql`
- 启动策略：应用容器启动时自动执行迁移

GitHub 同步的 V76 迁移会创建系统管理的 `@github` 目录和 `github-sync-publisher` 系统账户。若升级前已有同名 namespace 或账户，迁移会明确失败并回滚，不会接管或改写原数据。部署前应检查这两个标识是否被占用；遇到冲突时先处理现有数据的归属，再重新启动迁移。


本次 GitHub 同步从 main 的 V75 schema 继续追加 V76–V119；main 已发行 V1–V75 不改名、不改 checksum。升级前备份数据库和对象存储，先在副本验证迁移与业务。早期未发布开发分支使用过 V66–V109 的不同编号，它们与 main 历史冲突，不能直接套用本次迁移，也不应通过 Flyway repair 掩盖 checksum/版本冲突。一次性开发库应使用新的隔离库重新建立；需要保留早期分支数据时须另行设计并验收数据迁移。回退镜像不等于数据库降级。
