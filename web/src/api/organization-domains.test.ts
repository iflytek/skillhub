// @vitest-environment jsdom
import { afterEach, expect, it, vi } from 'vitest'
import { organizationDomainApi } from './organization-domains'

afterEach(() => {
  document.cookie = 'XSRF-TOKEN=; Max-Age=0; Path=/'
  vi.unstubAllGlobals()
})

it('checks DNS by claim id without submitting proof, and versions an explicit replacement', async () => {
  document.cookie = 'XSRF-TOKEN=domain-test; Path=/'
  const requests: { url: URL; init?: RequestInit }[] = []
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    requests.push({ url: new URL(String(input), 'https://skillhub.example'), init })
    return Response.json({ code: 0, msg: 'ok', data: {} })
  }))
  await organizationDomainApi.verify('org-a', 'test-claim')
  await organizationDomainApi.reissue('org-a', 'test-claim', 4)
  expect(requests.map(({ url, init }) => [url.pathname, url.search, init?.method, init?.body])).toEqual([
    ['/api/v1/organizations/org-a/domains/test-claim/verify', '', 'POST', undefined],
    ['/api/v1/organizations/org-a/domains/test-claim/reissue', '', 'POST', '{"version":4}'],
  ])
  for (const { init } of requests) {
    expect(new Headers(init?.headers).get('X-XSRF-TOKEN')).toBe('domain-test')
    expect(init?.cache).toBe('no-store')
  }
})
