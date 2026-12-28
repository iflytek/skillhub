import { afterEach, describe, expect, test } from 'bun:test';
import { randomUUID } from 'node:crypto';
import { mkdir, mkdtemp, readFile, realpath, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { SkillHubService } from '../src/host/index.js';
import { ConfirmationPlans } from '../src/host/upgrade-plans.js';
import { LocalRuntime } from '../src/host/local-runtime.js';
import type { NativeRuntime } from '../src/host/generated/native-contract.js';

interface CoreRecord { operationId: string; ownerId: string; operation: { status: { phase: string; files: string; recovery: string } } }
interface CoreStore {
  hostInstanceId: string;
  accept(request: Record<string, unknown>, validate: () => Promise<Record<string, unknown>>): Promise<{ operationId: string; ownerId: string }>;
  get(operationId: string, ownerId: string): Promise<CoreRecord | undefined>;
}
interface LocalCore {
  OperationStore: { open(root: string): Promise<CoreStore> };
  operationRequestDigest(value: unknown): string;
  openNativeRuntime(options: { stateDirectory: string; inventoryHome: string }): Promise<NativeRuntime>;
}
async function loadLocalCore(): Promise<LocalCore> {
  return await import(new URL('../lib/local-core.js', import.meta.url).href) as LocalCore;
}

const previousDshHome = process.env.DSH_HOME;
const cleanup: string[] = [];
afterEach(async () => {
  if (previousDshHome === undefined) delete process.env.DSH_HOME;
  else process.env.DSH_HOME = previousDshHome;
  await Promise.all(cleanup.splice(0).map(path => rm(path, { recursive: true, force: true })));
});

function hostEnvironment(cwd = '/project') {
  const fs = {
    sandboxMode: 'danger-full-access', resolve: async (path: string) => path,
    processPath: (path: string) => path, processPathFromHostPath: (path: string) => path,
  };
  const agent = {
    session: { id: 'owner', header: { cwd } },
    ctx: {
      get: (name: string) => name === 'fs' ? fs
        : name === 'sandboxPolicy' ? { resolve: () => ({ mode: 'danger-full-access', workspaceRoot: cwd }) } : undefined,
    },
  };
  return { agent, fs, cwd };
}

function installService(slug: string, root = '/dsh/skills') {
  const { agent } = hostEnvironment();
  const hostInstanceId = randomUUID();
  const accepted: unknown[] = [];
  const request = {
    detailToken: 'detail', targetToken: 'target', requestKey: randomUUID(),
    hostInstanceId, mode: 'new' as const, initiatedFrom: 'plaza' as const,
  };
  const invocation = { request: { args: { agentId: 'owner', input: request } } };
  const service = Object.assign(Object.create(SkillHubService.prototype), {
    lifetime: new AbortController(),
    ctx: {
      invocation,
      get: (name: string) => name === 'agents' ? { get: (id: string) => id === 'owner' ? agent : undefined } : undefined,
    },
    getContext: () => ({ registryUrl: 'https://registry.example', sourceRevision: 'source' }),
    resolveInstallationTarget: async () => ({
      target: { root, dshHome: '/dsh', scope: 'user' },
      snapshot: { namespace: 'team', slug, version: '1.0.0', versionId: 1, fingerprint: 'sha256:fixture' },
    }),
    localRuntime: {
      getStatus: () => ({ state: 'ready', hostInstanceId, pendingOperations: 0 }),
      submitInstall: async (_request: unknown, prepare: () => Promise<unknown>) => { accepted.push(await prepare()); return null; },
    },
  });
  return { service, request, accepted };
}

describe('DSH native install acceptance', () => {
  test.each(['中文技能', 'MySkill', 'a_b', 'a.b', 'a.', 'a ', 'con.', 'con ', 'con.txt', 'com1.', 'com¹.', '../escape'])(
    'rejects unsupported slug %p before any operation is accepted', async slug => {
      const { service, request, accepted } = installService(slug);
      await expect(service.startInstall(request, new AbortController().signal))
        .rejects.toThrow(/ASCII kebab-case[\s\S]*metadata\.display-name/);
      expect(accepted).toEqual([]);
    }
  );

  test.skipIf(process.platform === 'win32')('keeps Linux con accepted and resolves it inside the target root', async () => {
    const targetRoot = resolve(tmpdir(), 'skillhub-root');
    const { service, request, accepted } = installService('con', targetRoot);
    expect(await service.startInstall(request, new AbortController().signal)).toBeNull();
    expect(accepted).toEqual([expect.objectContaining({
      acceptance: expect.objectContaining({ slug: 'con', targetPaths: [join(targetRoot, 'con')] }),
      execution: expect.objectContaining({ slug: 'con', root: targetRoot }),
    })]);
  });

  test('accepts DSH local import names of 1, 65 and 128 characters', async () => {
    const base = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-dsh-import-boundary-')));
    cleanup.push(base);
    const dshHome = join(base, 'dsh');
    const cwd = join(base, 'project');
    await mkdir(dshHome, { recursive: true });
    await mkdir(join(cwd, '.git'), { recursive: true });
    process.env.DSH_HOME = dshHome;
    const { agent, fs } = hostEnvironment(cwd);
    const scope = { sessionId: 'owner', cwd, sourceRevision: 'source' };
    const accepted: unknown[] = [];
    const packageImports = new ConfirmationPlans<{ archive: Uint8Array; name: string; fingerprint: string; hostInstanceId: string }>();
    const service = Object.assign(Object.create(SkillHubService.prototype), {
      packageImports,
      packageContext: () => ({
        agent, fs, scope, hostInstanceId: 'host', valid: () => {},
        runtime: { submitPackageImport: async (_request: unknown, prepare: () => Promise<unknown>) => { accepted.push(await prepare()); return null; } },
      }),
    });
    for (const name of ['a', 'a'.repeat(65), 'a'.repeat(128)]) {
      const plan = packageImports.issue(scope, { archive: new Uint8Array([1]), name, fingerprint: 'sha256:fixture', hostInstanceId: 'host' });
      expect(await service.confirmPackageImport('source', plan.planId, 'user', randomUUID(), new AbortController().signal)).toBeNull();
      expect(accepted).toEqual([expect.objectContaining({
        acceptance: expect.objectContaining({ namespace: 'local', slug: name, version: 'local', targetPaths: [join(dshHome, 'skills', name)] }),
        execution: expect.objectContaining({ namespace: 'local', slug: name, version: 'local', registry: 'local:import' }),
      })]);
      accepted.length = 0;
    }
  });

  test.each(['../escape', 'nested/name', '中文技能', 'MySkill', 'a.', 'con.'])('confirmPackageImport rejects %p before target resolution or accept', async name => {
    const scope = { sessionId: 'owner', cwd: '/project', sourceRevision: 'source' };
    const accepted: unknown[] = [];
    let resolvedTarget = false;
    const packageImports = new ConfirmationPlans<{ archive: Uint8Array; name: string; fingerprint: string; hostInstanceId: string }>();
    const service = Object.assign(Object.create(SkillHubService.prototype), {
      packageImports,
      packageContext: () => ({
        agent: hostEnvironment().agent, fs: {}, scope, hostInstanceId: 'host', valid: () => {},
        runtime: { submitPackageImport: async (_request: unknown, prepare: () => Promise<unknown>) => { accepted.push(await prepare()); return null; } },
      }),
      resolveDshInstallTarget: () => { resolvedTarget = true; throw new Error('target resolution must not run'); },
    });
    const plan = packageImports.issue(scope, { archive: new Uint8Array([1]), name, fingerprint: 'sha256:fixture', hostInstanceId: 'host' });
    await expect(service.confirmPackageImport('source', plan.planId, 'user', randomUUID(), new AbortController().signal))
      .rejects.toThrow(/ASCII kebab-case/);
    expect(accepted).toEqual([]);
    expect(resolvedTarget).toBe(false);
  });
});

describe('DSH legacy installation recovery', () => {
  test('a pre-F1 accepted Unicode operation settles as restored without writing files', async () => {
    const base = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-dsh-legacy-recovery-')));
    cleanup.push(base);
    const dshHome = join(base, 'dsh');
    const cwd = join(base, 'project');
    await mkdir(dshHome, { recursive: true });
    await mkdir(join(cwd, '.git'), { recursive: true });
    process.env.DSH_HOME = dshHome;
    const root = join(dshHome, 'skills');
    const stateDirectory = join(dshHome, 'skillhub', 'operations');
    const core = await loadLocalCore();
    const operations = await core.OperationStore.open(stateDirectory);
    const slug = '中文技能';
    const accepted = await operations.accept({
      hostInstanceId: operations.hostInstanceId, ownerId: 'owner', requestKey: randomUUID(),
      requestDigest: core.operationRequestDigest({ version: '1' }), mode: 'new',
    }, async () => ({
      kind: 'install', namespace: 'team', slug, version: '1', targetLabel: '当前用户', targetPaths: [join(root, slug)],
      context: { sourceIdentity: 'https://registry.example', sourceLabel: 'Registry', sourceRevision: 'source', hostLabel: 'Host', initiatedFrom: 'plaza' },
    }));
    const runtime = new LocalRuntime(() => core.openNativeRuntime({ stateDirectory, inventoryHome: join(base, 'os-home') }), () => {});
    try {
      await runtime.start();
      expect(runtime.getStatus().pendingOperations).toBe(1);
      const { agent } = hostEnvironment(cwd);
      const context = {
        ctx: { get: (name: string) => name === 'agents' ? { get: (id: string) => id === 'owner' ? agent : undefined } : undefined },
        localRuntime: runtime,
      };
      const result = await Reflect.apply(SkillHubService.prototype.recoverInstallationOperation, context, ['owner', accepted.operationId]);
      expect(result).toMatchObject({ outcome: 'restored', reason: 'installation-not-started' });
      expect(runtime.getStatus().pendingOperations).toBe(0);
      expect((await operations.get(accepted.operationId, 'owner'))!.operation.status)
        .toMatchObject({ phase: 'failed', files: 'failed', recovery: 'not-needed' });
      await expect(readFile(join(root, slug, 'SKILL.md'))).rejects.toMatchObject({ code: 'ENOENT' });
    } finally {
      await runtime.dispose();
    }
  });
});
