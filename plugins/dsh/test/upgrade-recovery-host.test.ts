import { expect, test } from 'bun:test';
import { randomUUID } from 'node:crypto';
import { realpath, mkdir, mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import SkillHubService from '@astron-team/skillhub-dsh';

test('upgrade recovery requires every historical target and revalidates all roots before each mutation', async () => {
  const home = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-upgrade-recovery-host-')));
  const previous = process.env.DSH_HOME;
  try {
    process.env.DSH_HOME = join(home, 'dsh');
    const cwd = join(home, 'project');
    await mkdir(join(cwd, '.git'), { recursive: true });
    const roots = [join(home, 'dsh/skills'), join(cwd, '.dsh/skills')];
    const fs = { sandboxMode: 'workspace-write', resolve: async (path: string) => path,
      processPath: (path: string) => path, processPathFromHostPath: (path: string) => path };
    let mode = 'danger-full-access';
    const agent = { session: { id: 'owner', header: { cwd } }, ctx: {
      get: (name: string) => name === 'fs' ? fs : { resolve: () => ({ mode, workspaceRoot: cwd }) },
    } };
    const operation = { operationId: randomUUID(), kind: 'upgrade', slug: 'writer',
      targetPaths: roots.map(root => join(root, 'writer')) };
    type Authorize = (paths: readonly string[]) => Promise<void>;
    let authorize: Authorize | undefined;
    const context = { ctx: { get: () => ({ get: () => agent }) }, localRuntime: {
      recoverOperation: async (_id: string, owner: string, prepare: (op: typeof operation) => Promise<Authorize>) => {
        expect(owner).toBe('owner');
        authorize = await prepare(operation);
      },
    } };
    const recover = () => Reflect.apply(SkillHubService.prototype.recoverInstallationOperation, context, ['owner', operation.operationId]);
    await recover();
    await authorize!(roots.map(root => join(root, '.writer.backup-fixture')));
    await expect(authorize!([join(home, 'foreign/writer')])).rejects.toThrow('escaped');
    mode = 'read-only';
    await expect(authorize!([join(roots[0]!, 'writer')])).rejects.toThrow();
    await expect(recover()).rejects.toThrow('target is unavailable');
    mode = 'danger-full-access';
    agent.session.header.cwd = home;
    await expect(authorize!([join(roots[0]!, 'writer')])).rejects.toThrow('session changed');
    agent.session.header.cwd = cwd;
    operation.targetPaths[1] = join(home, 'other-project/.dsh/skills/writer');
    await expect(recover()).rejects.toThrow('target is unavailable');
    operation.targetPaths[1] = operation.targetPaths[0]!;
    await expect(recover()).rejects.toThrow('Unsupported recovery target set');
  } finally {
    if (previous === undefined) delete process.env.DSH_HOME; else process.env.DSH_HOME = previous;
    await rm(home, { recursive: true, force: true });
  }
});

test('upgrade recovery accepts a Unicode slug in an approved DSH root and rejects an escaping slug', async () => {
  const home = await realpath(await mkdtemp(join(tmpdir(), 'skillhub-upgrade-recovery-unicode-')));
  const previous = process.env.DSH_HOME;
  try {
    process.env.DSH_HOME = join(home, 'dsh');
    const cwd = join(home, 'project');
    await mkdir(join(cwd, '.git'), { recursive: true });
    const root = join(home, 'dsh/skills');
    const fs = { sandboxMode: 'danger-full-access', resolve: async (path: string) => path,
      processPath: (path: string) => path, processPathFromHostPath: (path: string) => path };
    const agent = { session: { id: 'owner', header: { cwd } }, ctx: { get: (name: string) => name === 'fs' ? fs : { resolve: () => ({ mode: 'danger-full-access', workspaceRoot: cwd }) } } };
    for (const slug of ['中文技能', '../escape']) {
      const operation = { operationId: randomUUID(), kind: 'upgrade', slug, targetPaths: [join(root, slug)] };
      const context = { ctx: { get: () => ({ get: () => agent }) }, localRuntime: {
        recoverOperation: async (_id: string, _owner: string, prepare: (op: typeof operation) => Promise<(paths: readonly string[]) => Promise<void>>) => {
          const authorize = await prepare(operation);
          if (slug === '中文技能') await authorize([operation.targetPaths[0]!]);
        },
      } };
      const recover = () => Reflect.apply(SkillHubService.prototype.recoverInstallationOperation, context, ['owner', operation.operationId]);
      if (slug === '中文技能') await expect(recover()).resolves.toBeUndefined();
      else await expect(recover()).rejects.toThrow('Unsupported recovery target set');
    }
  } finally {
    if (previous === undefined) delete process.env.DSH_HOME; else process.env.DSH_HOME = previous;
    await rm(home, { recursive: true, force: true });
  }
});
