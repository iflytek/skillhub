import { describe, expect, it, vi } from 'vitest'
import { QueryClient } from '@tanstack/react-query'
import { ApiError, handleApiError } from '@/shared/lib/api-error'

vi.mock(import('@tanstack/react-query'), async (importOriginal) => ({
  ...await importOriginal(),
  QueryClient: vi.fn().mockImplementation(function () {
    return {}
  }),
}))

vi.mock('@tanstack/react-router', () => ({
  RouterProvider: () => null,
}))

vi.mock('@/shared/components/toaster', () => ({
  Toaster: () => null,
}))

vi.mock(import('@/shared/lib/api-error'), async (importOriginal) => ({
  ...await importOriginal(),
  handleApiError: vi.fn(),
}))

vi.mock('./router', () => ({
  router: {},
}))

import { App } from './providers'

describe('App', () => {
  it('exports a named App component function', () => {
    expect(typeof App).toBe('function')
    expect(App.name).toBe('App')
  })

  it('keeps locally managed 401 responses out of global navigation and forwards other failures', async () => {
    const { QueryClient: RealQueryClient } = await vi.importActual<typeof import('@tanstack/react-query')>('@tanstack/react-query')
    const queryCache = vi.mocked(QueryClient).mock.calls[0]?.[0]?.queryCache
    expect(queryCache).toBeDefined()
    const client = new RealQueryClient({ queryCache })
    const unauthorized = new ApiError('Unauthorized', 401)
    const unavailable = new ApiError('Unavailable', 503)

    await expect(client.fetchQuery({
      queryKey: ['skill', 'local-401'], queryFn: () => Promise.reject(unauthorized), meta: { handleUnauthorizedLocally: true },
    })).rejects.toBe(unauthorized)
    expect(handleApiError).not.toHaveBeenCalled()

    await expect(client.fetchQuery({
      queryKey: ['skill', 'local-503'], queryFn: () => Promise.reject(unavailable), meta: { handleUnauthorizedLocally: true },
    })).rejects.toBe(unavailable)
    await expect(client.fetchQuery({
      queryKey: ['other', '401'], queryFn: () => Promise.reject(unauthorized),
    })).rejects.toBe(unauthorized)
    expect(vi.mocked(handleApiError).mock.calls).toEqual([[unavailable], [unauthorized]])
    client.clear()
  })
})
