# 参与贡献 SkillHub

[English contribution guide](./CONTRIBUTING.md)

## 选择适合的贡献

- 修正文档时，请指出有问题的命令或链接，并说明核对的版本。
- 报告功能问题时，请提供环境、复现步骤、预期结果、实际结果和去除敏感信息的输出。安全问题通过 [GitHub 私密漏洞报告](https://github.com/iflytek/skillhub/security/advisories/new) 或内部安全流程反馈。
- 较大的功能或行为变更先开 Issue 讨论。查看 [仓库说明](./AGENTS.md) 和对应的 [工程规范](./.trellis/spec/index.md)，再选择涉及的模块和验证范围。

## 本地验证和提交

按照 [中文 README](./README_zh.md) 设置环境，从目标分支建立工作分支。根据 [测试与质量规范](./.trellis/spec/testing/index.md) 运行受影响的检查。文档改动要核对链接和命令，修改文档站内容时还应构建文档站。

提交时使用 `git commit -s`，让 DCO 签署与提交作者身份一致。PR 正文写清问题、变更范围和实际运行的检查。首次贡献时，按 PR 上的 `license/cla` 链接签署贡献者协议。详细要求见 [完整贡献指南](./CONTRIBUTING.md)。
