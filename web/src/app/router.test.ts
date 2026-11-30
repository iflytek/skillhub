import { describe, expect, it, vi } from 'vitest'
import { isRedirect } from '@tanstack/react-router'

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
      options?: { validateSearch?: (search: Record<string, unknown>) => { enterpriseError?: string } }
    }>
    const validate = children.find((route) => route.fullPath === '/login')?.options?.validateSearch
    expect(validate).toBeDefined()
    expect(validate?.({ enterpriseError: 'unavailable' }).enterpriseError).toBe('unavailable')
    expect(validate?.({ enterpriseError: 'private details' }).enterpriseError).toBeUndefined()
  })

  it('only accepts a valid opaque attempt selector on the organization confirmation route', () => {
    const route = router.routesById['/login/organization-confirmation']
    const validate = route.options.validateSearch
    if (typeof validate !== 'function') throw new Error('Expected a search validator')
    const attempt = `a${'0'.repeat(43)}`

    expect(validate({ attempt, accountName: 'forged' })).toEqual({ attempt })
    expect(validate({ attempt: '../other' })).toEqual({ attempt: undefined })
    expect(validate({ attempt: ['a', 'b'] })).toEqual({ attempt: undefined })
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
