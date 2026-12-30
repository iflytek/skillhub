# 容器隔离的 Agent Skill 自动化评测平台

本文档说明 SkillHub 技能自动化评测平台（OSPP 2026 `#26d8e0078`）的架构契约、评测集规范、Docker 沙箱安全边界、多实例部署配置、一键无密钥回归测试与真实模型端到端演示步骤。

## 1. 架构概览

Skill 包在真实 Agent 运行时中执行时可能读取文件、运行辅助脚本并调用工具，仅对静态文件结构做校验无法验证其真实执行效果。评测平台在不破坏既有技能发布、版本管理与硬删除语义的前提下，新增独立评测闭环：

```
Web 评测面板 / OpenAPI (/api/v1/eval/*, /api/web/eval/*)
        │
        ├── EvalDatasetAppService ──► EvalDatasetValidator (Schema v1, 4 MiB 统一预算)
        │        ├── custom (USER_PROVIDED) 导入校验并冻结为不可变对象存储快照
        │        └── auto (MODEL_GENERATED) 基于固定版本 SKILL.md 调用 LLM 生成 → 同一校验 → 冻结快照
        │
        ├── EvalTaskAppService / EvalTaskOrchestrator
        │        ├── 状态机: PENDING → PREPARING → QUEUED → RUNNING → SCORING → SUCCEEDED / FAILED / TIMEOUT / CANCELLED
        │        ├── 入队即启动任务级超时看门狗（覆盖排队 + 容器执行）
        │        ├── EvalRunner SPI: DockerOpenCodeEvalRunner (opencode) / RecordedEvalRunner (recorded)
        │        └── EvalRuleEvaluator: EXACT / CONTAINS / REGEX / JSON_FIELD 加权规则评分 + 幂等报告落库
        │
        └── EvalTaskLifecycleManager
                 ├── 启动恢复 (ApplicationReadyEvent) + 定时陈旧任务对账 (@Scheduled, keyset 游标分页)
                 └── 孤儿容器 (label=skillhub.eval.managed=true) 与孤儿暂存目录安全清理
```

### 数据库与存储边界

- 迁移脚本：`V160__eval_platform_foundation.sql`，仅新增独立表 `eval_dataset`、`eval_task`、`eval_report`，零修改既有表结构或历史数据。
- `eval_task.dataset_id` 采用 `ON DELETE RESTRICT`，防止运行中任务关联的已冻结评测集被静默解绑；`SkillHardDeleteService` 先删除 `skill_version`（级联清理 `eval_task` 与 `eval_report`）再删除 `skill`（级联清理 `eval_dataset`），既有硬删除链路完全兼容。
- 评测集快照、执行日志（`run.log`）与 OpenCode 轨迹（`trajectory.json`）通过 `ObjectStorageService` 接口存取，不绑定单一云厂商存储实现。

## 2. 评测集规范（Dataset Schema v1）

评测集来源字段在领域与数据库层定义为 `USER_PROVIDED` 与 `MODEL_GENERATED`，在 API `displayType` 与前端界面中分别展示为 `custom` 与 `auto`。两条链路共用同一 `EvalDatasetValidator` 校验器与 `4 MiB` UTF-8 字节上限，校验通过后立即写入对象存储并冻结（`status = FROZEN`），冻结后不可篡改。

```json
{
  "schemaVersion": "v1",
  "cases": [
    {
      "caseId": "case-1",
      "input": "Use the skill to summarize the weather forecast for Hefei.",
      "rule": {
        "type": "CONTAINS",
        "expected": "Hefei",
        "weight": 1.0
      }
    },
    {
      "caseId": "case-2",
      "input": "Return a structured JSON status payload.",
      "rule": {
        "type": "JSON_FIELD",
        "field": "status",
        "expected": "ok",
        "weight": 2.0
      }
    }
  ]
}
```

支持的确定性规则类型（`EvalRuleEvaluator`）：

| `rule.type` | 必填字段 | 判定语义 |
|---|---|---|
| `EXACT` | `expected` | Agent 最终输出 trim 后与 `expected` 完全一致 |
| `CONTAINS` | `expected` | Agent 最终输出包含子串 `expected` |
| `REGEX` | `expected` | Agent 最终输出匹配正则 `expected`（带正则长度保护） |
| `JSON_FIELD` | `field`, `expected` | 解析输出中的 JSON 对象（支持提取 Markdown `json` 代码块），按点分路径读取 `field` 并与 `expected` 比较 |

综合评分计算公式为加权归一化分值：`overallScore = ∑ 通过用例权重 / ∑ 全部用例权重`（持久化区间为 `[0.0, 1.0]`，Web 报告界面按 `0.0%–100.0%` 百分比展示）。

## 3. 五维容器隔离与宿主机 LLM 网关

真实 Agent 运行时（`OpenCode 1.19.6`）在独立的 Docker 沙箱容器内加载目标版本的完整技能包并执行评测用例。`DockerOpenCodeEvalRunner` 强制施加五维隔离边界：

1. **网络隔离与零密钥泄露**：容器以 `--network none` 运行，容器内不存在外网网卡、也**不注入任何真实模型 API Key**。容器内 `eval_harness.py` 在 `127.0.0.1` 随机端口启动带一次性随机 Bearer Token 的本地回环代理，仅将白名单字段（`messages`、`tools`、`tool_choice`、`temperature`）通过容器 `stdin/stdout` JSON 帧协议转发给宿主机侧 `EvalAgentLlmGateway`；宿主机侧强制覆盖 `model` 与 `stream=false`、施加单任务最大调用次数预算（默认 `64` 次）与响应体积上限（默认 `8 MiB`）后再代为请求上游模型。
2. **文件系统隔离**：`--read-only` 只读根文件系统；宿主机暂存的技能包、冻结评测集快照与 `task.json` 以 `:ro` 只读卷挂载至 `/eval-input`；仅 `/workspace` 与 `/tmp` 为显式限制容量的内存 `tmpfs`（`rw,nosuid,nodev,uid=10001,gid=10001,mode=0700`）。宿主机侧 `SkillStageExtractor` 执行暂存根目录 `fsuid` 属主核验、逐段路径规范化与 `LinkOption.NOFOLLOW_LINKS` 符号链接拦截，阻断路径穿越与本地符号链接提权。
3. **进程与权限隔离**：`--init` 回收子进程防止僵尸进程耗尽 PID 配额、`--pids-limit 64`、`--cap-drop ALL`、`--security-opt no-new-privileges`、非特权用户 `--user 10001:10001`。
4. **计算与内存资源限制**：`--cpus`（默认 `1.0`）、`--memory`（默认 `512m`）与 `--memory-swap`（默认与 `--memory` 相等以禁用 Swap），所有容量与核数令牌均经严格白名单正则校验后才传入 `ProcessBuilder`。
5. **双重超时与强制清理**：容器内按 `perCaseTimeoutSeconds` 控制单条用例执行时长；宿主机编排器在任务入队时即启动超时看门狗，超时、取消、异常退出或应用关闭时均执行 `docker rm -f` 与暂存目录递归清理。

## 4. 构建沙箱镜像（支持多架构与 RISC-V64）

在仓库根目录构建本地评测沙箱镜像：

```bash
docker build -t skillhub-eval-runner:latest eval-runner
```

- `eval-runner/Dockerfile` 固定下载 `OpenCode v1.19.6` 官方发布归档并做 SHA-1 校验，同时内置 `ripgrep`（供 OpenCode `skill` 工具在 `--network none` 离线扫描技能目录）。
- 面向 `linux/amd64` 与 `linux/arm64` 安装原生 `opencode` 二进制；面向 `linux/riscv64`（上游暂未发布预编译原生二进制）自动安装协议兼容的 `opencode_riscv64_shim.py` 轻量 Agent 循环，保持同一 CLI 参数、NDJSON 轨迹输出与工具调用行为，遵循仓库 [RISCV64 兼容策略](RISCV64.md)。

## 5. 服务端配置与多副本部署

评测元数据 API 与生命周期管理默认启用（`skillhub.eval.enabled=true`，保证 OpenAPI 契约一致可用；亦可显式设为 `false` 完全隐藏端点），而所有外部模型调用与容器执行器均**默认关闭**（`skillhub.eval.llm.mode=disabled`、`skillhub.eval.docker.enabled=false`、`skillhub.eval.allow-recorded-runner=false`），升级既有环境时不会在未准备沙箱镜像的机器上意外暴露付费模型调用或触发 `docker` 子进程失败。

### 核心环境变量 / 配置项

| 环境变量 | 对应属性 | 默认值 | 说明 |
|---|---|---|---|
| `SKILLHUB_EVAL_ENABLED` | `skillhub.eval.enabled` | `true` | 启用评测 API、编排器与生命周期恢复（设为 `false` 时关闭全部评测 Bean 与端点） |
| `SKILLHUB_EVAL_DEFAULT_RUNTIME` | `skillhub.eval.default-runtime` | `opencode` | 默认运行时（`opencode` 或测试用 `recorded`） |
| `SKILLHUB_EVAL_ALLOW_RECORDED_RUNNER` | `skillhub.eval.allow-recorded-runner` | `false` | 是否启用离线录制 Runner（仅本地联调/测试开启） |
| `SKILLHUB_EVAL_DOCKER_ENABLED` | `skillhub.eval.docker.enabled` | `false` | 启用 `DockerOpenCodeEvalRunner`（需本机 Docker 与 `skillhub-eval-runner` 镜像） |
| `SKILLHUB_EVAL_DOCKER_IMAGE` | `skillhub.eval.docker.image` | `skillhub-eval-runner:latest` | 评测沙箱镜像名 |
| `SKILLHUB_EVAL_DOCKER_CPU_LIMIT` | `skillhub.eval.docker.cpu-limit` | `1.0` | 单容器 CPU 配额 |
| `SKILLHUB_EVAL_DOCKER_MEMORY_LIMIT` | `skillhub.eval.docker.memory-limit` | `512m` | 单容器内存上限（自动同步限制 `--memory-swap`） |
| `SKILLHUB_EVAL_DOCKER_PIDS_LIMIT` | `skillhub.eval.docker.pids-limit` | `64` | 单容器最大进程/线程数 |
| `SKILLHUB_EVAL_LLM_MODE` | `skillhub.eval.llm.mode` | `disabled` | `openai-compatible`（真实模型）、`recorded`（确定性录制响应）或 `disabled` |
| `SKILLHUB_EVAL_LLM_BASE_URL` | `skillhub.eval.llm.base-url` | `https://openrouter.ai/api/v1` | OpenAI-compatible 接口根地址 |
| `SKILLHUB_EVAL_LLM_API_KEY` | `skillhub.eval.llm.api-key` | 空 | 宿主机侧持有的模型密钥（绝不进入评测容器） |
| `SKILLHUB_EVAL_LLM_MODEL` | `skillhub.eval.llm.model` | `deepseek/deepseek-v4.1-flash-1214` | `auto` 生成评测集与容器内 Agent 共用的模型标识 |
| `SKILLHUB_EVAL_LLM_TIMEOUT_SECONDS` | `skillhub.eval.llm.timeout-seconds` | `180` | 单次 LLM 请求超时秒数（兼顾开启思考模式的推理模型，自动剥离内联 `<think>` 前缀） |
| `SKILLHUB_EVAL_RECOVERY_GRACE_SECONDS` | `skillhub.eval.recovery.grace-seconds` | `60` | 陈旧任务对账结算前附加在 `timeoutSeconds` 之后的宽限秒数 |
| `SKILLHUB_EVAL_RECOVERY_STARTUP_RECONCILE_ALL_UNOWNED` | `skillhub.eval.recovery.startup-reconcile-all-unowned` | `false` | 启动时是否立即结算所有非本进程持有的活动任务 |

### 单实例 vs 多副本（Helm / 滚动升级）注意事项

- **多副本默认安全（`startup-reconcile-all-unowned=false`）**：在多副本或滚动升级场景下，新启动的后端实例只会清理**已超过 `createdAt + timeoutSeconds + graceSeconds`** 的陈旧任务，不会误杀其它健康副本正在执行的评测任务与容器。
- **单实例快速收敛（可选 `startup-reconcile-all-unowned=true`）**：若明确为单节点单进程部署，可将该项设为 `true`，使进程重启后立即将崩溃前遗留的非终态任务收敛为 `FAILED`（若崩溃于 `SCORING` 报告已落库之后，则幂等恢复为 `SUCCEEDED`，绝不重复生成第二份报告）。
- **权限矩阵**：仅技能负责人（且未处于 `ownerReadOnly`）、所属命名空间的 `OWNER`/`ADMIN` 或平台 `SUPER_ADMIN` 可创建评测集、发起评测任务或取消任务；每次数据集冻结、任务创建与任务取消均写入 `AuditLogService` 审计日志。

## 6. 一键无密钥离线回归测试

自动化回归测试完全不依赖真实 API Key 或公网连接：录制模型客户端（`RecordedEvalModelClient`）、宿主机录制网关（`EvalAgentLlmGateway` `recorded` 模式）与 `RecordedEvalRunner` / `DockerOpenCodeEvalRunner` 走过**完全相同的任务状态机、Runner 协议、规则评测器与幂等报告落库链路**。

在 Linux / macOS / Git Bash 下执行：

```bash
bash scripts/run-eval-regression.sh
```

在 Windows PowerShell 下执行：

```powershell
pwsh -File scripts/run-eval-regression.ps1
```

> 说明：若本机已构建 `skillhub-eval-runner:latest` 镜像，`DockerOpenCodeEvalRunnerIntegrationTest` 会一并启动真实 `--network none` OpenCode 沙箱容器，运行契约测试与五维隔离对抗探针（验证外网阻断、根盘只读、无真实密钥环境变量、`init` PID 1、`10001:10001` 非特权 UID）；若 CI 节点未构建该镜像，Docker 专属测试通过 JUnit `Assumptions` 自动跳过，其余 Testcontainers 数据库集成测试与前端测试仍完整执行。

## 7. 真实模型 + 真实 OpenCode 沙箱端到端演示指南

以下流程使用真实 OpenRouter（或任意 OpenAI-compatible 供应商）模型与真实 `OpenCode` 容器沙箱完成 `custom` + `auto` 全链路演示：

### 步骤 1：构建沙箱镜像并准备依赖服务

```bash
docker build -t skillhub-eval-runner:latest eval-runner
make dev
```

### 步骤 2：以真实模型与 Docker 沙箱模式启动后端和前端

在终端 1 启动后端（将 `<YOUR_API_KEY>` 替换为真实密钥，切勿提交到仓库）：

```bash
cd server
SKILLHUB_EVAL_ENABLED=true \
SKILLHUB_EVAL_DOCKER_ENABLED=true \
SKILLHUB_EVAL_LLM_MODE=openai-compatible \
SKILLHUB_EVAL_LLM_BASE_URL=https://openrouter.ai/api/v1 \
SKILLHUB_EVAL_LLM_API_KEY="<YOUR_API_KEY>" \
SKILLHUB_EVAL_LLM_MODEL="deepseek/deepseek-v4.1-flash-1214" \
./mvnw -pl skillhub-app -am spring-boot:run -Dspring-boot.run.profiles=dev
```

> 已验证兼容的高性价比/开源模型示例：`deepseek/deepseek-v4.1-flash-1214`、`qwen/qwen4-35b-a3b`、`google/gemma-4-26b-a4b-it`。

在终端 2 启动前端：

```bash
make dev-web
```

### 步骤 3：在 Web 页面完成 `custom` 与 `auto` 端到端评测

1. 打开浏览器访问 `http://localhost:3000`，登录技能负责人或管理员账号，进入任意已发布技能详情页（例如 `/space/global/weather`），切换到 **「评测」（Evaluation）** 标签页。
2. **创建 `custom` 评测集**：在「新建评测集 → 导入 custom JSON」中输入名称（如 `custom-smoke-v1`），点击「填充示例模板」或粘贴自定义 Schema v1 JSON，点击「校验并冻结 custom 评测集」，完成后点击「查看快照」核验不可变快照。
3. **创建 `auto` 评测集**：切换到「模型生成 auto 评测集」，输入名称（如 `auto-llm-v1`）、选择目标版本与用例数量，点击「生成并冻结 auto 评测集」；后端自动读取该版本 `SKILL.md` 调用真实模型生成 Schema v1 用例并完成校验与冻结。
4. **发起 Docker 隔离评测任务**：在「发起评测任务」中选择目标版本、绑定上述 `custom` 或 `auto` 已冻结评测集（或直接选择「按需自动生成 auto 评测集」），运行时选择 **OpenCode（Docker 隔离沙箱）**，点击「启动评测」。
5. **查看实时日志与评分报告**：任务状态从 `QUEUED` → `RUNNING` → `SCORING` → `SUCCEEDED` 自动轮询刷新；点击「报告与日志」即可查看综合评分、用例通过率、逐例输入/期望断言/Agent 实际输出/判定说明，以及容器内的完整分片执行日志。
