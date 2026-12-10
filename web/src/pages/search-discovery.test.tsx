// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import type { ReactNode } from 'react'
import { afterEach, expect, it, vi } from 'vitest'
import { TaskDiscovery } from '@/features/search/task-discovery'
import { discoverSkills } from '@/api/client'
import { ApiError } from '@/shared/lib/api-error'

vi.mock('@/api/client', () => ({ discoverSkills: vi.fn() }))
vi.mock('@tanstack/react-router', () => ({ Link: ({ children }: { children: ReactNode }) => <a href="#skill">{children}</a> }))
vi.mock('react-i18next', async importOriginal => ({
  ...await importOriginal<Record<string, unknown>>(),
  useTranslation: () => ({ t: (key: string) => key }),
}))
afterEach(() => { cleanup(); vi.resetAllMocks() })

const task = '把开会时说好的事列成待办'
const note = { namespace: 'team', slug: 'notes', latestVersion: '1.0.2', displayName: 'Notes', summary: 'Meeting notes', source: 'platform', rank: 1, matchType: 'semantic', fitReason: 'Extracts notes' } as const

function renderResults(signedIn = true) {
  const onDismiss = vi.fn()
  render(<QueryClientProvider client={new QueryClient()}>
    <TaskDiscovery task={task} run={1} viewer={signedIn ? 'reader' : null} signedIn={signedIn} source="github" namespace="team" locale="zh" onDismiss={onDismiss} />
  </QueryClientProvider>)
  return onDismiss
}

it('prompts guests to sign in without making a task request', () => {
  const dismiss = renderResults(false)
  expect(screen.getByRole('link', { name: 'search.discovery.login' })).toBeTruthy()
  expect(discoverSkills).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button', { name: 'search.discovery.dismiss' }))
  expect(dismiss).toHaveBeenCalledOnce()
})

it('distinguishes failed retrieval from an empty result on retry', async () => {
  vi.mocked(discoverSkills).mockRejectedValueOnce(new Error('unavailable')).mockResolvedValueOnce({ items: [] })
  renderResults()
  await screen.findByRole('alert')
  expect(vi.mocked(discoverSkills).mock.calls[0]?.[0]).toEqual({ task, source: 'github', namespace: 'team', locale: 'zh', limit: 8, topK: 100 })
  fireEvent.click(screen.getByRole('button', { name: 'search.source.retry' }))
  await waitFor(() => expect(screen.getByRole('status').textContent).toBe('search.noResults'))
  expect(screen.queryByRole('alert')).toBeNull()
})

it('continues an empty batch with the submitted task and appends results in order', async () => {
  vi.mocked(discoverSkills).mockResolvedValueOnce({ items: [], nextCursor: 'first' })
    .mockResolvedValueOnce({ items: [note], nextCursor: 'second' })
    .mockResolvedValueOnce({ items: [{ ...note, slug: 'actions', displayName: 'Actions' }] })
  renderResults()
  await screen.findByText('search.discovery.emptyPage')
  fireEvent.click(screen.getByRole('button', { name: 'search.market.loadMore' }))
  await screen.findByText('team/notes@1.0.2')
  expect(vi.mocked(discoverSkills).mock.calls[1]?.[0]).toMatchObject({ task, cursor: 'first' })
  fireEvent.click(screen.getByRole('button', { name: 'search.market.loadMore' }))
  await screen.findByText('team/actions@1.0.2')
  expect(screen.getAllByRole('link').map(link => link.textContent)).toEqual(['Notes', 'Actions'])
  expect(screen.queryByRole('button', { name: 'search.market.loadMore' })).toBeNull()
})

it('discards the old page when the registry rejects its continuation', async () => {
  vi.mocked(discoverSkills).mockResolvedValueOnce({ items: [note], nextCursor: 'old' })
    .mockRejectedValueOnce(new ApiError('Search changed', 400))
    .mockResolvedValueOnce({ items: [] })
  renderResults()
  await screen.findByText('team/notes@1.0.2')
  fireEvent.click(screen.getByRole('button', { name: 'search.market.loadMore' }))
  expect((await screen.findByRole('alert')).textContent).toBe('search.discovery.restart')
  expect(screen.queryByText('team/notes@1.0.2')).toBeNull()
  expect(screen.queryByRole('button', { name: 'search.market.loadMore' })).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: 'search.source.retry' }))
  await screen.findByText('search.noResults')
  expect(vi.mocked(discoverSkills).mock.calls[2]?.[0]).not.toHaveProperty('cursor')
})
