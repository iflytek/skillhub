import { createHash } from 'node:crypto'
import { describe, expect, test } from 'bun:test'
import { mkdir, readFile, rm, symlink, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { createTempHome } from '../helpers/temp-env'
import { runCli } from '../helpers/run-cli'

const FAKE_REGISTRY_A = 'http://registry-a.test'
const FAKE_REGISTRY_B = 'http://registry-b.test'
const INSTALLED_AT = '2024-01-15T10:00:00.000Z'

async function seedInventory(home: string, items: object[]) {
  const skillhubDir = join(home, '.skillhub')
  await mkdir(skillhubDir, { recursive: true })
  await writeFile(
    join(skillhubDir, 'inventory.json'),
    JSON.stringify({ items }, null, 2)
  )
}

function sha256(content: string): string {
  return createHash('sha256').update(content).digest('hex')
}

function fingerprint(files: Record<string, string>): string {
  return `sha256:${createHash('sha256').update(Object.entries(files)
    .sort(([left], [right]) => left.localeCompare(right))
    .map(([path, content]) => `${path}:${sha256(content)}\n`).join('')).digest('hex')}`
}

async function seedInstall(
  installDir: string,
  identity: { registry: string; namespace: string; slug: string; version: string; agent: string; fingerprint?: string },
  files: Record<string, string>,
  options: { includeBaseline?: boolean } = {}
) {
  await mkdir(join(installDir, '.skillhub'), { recursive: true })
  for (const [path, content] of Object.entries(files)) {
    const absolute = join(installDir, path)
    await mkdir(join(absolute, '..'), { recursive: true })
    await writeFile(absolute, content)
  }
  const baseline = Object.fromEntries(
    Object.entries(files).map(([path, content]) => [path, sha256(content)])
  )
  await writeFile(
    join(installDir, '.skillhub', 'metadata.json'),
    JSON.stringify({
      schemaVersion: 1,
      registry: identity.registry,
      namespace: identity.namespace,
      slug: identity.slug,
      version: identity.version,
      ...(identity.fingerprint ? { fingerprint: identity.fingerprint } : {}),
      ...(options.includeBaseline === false ? {} : { files: baseline }),
      agent: identity.agent,
      installedAt: INSTALLED_AT
    }, null, 2)
  )
}

function inventoryItem(
  installDir: string,
  identity: { registry: string; namespace: string; slug: string; version: string; agent: string; fingerprint?: string }
) {
  return {
    registry: identity.registry,
    namespace: identity.namespace,
    slug: identity.slug,
    version: identity.version,
    ...(identity.fingerprint ? { fingerprint: identity.fingerprint } : {}),
    targets: [{
      agent: identity.agent,
      rootDir: join(installDir, '..'),
      installDir,
      installedAt: INSTALLED_AT
    }]
  }
}

describe('verify command', () => {
  test('reports matched files and exits 0 for a clean installation', async () => {
    const { home } = await createTempHome()
    const identity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'demo', version: '1.0.0', agent: 'codex' }
    const installDir = join(home, 'skills', 'codex', 'demo')
    await seedInstall(installDir, identity, {
      'SKILL.md': '# demo\n',
      'scripts/run.sh': '#!/usr/bin/env bash\necho ok\n'
    })
    await seedInventory(home, [inventoryItem(installDir, identity)])

    const json = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(json.exitCode).toBe(0)
    expect(json.stderr).toBe('')
    const report = JSON.parse(json.stdout)
    expect(report).toMatchObject({
      ok: true,
      registry: FAKE_REGISTRY_A,
      summary: { checked: 1, matched: 1, drifted: 0, missing: 0, unverified: 0 }
    })
    expect(report.items).toEqual([expect.objectContaining({
      coordinate: '@team/demo',
      version: '1.0.0',
      status: 'matched',
      files: [
        { path: 'SKILL.md', status: 'matched' },
        { path: 'scripts/run.sh', status: 'matched' }
      ]
    })])

    const human = await runCli(['verify', '--registry', FAKE_REGISTRY_A], {
      HOME: home,
      USERPROFILE: home
    })
    expect(human.exitCode).toBe(0)
    expect(human.stdout).toContain('Verification: 1 matched, 0 drifted, 0 missing, 0 unverified, 1 checked')
    expect(human.stdout).toContain('matched    @team/demo@1.0.0  codex')
  })

  test('reports drifted, added and missing files and exits nonzero without repairing', async () => {
    const { home } = await createTempHome()
    const identity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'demo', version: '1.0.0', agent: 'codex' }
    const installDir = join(home, 'skills', 'codex', 'demo')
    await seedInstall(installDir, identity, {
      'SKILL.md': '# demo\n',
      'scripts/run.sh': '#!/usr/bin/env bash\necho ok\n',
      'obsolete.txt': 'old\n'
    })
    await seedInventory(home, [inventoryItem(installDir, identity)])

    await writeFile(join(installDir, 'SKILL.md'), '# modified\n')
    await writeFile(join(installDir, 'added.txt'), 'new\n')
    await rm(join(installDir, 'obsolete.txt'))

    const json = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(json.exitCode).toBe(1)
    const report = JSON.parse(json.stdout)
    expect(report.ok).toBe(false)
    expect(report.summary).toEqual({ checked: 1, matched: 0, drifted: 1, missing: 0, unverified: 0 })
    expect(report.items[0]).toMatchObject({
      status: 'drifted',
      files: [
        { path: 'SKILL.md', status: 'drifted' },
        { path: 'added.txt', status: 'drifted' },
        { path: 'obsolete.txt', status: 'missing' },
        { path: 'scripts/run.sh', status: 'matched' }
      ]
    })

    const human = await runCli(['verify', '--registry', FAKE_REGISTRY_A], {
      HOME: home,
      USERPROFILE: home
    })
    expect(human.exitCode).toBe(1)
    expect(human.stdout).toContain('SKILL.md (drifted)')
    expect(human.stdout).toContain('obsolete.txt (missing)')

    expect(await readFile(join(installDir, 'SKILL.md'), 'utf8')).toBe('# modified\n')
    expect(await readFile(join(installDir, 'added.txt'), 'utf8')).toBe('new\n')
  })

  test('treats line-ending changes as byte-level drift', async () => {
    const { home } = await createTempHome()
    const identity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'line-endings', version: '1.0.0', agent: 'codex' }
    const installDir = join(home, 'skills', 'codex', 'line-endings')
    await seedInstall(installDir, identity, { 'SKILL.md': '# demo\necho ok\n' })
    await seedInventory(home, [inventoryItem(installDir, identity)])
    await writeFile(join(installDir, 'SKILL.md'), '# demo\r\necho ok\r\n')

    const json = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(json.exitCode).toBe(1)
    expect(JSON.parse(json.stdout).items[0]).toMatchObject({
      status: 'drifted',
      files: [{ path: 'SKILL.md', status: 'drifted' }]
    })
  })

  test('reports a missing installation and unverified baseline with nonzero exit', async () => {
    const { home } = await createTempHome()
    const missingIdentity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'gone', version: '1.0.0', agent: 'codex' }
    const unverifiedIdentity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'legacy', version: '1.0.0', agent: 'codex' }
    const missingDir = join(home, 'skills', 'codex', 'gone')
    const unverifiedDir = join(home, 'skills', 'codex', 'legacy')
    await seedInstall(missingDir, missingIdentity, { 'SKILL.md': '# gone\n' })
    await seedInstall(unverifiedDir, unverifiedIdentity, { 'SKILL.md': '# legacy\n' }, { includeBaseline: false })
    await rm(missingDir, { recursive: true, force: true })
    await seedInventory(home, [
      inventoryItem(missingDir, missingIdentity),
      inventoryItem(unverifiedDir, unverifiedIdentity)
    ])

    const json = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(json.exitCode).toBe(1)
    const report = JSON.parse(json.stdout)
    expect(report.ok).toBe(false)
    expect(report.summary).toEqual({ checked: 2, matched: 0, drifted: 0, missing: 1, unverified: 1 })
    expect(report.items).toEqual([
      expect.objectContaining({
        coordinate: '@team/gone',
        status: 'missing',
        files: []
      }),
      expect.objectContaining({
        coordinate: '@team/legacy',
        status: 'unverified',
        reason: 'installed metadata has no file baseline',
        files: []
      })
    ])
  })

  test('rejects an installation directory symlink that points outside its root', async () => {
    const { home } = await createTempHome()
    const identity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'linked', version: '1.0.0', agent: 'codex' }
    const outside = join(home, 'outside', 'linked')
    const link = join(home, 'skills', 'codex', 'linked')
    await seedInstall(outside, identity, { 'SKILL.md': '# linked\n' })
    await mkdir(join(link, '..'), { recursive: true })
    await symlink(outside, link)
    await seedInventory(home, [inventoryItem(link, identity)])

    const result = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(result.exitCode).toBe(1)
    expect(JSON.parse(result.stdout).items[0]).toMatchObject({
      status: 'unverified',
      reason: `installed target is a symbolic link: ${link}`
    })
  })

  test('rejects a tracked file replaced by a symlink outside the installation root', async () => {
    const { home } = await createTempHome()
    const identity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'linked-file', version: '1.0.0', agent: 'codex' }
    const outside = join(home, 'outside.txt')
    const installDir = join(home, 'skills', 'codex', 'linked-file')
    await writeFile(outside, '# outside\n')
    await seedInstall(installDir, identity, { 'SKILL.md': '# linked-file\n' })
    await rm(join(installDir, 'SKILL.md'))
    await symlink(outside, join(installDir, 'SKILL.md'))
    await seedInventory(home, [inventoryItem(installDir, identity)])

    const result = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(result.exitCode).toBe(1)
    expect(JSON.parse(result.stdout).items[0]).toMatchObject({
      status: 'unverified',
      reason: 'installed target is unsafe: Unsafe recovery path'
    })
  })

  test('does not trust a rewritten metadata baseline over the inventory fingerprint', async () => {
    const { home } = await createTempHome()
    const files = { 'SKILL.md': '# original\n' }
    const identity = {
      registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'tampered', version: '1.0.0', agent: 'codex',
      fingerprint: fingerprint(files)
    }
    const installDir = join(home, 'skills', 'codex', 'tampered')
    await seedInstall(installDir, identity, files)
    await writeFile(join(installDir, 'SKILL.md'), '# tampered\n')
    await writeFile(join(installDir, '.skillhub', 'metadata.json'), JSON.stringify({
      schemaVersion: 1, ...identity, files: { 'SKILL.md': sha256('# tampered\n') }, installedAt: INSTALLED_AT
    }))
    await seedInventory(home, [inventoryItem(installDir, identity)])

    const result = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(result.exitCode).toBe(1)
    expect(JSON.parse(result.stdout).items[0]).toMatchObject({ status: 'unverified' })
  })

  test('supports agent, directory and registry filters', async () => {
    const { home } = await createTempHome()
    const codexIdentity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'codex-skill', version: '1.0.0', agent: 'codex' }
    const claudeIdentity = { registry: FAKE_REGISTRY_A, namespace: 'team', slug: 'claude-skill', version: '1.0.0', agent: 'claude-code' }
    const otherRegistryIdentity = { registry: FAKE_REGISTRY_B, namespace: 'team', slug: 'other-skill', version: '1.0.0', agent: 'codex' }
    const codexDir = join(home, 'skills', 'codex', 'codex-skill')
    const claudeDir = join(home, 'skills', 'claude', 'claude-skill')
    const otherDir = join(home, 'skills', 'codex', 'other-skill')
    await seedInstall(codexDir, codexIdentity, { 'SKILL.md': '# codex\n' })
    await seedInstall(claudeDir, claudeIdentity, { 'SKILL.md': '# claude\n' })
    await seedInstall(otherDir, otherRegistryIdentity, { 'SKILL.md': '# other\n' })
    await seedInventory(home, [
      inventoryItem(codexDir, codexIdentity),
      inventoryItem(claudeDir, claudeIdentity),
      inventoryItem(otherDir, otherRegistryIdentity)
    ])

    const byAgent = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--agent', 'codex', '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(byAgent.exitCode).toBe(0)
    expect(JSON.parse(byAgent.stdout).items.map((item: { coordinate: string }) => item.coordinate)).toEqual(['@team/codex-skill'])

    const byDir = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--dir', join(home, 'skills', 'claude'), '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(byDir.exitCode).toBe(0)
    expect(JSON.parse(byDir.stdout).items.map((item: { coordinate: string }) => item.coordinate)).toEqual(['@team/claude-skill'])
  })

  test('handles empty inventories and help', async () => {
    const { home } = await createTempHome()
    const json = await runCli(['verify', '--registry', FAKE_REGISTRY_A, '--json'], {
      HOME: home,
      USERPROFILE: home
    })
    expect(json.exitCode).toBe(0)
    expect(JSON.parse(json.stdout)).toEqual({
      ok: true,
      registry: FAKE_REGISTRY_A,
      summary: { checked: 0, matched: 0, drifted: 0, missing: 0, unverified: 0 },
      items: []
    })

    const human = await runCli(['verify', '--registry', FAKE_REGISTRY_A], {
      HOME: home,
      USERPROFILE: home
    })
    expect(human.exitCode).toBe(0)
    expect(human.stdout).toBe('No skills installed.')

    const help = await runCli(['help', 'verify'])
    expect(help.exitCode).toBe(0)
    expect(help.stdout).toContain('Usage: skillhub verify [--agent <profile>]')
    expect(help.stdout).toContain('skillhub verify --json')
  })
})
