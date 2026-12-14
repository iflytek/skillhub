import { expect, test } from 'bun:test'
import { runCli } from '../helpers/run-cli'

test('discover submits the original task and filters with the registry token and keeps response order', async () => {
  const items = ['team', 'global'].map((namespace, index) => ({ namespace, slug: 'notes', latestVersion: `${index + 1}.0.0`, rank: index + 1, summary: '摘要', fitReason: '匹配', displayName: 'Notes', source: 'platform', matchType: 'exact' }))
  const requests: unknown[] = []
  const server = Bun.serve({ port: 0, async fetch(req) {
    const url = new URL(req.url)
    if (url.pathname === '/.well-known/clawhub.json') {
      return Response.json({ apiBase: '/api/v1', capabilities: ['skill-discovery-v1'] })
    }
    requests.push([url.pathname, req.method, req.headers.get('authorization'), await req.json()])
    return Response.json({ code: 0, data: { items } })
  } })
  try {
    const args = ['discover', '整理会议纪要', '--source', 'all', '--locale', 'zh', '--limit', '2', '--registry', server.url.origin]
    const output = await runCli([...args, '--json'], { SKILLHUB_TOKEN: 'fixture-token' })
    expect(output.exitCode).toBe(0)
    expect(JSON.parse(output.stdout)).toEqual({ ok: true, items })
    expect(requests).toEqual([['/api/v1/skills/discover', 'POST', 'Bearer fixture-token', { task: '整理会议纪要', source: 'all', locale: 'zh', limit: 2 }]])
    const text = await runCli(args, { SKILLHUB_TOKEN: 'fixture-token' })
    expect(text.stdout.trim()).toBe('1. team/notes@1.0.0  摘要\n   匹配\n2. global/notes@2.0.0  摘要\n   匹配')
  } finally { server.stop() }
})

test('discover continues after an empty page without changing the task or window', async () => {
  const nextCursor = '20.' + 'a'.repeat(64)
  const requests: unknown[] = []
  const server = Bun.serve({ port: 0, async fetch(req) {
    const url = new URL(req.url)
    if (url.pathname === '/.well-known/clawhub.json') {
      return Response.json({ apiBase: '/api/v1', capabilities: ['skill-discovery-v1'] })
    }
    const body = await req.json() as { cursor?: string }
    requests.push(body)
    const items = body.cursor ? [{ namespace: 'team', slug: 'actions', latestVersion: '1.0.2', rank: 1, fitReason: 'Extracts actions' }] : []
    return Response.json({ code: 0, data: { items, nextCursor: body.cursor ? undefined : nextCursor } })
  } })
  try {
    const args = ['discover', 'Extract actions', '--top-k', '200', '--registry', server.url.origin]
    const first = await runCli([...args, '--json'])
    expect(first.exitCode).toBe(0)
    expect(JSON.parse(first.stdout)).toEqual({ ok: true, items: [], nextCursor })
    const continued = await runCli([...args, '--cursor', nextCursor])
    expect(continued.exitCode).toBe(0)
    expect(continued.stdout).toContain('team/actions@1.0.2')
    expect(requests).toEqual([{ task: 'Extract actions', limit: 8, topK: 200 }, { task: 'Extract actions', limit: 8, topK: 200, cursor: nextCursor }])
  } finally { server.stop() }
})
