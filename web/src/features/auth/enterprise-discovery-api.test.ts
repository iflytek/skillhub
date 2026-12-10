import { afterEach, expect, it, vi } from 'vitest'

vi.mock('@/i18n/config', () => ({ default: { exists: () => false, resolvedLanguage: 'en' } }))

afterEach(() => {
  vi.unstubAllGlobals()
  vi.resetModules()
})

it('posts only the domain and destination under the configured base and reads Retry-After', async () => {
  const requests: Request[] = []
  vi.stubGlobal('window', { __SKILLHUB_RUNTIME_CONFIG__: { apiBaseUrl: 'https://portal.example/skillhub' } })
  vi.stubGlobal('fetch', async (request: Request) => {
    requests.push(request)
    return requests.length === 1 ? Response.json({ code: 0, msg: 'ok', data: { publicMethods: [], organizations: [] } })
      : Response.json({ code: 429 }, { status: 429, headers: { 'Retry-After': '45' } })
  })
  // The OpenAPI client captures both the deployment prefix and fetch when its module loads.
  vi.resetModules()
  const { authApi } = await import('@/api/client')
  const body = { emailDomain: 'example.com', returnTo: '/space/team/skill' }
  const signal = new AbortController().signal
  await expect(authApi.discoverEnterprise(body, signal)).resolves.toEqual({ publicMethods: [], organizations: [] })
  expect(requests[0].url).toBe('https://portal.example/skillhub/api/v1/auth/enterprise/discovery')
  expect(requests[0].method).toBe('POST')
  expect(requests[0].cache).toBe('no-store')
  expect(await requests[0].json()).toEqual(body)
  await expect(authApi.discoverEnterprise(body, signal)).rejects.toMatchObject({ status: 429, retryAfterSeconds: 45 })
})
