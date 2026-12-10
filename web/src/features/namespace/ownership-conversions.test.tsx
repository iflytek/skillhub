/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({ conversionProgress: vi.fn() }))
const auth = vi.hoisted(() => ({ user: { userId: 'owner' } as { userId: string } | null }))
vi.mock('@/api/client', () => ({ namespaceApi: api }))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => auth }))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, values?: Record<string, unknown>) =>
      values ? `${key} ${JSON.stringify(values)}` : key,
  }),
}))
import { OwnershipConversions } from './ownership-conversions'

const conversion = {
  conversionId: 7,
  removedUserId: 'gone-member',
  operatorId: 'owner',
  reason: null,
  status: 'PENDING',
  createdAt: '2026-12-03T05:00:00Z',
  pendingItems: 1,
  items: [
    {
      itemId: 9,
      skillId: 123,
      responsibility: 'OWNER',
      status: 'CONVERTED',
      recordedRevision: 3,
      failureReason: null,
      processedAt: '2026-12-03T05:01:00Z',
    },
    {
      itemId: 10,
      skillId: 124,
      responsibility: 'MAINTAINER',
      status: 'PENDING',
      recordedRevision: 4,
      failureReason: null,
      processedAt: null,
    },
  ],
}

function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <OwnershipConversions slug="team" />
    </QueryClientProvider>,
  )
}

afterEach(() => {
  cleanup()
  api.conversionProgress.mockReset()
  auth.user = { userId: 'owner' }
})

describe('OwnershipConversions', () => {
  it('shows how many recorded responsibilities are still restricted', async () => {
    api.conversionProgress.mockResolvedValue([conversion])
    mount()

    const summary = await screen.findByText(/members\.conversionsSummary/)
    expect(summary.textContent).toContain('"removed":"gone-member"')
    expect(summary.textContent).toContain('"pending":1')
    expect(summary.textContent).toContain('"total":2')
    expect(api.conversionProgress).toHaveBeenCalledWith('team', 20)
  })

  it('says nothing is converting rather than showing an empty list', async () => {
    api.conversionProgress.mockResolvedValue([])
    mount()

    expect(await screen.findByText('members.conversionsEmpty')).toBeTruthy()
  })

  it('does not query without a signed-in user', () => {
    auth.user = null
    mount()

    expect(api.conversionProgress).not.toHaveBeenCalled()
  })
})
