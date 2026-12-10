# SkillHub for DeepSeek Harness

[English](#english) · [中文](#中文)

## English

Use the SkillHub plugin to browse a registry and install skills inside a DeepSeek Harness (DSH) Web Profile. For SkillHub plugin `0.7.0`, check the [Host requirements](./README.en.md#requirements-and-validation-scope) before installing. If your DSH version has newer Node.js requirements, follow its Host requirements.

Create an isolated Web Profile once, or substitute an existing Web Profile name. Stop its Host before adding the plugin.

```sh
dsh --profile skillhub-test --from-default-profile web --dump-config
npm view @astron-team/skillhub-dsh@0.7.0 version
dsh plugin --profile skillhub-test add @astron-team/skillhub-dsh@0.7.0 --ignore-scripts
dsh --profile skillhub-test --host 127.0.0.1 --port 0 --no-open
```

Open the local URL printed by DSH and look for SkillHub in the Web workspace. Search for a public skill in the default registry, `https://skill.xfyun.cn`. After installing a skill, check that it appears in the local SkillHub list. For a self-hosted registry, test and save its address in the plugin settings. Use a dedicated account and test workspace when checking writes, since profiles can share the skill inventory.

### Example: route model requests separately

SkillHub installs skills. [DSH Intelligent Router](https://github.com/XHToken/dsh-intelligent-router) is a separate plugin for choosing a model for a DSH request. If you need both, first confirm that SkillHub can read your registry. Then use the [router compatibility and installation guide](https://github.com/XHToken/dsh-intelligent-router#installation) for your DSH version, restart the target Host, and check that the router's Settings panel appears. Start with an ordered group of models already configured in DSH and send a small request through that group before using an installed skill.

The [Magpie integration design](https://github.com/XHToken/dsh-intelligent-router/blob/main/docs/magpie-integration.md) records the router's design inspiration. For implemented strategies, use the [routing strategy guide](https://github.com/XHToken/dsh-intelligent-router/blob/main/docs/routing-strategies.md). For CLI-only skill installation, see the [DeepSeek Harness integration guide](../../docs/dsh-integration-en.md).

## 中文

SkillHub 插件可在 DeepSeek Harness（DSH）的 Web Profile 中浏览注册中心并安装技能。安装 `0.7.0` 前，先核对 [Host 兼容要求](./README.md#环境与验证范围)。如果 DSH 版本要求更高的 Node.js 版本，以当前 Host 要求为准。

首次使用可用下面的命令新建 Web Profile，也可以将 `skillhub-test` 换成已有的 Web Profile 名称。安装插件前，先停止该 Profile 的 Host。

```sh
dsh --profile skillhub-test --from-default-profile web --dump-config
npm view @astron-team/skillhub-dsh@0.7.0 version
dsh plugin --profile skillhub-test add @astron-team/skillhub-dsh@0.7.0 --ignore-scripts
dsh --profile skillhub-test --host 127.0.0.1 --port 0 --no-open
```

打开 DSH 输出的本地地址，进入工作区的 SkillHub，在默认注册中心 `https://skill.xfyun.cn` 搜索公共技能。安装后在本地列表中确认技能可见。自托管实例可在插件设置中测试并保存地址。不同 Profile 可能共用技能清单，验证写入时使用专门的测试账号和工作区。

### 集成示例：为模型请求配置路由

SkillHub 管理技能安装，[DSH Intelligent Router](https://github.com/XHToken/dsh-intelligent-router) 是单独安装的模型路由插件。需要同时使用时，先在 SkillHub 确认可以读取注册中心，再按 [路由插件安装说明](https://github.com/XHToken/dsh-intelligent-router#installation) 核对 DSH 版本。安装后重启目标 Host，在设置中确认路由面板已经出现。选择 DSH 已配置的模型创建有序路由组，先发一条简短请求确认路由可用，再执行已安装的技能。

[Magpie 集成设计](https://github.com/XHToken/dsh-intelligent-router/blob/main/docs/magpie-integration.md) 介绍路由器的设计来源，当前已实现的功能以 [路由策略说明](https://github.com/XHToken/dsh-intelligent-router/blob/main/docs/routing-strategies.md) 为准。只用 CLI 安装技能时，见 [DeepSeek Harness 集成指南](../../docs/dsh-integration.md)。
