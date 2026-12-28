import { expect, test } from 'bun:test'
import { realpath, mkdtemp, mkdir, rm, rename, symlink, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { readInstalledProjection, readAllInstalledProjection } from '../../../src/integrations/installed-projection'
import type { InventoryItem } from '../../../src/stores/inventory-store'

const registry = 'https://registry.example'
test('installed projection preserves both scopes and fixed versions without scanning other targets', async () => {
  const root = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-projection-')))
  try {
    const user = join(root, 'user')
    const project = join(root, 'project')
    const item: InventoryItem = { registry: registry + '/', namespace: 'demo', slug: 'writer', targets: [user, project].map(rootDir => ({ version: '1.2.0', fingerprint: 'original', agent: 'dsh', rootDir,
        installDir: join(rootDir, 'writer'), installedAt: '2026-10-14T00:00:00Z' })) }
    for (const target of item.targets) {
      await mkdir(join(target.installDir, '.skillhub'), { recursive: true })
      await writeFile(join(target.installDir, '.skillhub/metadata.json'), JSON.stringify({ ...item, version: target.version, fingerprint: target.fingerprint,
        agent: target.agent, installedAt: target.installedAt }))
      // No hash claim: local content may differ; presence alone is shown by this projection.
      await writeFile(join(target.installDir, 'SKILL.md'), 'locally edited')
    }
    const inventory = { read: async () => ({ items: [item,
      { ...item, registry: 'https://other.example' },
      { ...item, targets: [{ ...item.targets[0]!, rootDir: join(root, 'other-project'), installDir: '/not-read' }] },
      { ...item, targets: [{ ...item.targets[0]!, agent: 'other-agent' }] },
    ] }) }
    const targets = [{ scope: 'user' as const, root: user }, { scope: 'project' as const, root: project }]
    const result = await readInstalledProjection(inventory, registry, targets)
    expect(result.complete).toBe(true)
    expect(result.issues).toEqual([])
    expect(result.items.map(value => [value.scope, value.version, value.state])).toEqual([
      ['user', '1.2.0', 'present'], ['project', '1.2.0', 'present'],
    ])
    await rm(join(project, 'writer'), { recursive: true })
    expect((await readInstalledProjection(inventory, registry, targets)).items[1]!.state).toBe('missing')
    await symlink(join(user, 'writer'), join(project, 'writer'))
    const linked = await readInstalledProjection(inventory, registry, targets)
    expect(linked.complete).toBe(false)
    expect(linked.items[1]!.state).toBe('mismatch')
    await writeFile(join(user, 'writer/.skillhub/metadata.json'), '{')
    expect((await readInstalledProjection(inventory, registry, targets)).items[0]!.state).toBe('metadata-invalid')
  } finally { await rm(root, { recursive: true, force: true }) }
})

test('inventory failure is partial and escaping targets are reported without reading outside roots', async () => {
  const failed = await readInstalledProjection({ read: async () => { throw new Error('permission denied') } }, registry, [])
  expect(failed).toEqual({ items: [], complete: false, issues: ['inventory-unreadable'] })
  const trusted = resolve('/trusted')
  const item: InventoryItem = { registry, namespace: 'demo', slug: 'writer', targets: [
    { version: '1', agent: 'dsh', rootDir: trusted, installDir: resolve('/untrusted/secret'), installedAt: 'today' },
  ] }
  const result = await readInstalledProjection({ read: async () => ({ items: [item, item] }) }, registry,
    [{ scope: 'project', root: trusted }])
  expect(result.complete).toBe(false)
  expect(result.items).toHaveLength(1)
  expect(result.items[0]!.state).toBe('mismatch')
  expect(result.items[0]!.targetPath).toBe(join(trusted, 'writer'))
})


test('entry projection rejects missing, ambiguous and unsafe entries without inventing enabled state', async () => {
  const root = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-projection-entry-')))
  try {
    const path = join(root, 'writer')
    const target = { version: '1.2.0', fingerprint: 'original', agent: 'dsh', rootDir: root,
      installDir: path, installedAt: '2026-10-14T00:00:00Z' }
    const item: InventoryItem = { registry, namespace: 'demo', slug: 'writer', targets: [target] }
    await mkdir(join(path, '.skillhub'), { recursive: true })
    await writeFile(join(path, '.skillhub/metadata.json'), JSON.stringify({ ...item, ...target }))
    const inventory = { read: async () => ({ items: [item] }) }
    const read = () => readInstalledProjection(inventory, registry, [{ scope: 'project', root }])
    for (const mode of ['missing', 'enabled', 'both', 'disabled', 'symlink'] as const) {
      if (mode === 'enabled') await writeFile(join(path, 'SKILL.md'), 'content')
      if (mode === 'both') await writeFile(join(path, 'SKILL.md.disabled'), 'content')
      if (mode === 'disabled') await rm(join(path, 'SKILL.md'))
      if (mode === 'symlink') { await rename(join(path, 'SKILL.md.disabled'), join(path, 'other.md')); await symlink(join(path, 'other.md'), join(path, 'SKILL.md')) }
      const result = await read()
      const valid = mode === 'enabled' || mode === 'disabled'
      expect(result.complete).toBe(valid)
      expect(result.items[0]!.state).toBe(valid ? 'present' : 'unreadable')
      expect(result.items[0]!.installationState).toBe(valid ? mode : undefined)
      expect(result.issues).toEqual(valid ? [] : ['target-unreadable'])
    }
  } finally { await rm(root, { recursive: true, force: true }) }
})


test('all-source projection keeps trusted source identity and default source filtering', async () => {
  const root = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-all-sources-')))
  try {
    const items: InventoryItem[] = []
    for (const [scope, source] of [['user', registry], ['project', 'https://other.example']] as const) {
      const rootDir = join(root, scope)
      const target = { version: '1.0.0', agent: 'dsh', rootDir, installDir: join(rootDir, 'writer'), installedAt: 'today' }
      const item = { registry: source, namespace: 'demo', slug: 'writer', targets: [target] }
      items.push(item)
      await mkdir(join(target.installDir, '.skillhub'), { recursive: true })
      await writeFile(join(target.installDir, '.skillhub/metadata.json'), JSON.stringify({ ...item, ...target }))
      await writeFile(join(target.installDir, 'SKILL.md'), 'content')
    }
    const inventory = { read: async () => ({ items }) }
    const targets = [{ scope: 'user' as const, root: join(root, 'user') }, { scope: 'project' as const, root: join(root, 'project') }]
    const all = await readAllInstalledProjection(inventory, targets)
    expect(all.complete).toBe(true)
    expect(all.items.map(item => [item.registry, item.scope, item.state])).toEqual([
      [registry, 'user', 'present'], ['https://other.example', 'project', 'present'],
    ])
    expect((await readInstalledProjection(inventory, registry, targets)).items).toHaveLength(1)
    expect(await readAllInstalledProjection({ read: async () => { throw new Error('unreadable') } }, targets))
      .toEqual({ items: [], complete: false, issues: ['inventory-unreadable'] })
  } finally { await rm(root, { recursive: true, force: true }) }
})

test('projection accepts an approved DSH Unicode slug and still rejects an escaping slug', async () => {
  const root = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-projection-unicode-')))
  try {
    const target = { version: '1.0.0', agent: 'dsh', rootDir: root, installDir: join(root, '中文技能'), installedAt: 'today' }
    const item: InventoryItem = { registry, namespace: 'demo', slug: '中文技能', targets: [target] }
    await mkdir(join(target.installDir, '.skillhub'), { recursive: true })
    await writeFile(join(target.installDir, '.skillhub/metadata.json'), JSON.stringify({ ...item, ...target }))
    await writeFile(join(target.installDir, 'SKILL.md'), 'content')
    const inventory = { read: async () => ({ items: [item] }) }
    const targets = [{ scope: 'project' as const, root }]
    expect(await readInstalledProjection(inventory, registry, targets)).toMatchObject({
      complete: true, issues: [], items: [{ slug: '中文技能', state: 'present', targetPath: target.installDir }],
    })
    expect((await readAllInstalledProjection(inventory, targets)).items).toHaveLength(1)
    const invalid: InventoryItem = { ...item, slug: '../escape', targets: [{ ...target, installDir: join(root, '../escape') }] }
    expect(await readInstalledProjection({ read: async () => ({ items: [invalid] }) }, registry, targets))
      .toEqual({ items: [], complete: false, issues: ['invalid-record'] })
  } finally { await rm(root, { recursive: true, force: true }) }
})

test('records outside approved DSH targets do not make the projection incomplete', async () => {
  const root = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-projection-foreign-')))
  try {
    const rootDir = join(root, 'skills')
    const target = { version: '1.0.0', agent: 'dsh', rootDir, installDir: join(rootDir, 'writer'), installedAt: 'today' }
    const item: InventoryItem = { registry, namespace: 'demo', slug: 'writer', targets: [target] }
    await mkdir(join(target.installDir, '.skillhub'), { recursive: true })
    await writeFile(join(target.installDir, '.skillhub/metadata.json'), JSON.stringify({ ...item, ...target }))
    await writeFile(join(target.installDir, 'SKILL.md'), 'content')
    const foreignAgent = { ...item, slug: '中文技能', targets: [{ ...target, agent: 'claude-code' }] }
    const foreignRoot = { ...item, slug: '另外技能', targets: [
      { ...target, rootDir: join(root, 'other'), installDir: join(root, 'other', '另外技能') },
    ] }
    const otherSource = { ...foreignAgent, registry: 'https://other.example' }
    const inventory = { read: async () => ({ items: [item, foreignAgent, foreignRoot, otherSource] }) }
    const targets = [{ scope: 'user' as const, root: rootDir }]
    expect(await readAllInstalledProjection({ read: async () => ({ items: [foreignAgent, foreignRoot, otherSource] }) }, targets))
      .toEqual({ items: [], complete: true, issues: [] })
    expect(await readInstalledProjection(inventory, registry, targets)).toMatchObject({
      complete: true, issues: [], items: [{ scope: 'user', slug: 'writer', state: 'present' }],
    })
    const all = await readAllInstalledProjection(inventory, targets)
    expect(all.complete).toBe(true)
    expect(all.issues).toEqual([])
    expect(all.items.map(value => [value.registry, value.scope, value.slug])).toEqual([[registry, 'user', 'writer']])
  } finally { await rm(root, { recursive: true, force: true }) }
})

test('DSH-scoped invalid slugs still make the projection incomplete', async () => {
  const root = resolve('/trusted')
  const item: InventoryItem = { registry, namespace: 'demo', slug: '../escape', targets: [
    { version: '1', agent: 'dsh', rootDir: root, installDir: join(root, '../escape'), installedAt: 'today' },
  ] }
  const targets = [{ scope: 'project' as const, root }]
  expect(await readInstalledProjection({ read: async () => ({ items: [item] }) }, registry, targets))
    .toEqual({ items: [], complete: false, issues: ['invalid-record'] })
  expect(await readAllInstalledProjection({ read: async () => ({ items: [item] }) }, targets))
    .toEqual({ items: [], complete: false, issues: ['invalid-record'] })
})
