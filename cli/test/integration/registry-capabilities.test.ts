import { mkdtemp, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { afterEach, describe, expect, test } from 'bun:test'
import { zipSync, strToU8 } from 'fflate'
import { createTempHome } from '../helpers/temp-env'
import { startFakeRegistry } from '../helpers/fake-registry'
import { runCli } from '../helpers/run-cli'

const EXIT_VALIDATION = 6

function makeSkillZip(): Uint8Array {
  return zipSync({ 'SKILL.md': strToU8('# test skill') })
}

async function makeSkillDir(): Promise<string> {
  const dir = await mkdtemp(join(tmpdir(), 'skillhub-capability-publish-'))
  await writeFile(join(dir, 'SKILL.md'), '# Demo')
  return dir
}

async function login(home: string, registryUrl: string): Promise<void> {
  const result = await runCli(['login', '--registry', registryUrl, '--token', 'sk_ok'], {
    HOME: home,
    USERPROFILE: home
  })
  if (result.exitCode !== 0) throw new Error(`login failed: ${result.stderr}`)
}

let registry: Awaited<ReturnType<typeof startFakeRegistry>> | undefined
afterEach(() => {
  registry?.stop()
  registry = undefined
})

describe('registry capability gates', () => {
  test('discover refuses a registry without task discovery', async () => {
    const env = await createTempHome()
    registry = await startFakeRegistry({ capabilities: ['skill-suite-v1'] })

    const result = await runCli(['discover', 'find a skill', '--registry', registry.url], {
      HOME: env.home,
      USERPROFILE: env.home
    })

    expect(result.exitCode).toBe(EXIT_VALIDATION)
    expect(result.stderr).toContain('registry does not support task discovery')
    expect(registry.received.discover).toBe(0)
  })

  test('discover runs when the capability is advertised', async () => {
    const env = await createTempHome()
    registry = await startFakeRegistry({
      discoveryItems: [{
        namespace: 'global',
        slug: 'pdf-parser',
        latestVersion: '1.0.0',
        summary: 'Parse PDFs',
        displayName: 'PDF parser',
        source: 'platform',
        rank: 1,
        matchType: 'semantic',
        fitReason: 'Matches the task'
      }]
    })

    const result = await runCli(['discover', 'find a skill', '--registry', registry.url], {
      HOME: env.home,
      USERPROFILE: env.home
    })

    expect(result.exitCode).toBe(0)
    expect(result.stdout).toContain('1. global/pdf-parser@1.0.0')
    expect(registry.received.discover).toBe(1)
  })

  test('install --skill-id is refused without exact addressing', async () => {
    const env = await createTempHome()
    registry = await startFakeRegistry({
      capabilities: ['skill-suite-v1'],
      skills: [{ namespace: 'global', slug: 'pdf-parser', version: '1.0.0', versionId: 1, zipBytes: makeSkillZip() }]
    })

    const result = await runCli([
      'install', 'pdf-parser', '--skill-id', '202', '--dir', join(env.cwd, 'skills'), '--registry', registry.url
    ], { HOME: env.home, USERPROFILE: env.home })

    expect(result.exitCode).toBe(EXIT_VALIDATION)
    expect(result.stderr).toContain('registry does not support exact skill selection')
    expect(registry.received.resolve).toBeNull()
  })

  test('install forwards a 64-bit skill ID exactly', async () => {
    const env = await createTempHome()
    registry = await startFakeRegistry({
      skills: [{ namespace: 'global', slug: 'pdf-parser', version: '1.0.0', versionId: 1, zipBytes: makeSkillZip() }]
    })

    const result = await runCli([
      'install', 'pdf-parser', '--skill-id', '9007199254740993', '--dir', join(env.cwd, 'skills'),
      '--registry', registry.url
    ], { HOME: env.home, USERPROFILE: env.home })

    expect(result.exitCode).toBe(0)
    expect(registry.received.resolve?.skillId).toBe('9007199254740993')
  })

  test('publish --skill-id is refused without exact addressing', async () => {
    const env = await createTempHome()
    registry = await startFakeRegistry({ token: 'sk_ok', capabilities: ['skill-suite-v1'] })
    await login(env.home, registry.url)
    const dir = await makeSkillDir()

    const result = await runCli(['publish', dir, '--skill-id', '202', '--registry', registry.url, '--json'], {
      HOME: env.home,
      USERPROFILE: env.home
    })

    expect(result.exitCode).toBe(EXIT_VALIDATION)
    expect(result.stderr).toContain('registry does not support exact skill selection')
    expect(registry.received.publish).toBeNull()
  })

  test('publish forwards a 64-bit skill ID exactly', async () => {
    const env = await createTempHome()
    registry = await startFakeRegistry({ token: 'sk_ok' })
    await login(env.home, registry.url)
    const dir = await makeSkillDir()

    const result = await runCli([
      'publish', dir, '--skill-id', '9007199254740993', '--registry', registry.url, '--json'
    ], { HOME: env.home, USERPROFILE: env.home })

    expect(result.exitCode).toBe(0)
    expect(registry.received.publish?.skillId).toBe('9007199254740993')
  })
})

test('help documents exact skill selection for install and publish', async () => {
  for (const command of ['install', 'publish']) {
    const text = await runCli(['help', command])
    expect(text.exitCode).toBe(0)
    expect(text.stdout).toContain('--skill-id <id>')

    const json = await runCli(['help', command, '--json'])
    expect(json.exitCode).toBe(0)
    const detail = JSON.parse(json.stdout) as { usage: string; examples: string[] }
    expect(detail.usage).toContain('--skill-id <id>')
    expect(detail.examples.some(example => example.includes('--skill-id '))).toBe(true)
  }
})
