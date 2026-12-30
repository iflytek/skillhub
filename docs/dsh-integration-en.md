# DeepSeek Harness Integration Guide

This guide explains how to install SkillHub packages into
[DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness), whose CLI is `dsh`.

## Verified scope

The directory behavior described here was verified on 2026-09-20 against
`@deepseek-ai/dsh-skill-filesystem` at DeepSeek Harness commit
[`ddefc45`](https://github.com/deepseek-ai/deepseek-harness/tree/ddefc45fbc7f8e46dd73185e68295696d1297887/packages/skill/skill-filesystem).
That release is still a `0.1.x` developer preview; recheck the roots after upgrading dsh.

## Install into native dsh roots

dsh uses `<repository>/.dsh/skills` for project skills and `$DSH_HOME/skills`
(default `~/.dsh/skills`) for user skills. With the default home:

```bash
# User scope: ~/.dsh/skills/<skill-slug>/
skillhub install my-skill --agent dsh --scope user

# Project scope: run from the repository root
cd "$(git rev-parse --show-toplevel)"
skillhub install my-skill --agent dsh --scope project
```

Explicit `--agent dsh` without `--scope` defaults to the user root. Verify the local
SkillHub record with:

```bash
skillhub list --agent dsh
```

dsh watches configured skill roots, so added, renamed, or removed skills appear after
the next catalog refresh without restarting the process.

## Use the shared `.agents/skills` roots

dsh also scans project `.agents/skills` and user `~/.agents/skills`. This works with an
older SkillHub CLI that lacks the profile and lets multiple agents share one installation:

```bash
skillhub install my-skill --dir "$HOME/.agents/skills"
skillhub install my-skill --dir "$(git rev-parse --show-toplevel)/.agents/skills"
```

## Custom DSH_HOME

The SkillHub profile maps the default `~/.dsh/skills` root. If dsh uses a custom
`DSH_HOME`, pass its actual path explicitly:

```bash
skillhub install my-skill --dir "${DSH_HOME:-$HOME/.dsh}/skills"
```

## Project-root difference

dsh finds the nearest `.git` ancestor and treats it as the project root. SkillHub CLI
profiles use the current working directory. Running `--scope project --agent dsh` from a
repository subdirectory would therefore write a `.dsh/skills` directory that dsh does not
treat as the project root. Change to the path returned by `git rev-parse --show-toplevel`
before project-scoped installation.

## Skill names and Unicode limits

dsh uses the `SKILL.md` `name` as the skill identity and invocation name, and accepts only
ASCII kebab-case names matching `^[a-z0-9]+(?:-[a-z0-9]+)*$` (`isSkillName` in
`@deepseek-ai/dsh-skill`, [source](https://github.com/deepseek-ai/deepseek-harness/blob/ddefc45fbc7f8e46dd73185e68295696d1297887/packages/skill/skill/src/index.ts#L21)).
`@deepseek-ai/dsh-skill-filesystem` ignores packages whose name violates this rule, so dsh cannot
discover or invoke a package such as `name: 中文技能`; the SkillHub dsh plugin also rejects it
during install/import validation. The plain CLI `skillhub install --agent dsh` does not apply the
dsh name check: it can still write the skill directory and exit successfully, but the result is
not discoverable or usable by dsh and is not a working dsh installation. This is a dsh consumer
limit, not a SkillHub Registry limit: the Registry accepts Unicode names and normalizes `name` into
`skill.slug` at first publication (for example `name: 中文技能` → slug `中文技能`).

To publish to the Registry and also use the skill with dsh, use an ASCII kebab-case `name`
and put the Chinese display title in `metadata.display-name`:

```yaml
---
name: meeting-notes
description: Turn meeting notes into action items.
metadata:
  display-name: 会议纪要助手
---
```

- `name` must be ASCII kebab-case. It determines the slug, installation directory, dsh skill
  identity, and invocation name.
- `metadata.display-name` is a SkillHub display name shown in the SkillHub catalog, detail pages,
  and website. It does not change `name`, slug, installation coordinate, or the dsh invocation
  name. Installed dsh cards read `name` and `description` from the local `SKILL.md` (see
  `plugins/dsh/src/host/installed-presentation.ts`), so they still show the ASCII `name` and do
  not show `metadata.display-name`.
- Chinese `description` text and skill instructions are unaffected.
- A skill already published with a Chinese `name` cannot be renamed to an ASCII `name` in place:
  the slug is immutable after first publication, and changing `name` may produce a new
  slug/skill record. To target dsh, publish a new skill with an ASCII kebab-case `name` and
  `metadata.display-name`; adding `metadata.display-name` to a new version of the existing skill
  improves SkillHub presentation but does not make dsh accept the Chinese `name`. Revisit in-place
  compatibility after upstream dsh supports Unicode `name` values.
- See tracking issue [#1306](https://github.com/iflytek/skillhub/issues/1306) for this boundary
  and upstream progress.

## Compatibility boundary

- SkillHub writes `<skill-slug>/SKILL.md`, matching dsh's one-level bundle discovery.
- dsh also accepts a flat `<name>.md`; SkillHub packages still require root-level `SKILL.md`.
- `SKILL.md` needs an ASCII kebab-case `name` and a non-empty `description` frontmatter field; non-ASCII names are ignored by dsh and rejected by the SkillHub dsh plugin, and plain CLI `--agent dsh` installs may still write them but are not usable in dsh (see Skill names and Unicode limits).
- Format compatibility does not guarantee runtime compatibility. Agent-specific tools,
  commands, MCP servers, environment variables, and operating-system requirements still
  need separate validation.
- Review package contents and the SkillHub security report before installation. Never put a
  registry token in a skill package.

## Troubleshooting

If dsh does not discover an installed skill:

1. Run `skillhub list` and verify the recorded directory and status.
2. Confirm the layout is `<skill-root>/<skill-slug>/SKILL.md` without another nesting level.
3. Check that `name` is ASCII kebab-case and `description` is non-empty. If an installed card shows the English `name` rather than a Chinese title, that is expected: dsh reads `name` from the package, while `metadata.display-name` is shown in SkillHub.
4. For project scope, confirm the directory is under the nearest `.git` ancestor.
5. When using `DSH_HOME` or `DSH_AGENTS_HOME`, confirm installation used the actual configured root.
