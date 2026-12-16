import { describe, expect, it, vi } from 'vitest'
import { isRedirect } from '@tanstack/react-router'
import { getCurrentUser } from '@/api/client'

// The router module captures window.location.search at module load time.
// We test the exported ORIGINAL_URL_SEARCH constant and the buildReturnTo
// helper (tested indirectly via the route tree structure).

vi.mock('./layout', () => ({
  Layout: () => null,
}))

vi.mock('@/api/client', () => ({
  getCurrentUser: vi.fn().mockResolvedValue(null),
}))

vi.mock('@/shared/components/role-guard', () => ({
  RoleGuard: ({ children }: { children: unknown }) => children,
}))

vi.mock('@/shared/lib/search-query', () => ({
  normalizeSearchQuery: (q: string) => q.trim(),
}))

import { ORIGINAL_URL_SEARCH, router } from './router'

describe('ORIGINAL_URL_SEARCH', () => {
  it('is a string (captured from window.location.search at load time)', () => {
    expect(typeof ORIGINAL_URL_SEARCH).toBe('string')
  })
})

describe('router', () => {
  it('exports a TanStack Router instance with a route tree', () => {
    expect(router).toBeDefined()
    expect(router.routeTree).toBeDefined()
  })

  it('has a routeTree structure', () => {
    // The router instance exists and has the expected structure
    // In test environment, flatRoutes may not be populated until router is used
    expect(router.routeTree).toBeDefined()
  })

  it('registers the skill version compare route', () => {
    const children = (router.routeTree.children ?? []) as Array<{ fullPath?: string; path?: string }>
    const childPaths = children.map((route) => route.fullPath ?? route.path)
    expect(childPaths).toContain('/space/$namespace/$slug/compare')
  })

  it('registers the device authorization route', () => {
    const children = (router.routeTree.children ?? []) as Array<{ fullPath?: string; path?: string }>
    const childPaths = children.map((route) => route.fullPath ?? route.path)
    expect(childPaths).toContain('/device')
  })

  it('only accepts the generic unavailable error on the login route', () => {
    const children = (router.routeTree.children ?? []) as Array<{
      fullPath?: string
      options?: { validateSearch?: (search: Record<string, unknown>) => { enterpriseError?: string, enterpriseRequestId?: string } }
    }>
    const validate = children.find((route) => route.fullPath === '/login')?.options?.validateSearch
    expect(validate).toBeDefined()
    expect(validate?.({ enterpriseError: 'unavailable' }).enterpriseError).toBe('unavailable')
    expect(validate?.({ enterpriseError: 'private details' }).enterpriseError).toBeUndefined()
    expect(validate?.({ enterpriseRequestId: 'abc-123' }).enterpriseRequestId).toBe('abc-123')
    expect(validate?.({ enterpriseRequestId: '../private' }).enterpriseRequestId).toBeUndefined()
  })

  it.each(['acme', 'true', 'null', '0002', '99999999999999999999'])('preserves the public short name %s exactly', (slug) => {
    const search = router.options.parseSearch(`?organization=${slug}&page=2`)
    expect(search).toMatchObject({ organization: slug, page: 2 })
    expect(router.options.stringifySearch(search)).toBe(`?organization=${slug}&page=2`)
  })

  it('opens the organization login page for a signed-in user without changing the ordinary login guard', async () => {
    vi.mocked(getCurrentUser).mockResolvedValueOnce({ userId: 'employee', displayName: 'Employee', platformRoles: [] })
    const beforeLoad = router.routesById['/login'].options.beforeLoad
    if (!beforeLoad) throw new Error('Expected a login route guard')
    const context = { search: { organization: 'acme', returnTo: '/skills' } } as Parameters<typeof beforeLoad>[0]
    expect(await beforeLoad(context)).toBeUndefined()
    expect(await beforeLoad({ ...context, search: { reason: 'enterpriseDiscovery' } })).toBeUndefined()
    await expect(beforeLoad({ ...context, search: { returnTo: '/skills' } })).rejects.toSatisfy((error: unknown) => (
      isRedirect(error) && error.options.to === '/skills'
    ))
  })

  it('only accepts a valid opaque attempt selector on the organization confirmation route', () => {
    const route = router.routesById['/login/organization-confirmation']
    const validate = route.options.validateSearch
    if (typeof validate !== 'function') throw new Error('Expected a search validator')
    const opaqueSuffix = '0'.repeat(43)
    const oidcLogin = `a${opaqueSuffix}`
    const oidcLink = `b${opaqueSuffix}`
    const casLogin = `c${opaqueSuffix}`
    const casLink = `l${opaqueSuffix}`
    const saml = `saml_${opaqueSuffix}`

    expect(validate({ attempt: oidcLogin, accountName: 'forged' })).toEqual({ attempt: oidcLogin })
    expect(validate({ attempt: oidcLink, linking: false })).toEqual({ attempt: oidcLink })
    expect(validate({ attempt: casLogin, accountName: 'forged' })).toEqual({ attempt: casLogin })
    expect(validate({ attempt: casLink, linking: false })).toEqual({ attempt: casLink })
    expect(validate({ attempt: saml, purpose: 'TRIAL' })).toEqual({ attempt: saml })
    expect(validate({ attempt: `${saml}x` })).toEqual({ attempt: undefined })
    expect(validate({ attempt: `d${opaqueSuffix}`, accountName: 'forged' })).toEqual({ attempt: `d${opaqueSuffix}` })
    expect(validate({ attempt: `d${opaqueSuffix}x` })).toEqual({ attempt: undefined })
    expect(validate({ attempt: `x${opaqueSuffix}` })).toEqual({ attempt: undefined })
    expect(validate({ attempt: casLink + '0' })).toEqual({ attempt: undefined })
    expect(validate({ attempt: casLink + '\n' })).toEqual({ attempt: undefined })
    expect(validate({ attempt: '../other' })).toEqual({ attempt: undefined })
    expect(validate({ attempt: [oidcLogin, casLink] })).toEqual({ attempt: undefined })
  })

  it('only accepts known OIDC and CAS link result notices on My organizations', () => {
    const validate = router.routesById['/dashboard/organizations'].options.validateSearch
    if (typeof validate !== 'function') throw new Error('Expected a search validator')

    expect(validate({ oidcLink: 'linked' })).toEqual({ oidcLink: 'linked' })
    expect(validate({ oidcLink: 'restart' })).toEqual({ oidcLink: 'restart' })
    expect(validate({ oidcLink: 'unavailable' })).toEqual({ oidcLink: 'unavailable' })
    expect(validate({ oidcLink: ['linked'], error: 'internal details' })).toEqual({ oidcLink: undefined })
    expect(validate({ casLink: 'linked' })).toEqual({ casLink: 'linked' })
    expect(validate({ casLink: 'restart' })).toEqual({ casLink: 'restart' })
    expect(validate({ samlLink: 'restart' })).toEqual({ samlLink: 'restart' })
    expect(validate({ casLink: 'unavailable' })).toEqual({ casLink: 'unavailable' })
    expect(validate({ oidcLink: 'linked', casLink: 'internal details' })).toEqual({ oidcLink: 'linked' })
    expect(validate({ dingtalkLink: 'linked' })).toEqual({ dingtalkLink: 'linked' })
    expect(validate({ dingtalkLink: 'restart' })).toEqual({ dingtalkLink: 'restart' })
    expect(validate({ dingtalkLink: 'unavailable' })).toEqual({ dingtalkLink: 'unavailable' })
    expect(validate({ dingtalkLink: 'internal details' })).toEqual({ dingtalkLink: undefined })
    expect(validate({ dingtalkTrial: 'passed' })).toEqual({ dingtalkTrial: 'passed' })
    expect(validate({ dingtalkTrial: 'unavailable' })).toEqual({ dingtalkTrial: 'unavailable' })
    expect(validate({ dingtalkTrial: 'failed' })).toEqual({ dingtalkTrial: undefined })
  })

  it.each([
    { section: 'login', view: 'login' },
    { section: 'directory', view: 'directory' },
    { section: 'runs', view: 'feishu-history' },
  ])('preserves legacy organization links to $section', ({ section, view }) => {
    const validateSearch = router.routesById['/dashboard/organizations/$organizationId'].options.validateSearch
    if (typeof validateSearch !== 'function') throw new Error('Organization route search validator is missing')
    expect(validateSearch({ section })).toEqual({ section: 'identity', view })
  })

  it('restores only the selected SAML connection on returning to the login management view', () => {
    const validate = router.routesById['/dashboard/organizations/$organizationId'].options.validateSearch
    if (typeof validate !== 'function') throw new Error('Missing route validator')
    const search = { section: 'identity', view: 'login', samlConnection: 'org-saml', samlPage: 3, samlTrial: 'passed' }
    expect(validate(search)).toEqual(search)
    expect(validate({ ...search, samlPage: 0, samlTrial: 'failed' })).toEqual({ ...search, samlPage: 0, samlTrial: 'failed' })
    expect(validate({ ...search, samlConnection: '../invalid' })).toEqual({ section: 'identity', view: 'login' })
    expect(validate({ ...search, view: 'domains' })).toEqual({ section: 'identity', view: 'domains' })
  })

  it.each(['first-login', 'entitlements', 'domains'])('preserves a structured %s focus target on the identity section', (view) => {
    const validateSearch = router.routesById['/dashboard/organizations/$organizationId'].options.validateSearch
    if (typeof validateSearch !== 'function') throw new Error('Organization route search validator is missing')
    expect(validateSearch({ section: 'identity', view })).toEqual({ section: 'identity', view })
    expect(validateSearch({ section: 'members', view })).toEqual({ section: 'members' })
  })

  it('keeps employee and mapping targets scoped to their intended section', () => {
    const validateSearch = router.routesById['/dashboard/organizations/$organizationId'].options.validateSearch
    if (typeof validateSearch !== 'function') throw new Error('Organization route search validator is missing')
    const employee = { membershipId: 'member-a', fromMembers: true, memberPage: 2, fromList: true, q: 'Alice', page: 3 }
    expect(validateSearch({ section: 'employees', ...employee })).toEqual({ section: 'employees', ...employee })
    expect(validateSearch({ section: 'identity', view: 'entitlements', mappingId: 'map-a', runId: 'run-a', ...employee }))
      .toEqual({ section: 'identity', view: 'entitlements', mappingId: 'map-a', runId: 'run-a', ...employee })
    expect(validateSearch({ section: 'identity', view: 'first-login', ...employee })).toEqual({ section: 'identity', view: 'first-login' })
    expect(validateSearch({ section: 'employees', membershipId: '../elsewhere', mappingId: 'map-a', runId: 'run-a', page: -1 }))
      .toEqual({ section: 'employees' })
  })

  it('returns unauthenticated invitation visitors to /join even with a query and deployment base path', async () => {
    const children = (router.routeTree.children ?? []) as Array<{
      fullPath?: string
      options?: { beforeLoad?: (context: { location: { pathname: string; searchStr: string; hash: string } }) => Promise<unknown> }
    }>
    const join = children.find((route) => route.fullPath === '/join')
    expect(join?.options?.beforeLoad).toBeDefined()

    await expect(join!.options!.beforeLoad!({
      location: { pathname: '/skillhub/join', searchStr: '?x=1', hash: '#invitation-token' },
    })).rejects.toSatisfy((error: unknown) => {
      expect(isRedirect(error)).toBe(true)
      if (!isRedirect(error)) return false
      expect(error.options.to).toBe('/login')
      expect(error.options.search).toEqual({ returnTo: '/join' })
      return true
    })
  })
})
