import { expect, test } from 'bun:test';
import { randomUUID } from 'node:crypto';
import type { ToolDefinition, ToolRunContext } from '@deepseek-ai/dsh-tools';
import { registerDiscoveryTool } from '../src/host/search-tool.ts';
import { parseSearchResult } from '../src/host/search-result.ts';

test('discovery preserves the full task and rejects host-owned arguments', async () => {
  let tool: ToolDefinition | undefined;
  const calls: [string, string | undefined][] = [];
  const nextCursor = '20.' + 'a'.repeat(64);
  registerDiscoveryTool({ get: () => undefined, register: def => { tool = def; return () => {}; } }, async (task, _context, _signal, cursor) => {
    calls.push([task, cursor]);
    return { schemaVersion: 1, kind: 'skillhub-discovery', query: task, sourceLabel: 'https://registry.test',
      sourceRevision: randomUUID(), createdAt: new Date().toISOString(), total: 0, returned: 0, limit: 8, items: [], nextCursor: cursor ? undefined : nextCursor };
  });
  const exec = { agent: { session: { id: 'session', header: { cwd: '/project' } } }, callId: 'call', signal: new AbortController().signal } as ToolRunContext;
  const task = '把开会时说好的事列成待办';
  for (const invalid of [{ task, token: 'fixture' }, { task, cwd: '/other' }, { task: '   ' }, { task, cursor: ' ' }]) {
    await expect(tool!.execute(invalid, exec)).rejects.toThrow();
  }
  const result = await tool!.execute({ task }, exec);
  expect(parseSearchResult(result)?.nextCursor).toBe(nextCursor);
  const continued = await tool!.execute({ task, cursor: nextCursor }, exec);
  expect(calls).toEqual([[task, undefined], [task, nextCursor]]);
  expect(parseSearchResult(continued)?.nextCursor).toBeUndefined();
});
