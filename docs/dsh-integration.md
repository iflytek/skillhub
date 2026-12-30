# DeepSeek Harness 集成指南

本文说明如何把 SkillHub 中的技能安装到
[DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（CLI 名为 `dsh`）。

## 已验证范围

本文依据 DeepSeek Harness 提交
[`ddefc45`](https://github.com/deepseek-ai/deepseek-harness/tree/ddefc45fbc7f8e46dd73185e68295696d1297887/packages/skill/skill-filesystem)
中的 `@deepseek-ai/dsh-skill-filesystem` 行为编写，验证日期为 2026-09-20。
该版本仍处于 `0.1.x` developer preview；升级 dsh 后请重新核对技能根目录约定。

## 安装到 dsh 原生目录

dsh 的原生项目级和用户级技能根分别是 `<仓库>/.dsh/skills` 与
`$DSH_HOME/skills`（默认 `~/.dsh/skills`）。使用默认目录时：

```bash
# 用户级：安装到 ~/.dsh/skills/<skill-slug>/
skillhub install my-skill --agent dsh --scope user

# 项目级：从仓库根目录执行，安装到 .dsh/skills/<skill-slug>/
cd "$(git rev-parse --show-toplevel)"
skillhub install my-skill --agent dsh --scope project
```

省略 `--scope` 时，显式的 `--agent dsh` 默认选择用户级目录。安装后可用
SkillHub CLI 核对记录：

```bash
skillhub list --agent dsh
```

dsh 会监听已配置的技能根；新增、重命名或删除技能后，无需重启进程即可在后续技能目录
刷新中看到变化。

## 使用共享 `.agents/skills`

dsh 也原生扫描项目级 `.agents/skills` 和用户级 `~/.agents/skills`。因此在尚未升级到
含 `dsh` profile 的 SkillHub CLI 时，或需要与其他 Agent 共享同一份技能时，可以使用：

```bash
# 用户级共享目录
skillhub install my-skill --dir "$HOME/.agents/skills"

# 项目级共享目录；仍建议从仓库根目录执行
skillhub install my-skill --dir "$(git rev-parse --show-toplevel)/.agents/skills"
```

## 自定义 DSH_HOME

SkillHub CLI 的 `dsh` profile 对应默认的 `~/.dsh/skills`。如果 dsh 使用了自定义
`DSH_HOME`，请显式指定实际目录：

```bash
skillhub install my-skill --dir "${DSH_HOME:-$HOME/.dsh}/skills"
```

## 项目根目录差异

dsh 会向上查找最近的 `.git` 祖先作为项目根目录；SkillHub CLI 的项目级 profile
则以当前工作目录为根。如果在仓库子目录执行 `--scope project --agent dsh`，SkillHub
CLI 会写入子目录下的 `.dsh/skills`，而 dsh 不会把它当作项目根。项目级安装前应先
切换到 `git rev-parse --show-toplevel` 返回的目录。

## 技能名称与 Unicode 限制

DSH 以 `SKILL.md` 的 `name` 作为技能标识和调用名，只接受 ASCII kebab-case 名称
（`^[a-z0-9]+(?:-[a-z0-9]+)*$`，即 `@deepseek-ai/dsh-skill` 的 `isSkillName`，
[源码](https://github.com/deepseek-ai/deepseek-harness/blob/ddefc45fbc7f8e46dd73185e68295696d1297887/packages/skill/skill/src/index.ts#L21)）。
`@deepseek-ai/dsh-skill-filesystem` 会忽略名称不符合该规则的技能包，因此 DSH 无法发现或调用
`name: 中文技能` 这类技能；SkillHub DSH 插件在安装/导入校验时也会拒绝。CLI 的
`skillhub install --agent dsh` 不校验 DSH 名称规则，仍可能写入技能目录并返回成功，但该产物在 DSH 中
不可发现、不可使用，不能视为 DSH 安装成功。这是 DSH 消费方的限制，不是 SkillHub Registry 的限制：
Registry 允许 Unicode `name`，并在首次发布时把 `name` 规范化成 `skill.slug`（例如 `name: 中文技能` →
slug `中文技能`）。

需要同时发布到 Registry 并供 DSH 使用时，请使用 ASCII kebab-case `name`，中文等展示名放到
`metadata.display-name`：

```yaml
---
name: meeting-notes
description: 整理会议记录并生成待办事项。
metadata:
  display-name: 会议纪要助手
---
```

- `name` 必须满足 ASCII kebab-case；它决定 slug、安装目录名、DSH 技能标识和调用名。
- `metadata.display-name` 是 SkillHub 展示名，在 SkillHub 目录、详情页等网站界面可见；它不改变
  `name`、slug、安装坐标或 DSH 调用名。DSH 的已安装技能卡片读取本地 `SKILL.md` 的 `name` 和
  `description`（见 `plugins/dsh/src/host/installed-presentation.ts`），因此卡片仍显示 ASCII
  `name`，不会显示 `metadata.display-name`。
- 中文 `description` 和正文不受此限制。
- 已首次发布的中文 `name` 技能不能原地改成 ASCII `name`：`slug` 首次发布后不可变，修改 `name`
  可能得到新的 slug/技能记录。若以 DSH 为目标，请用 ASCII kebab-case `name` 和
  `metadata.display-name` 新发布一个技能；仅给现有技能的新版本补 `metadata.display-name` 可以改善
  SkillHub 展示，但不会让 DSH 接受中文 `name`。DSH 上游支持 Unicode `name` 后再评估原地兼容。
- DSH 名称兼容边界与上游进展见跟踪 issue [#1306](https://github.com/iflytek/skillhub/issues/1306)。

## 兼容性边界

- SkillHub 安装目录采用 `<skill-slug>/SKILL.md`，符合 dsh 对根目录一级技能包的发现规则。
- dsh 还支持根目录中的单文件 `<name>.md`；SkillHub 包仍以根级 `SKILL.md` 为规范入口。
- `SKILL.md` 需要 ASCII kebab-case `name` 和非空 `description` frontmatter；非 ASCII `name` 不会被 DSH 发现或使用，SkillHub DSH 插件会在安装/导入校验时拒绝；CLI `--agent dsh` 仍可能落盘，但产物在 DSH 中不可用（见「技能名称与 Unicode 限制」）。
- 格式兼容不代表运行时能力完全相同。技能依赖的 Agent 专用工具、命令、MCP server、
  环境变量和操作系统能力仍需单独验证。
- 安装前应审查技能内容和 SkillHub 安全报告；Registry Token 不应写入技能包。

## 故障排查

如果 dsh 未发现已安装技能：

1. 运行 `skillhub list`，确认安装目录和状态。
2. 确认目录结构为 `<技能根>/<skill-slug>/SKILL.md`，没有额外嵌套层级。
3. 检查 `SKILL.md` 的 `name` 是否为 ASCII kebab-case、`description` 是否非空。已安装卡片显示英文 `name` 而不是中文展示名时，这是 DSH 读取包内 `name` 的预期行为；`metadata.display-name` 只在 SkillHub 目录和网站展示。
4. 项目级安装确认位于最近的 `.git` 祖先下，而不是仓库子目录。
5. 自定义 `DSH_HOME` 或 `DSH_AGENTS_HOME` 时，确认安装命令使用了对应实际路径。
