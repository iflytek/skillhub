// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const copy = vi.hoisted(() => vi.fn())
const api = vi.hoisted(() => ({ list: vi.fn(), activate: vi.fn(), suspend: vi.fn(), create: vi.fn(), rotateSecret: vi.fn() }))

vi.mock('@/api/client', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/api/client')>(),
  organizationDirectoryConnectionApi: api,
  organizationLdapDirectoryApi: { list: async () => ({ enabled: false, sources: [] }) },
  organizationDirectoryReconciliationApi: { list: async () => ({ enabled: false, sources: [] }) },
}))
vi.mock('@/shared/lib/clipboard', () => ({ useCopyToClipboard: () => [false, copy] }))
vi.mock('@/shared/lib/toast', () => ({ toast: { success: vi.fn(), error: vi.fn() } }))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'en' } }),
}))

import { OrganizationDirectoryWorkspace } from './organization-directory-workspace'

const fixture = {
  id: 'connection-a',
  status: 'ACTIVE',
  secretVersion: 2,
  scimBaseUrl: '/api/v1/organizations/org-a/directory-connections/connection-a/scim/v2',
}
const defaultEndpoint = window.location.origin + fixture.scimBaseUrl
const prefix = 'organizationDirectoryConnections.'
let queryClient: QueryClient

function renderConnections(canManage: boolean, canRotateSecret = false) {
  render(
    <QueryClientProvider client={queryClient}>
      <OrganizationDirectoryWorkspace viewerId="viewer-a" organizationId="org-a"
        canPreauthorize={false}
        canManage={canManage} canRotateSecret={canRotateSecret} view="sources"
        historyLink={null} backToSourcesLink={null} />
    </QueryClientProvider>,
  )
}

beforeEach(() => {
  vi.resetAllMocks()
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  api.list.mockResolvedValue([fixture])
  copy.mockResolvedValue(undefined)
})

afterEach(() => {
  cleanup()
  queryClient.clear()
  delete window.__SKILLHUB_RUNTIME_CONFIG__
})

describe('SCIM directory workspace', () => {
  it('lets an identity administrator pause and resume the same connection from its row', async () => {
    const paused = { ...fixture, status: 'SUSPENDED' }
    api.suspend.mockImplementation(async () => {
      api.list.mockResolvedValue([paused])
      return paused
    })
    api.activate.mockImplementation(async () => {
      api.list.mockResolvedValue([fixture])
      return fixture
    })

    renderConnections(true)
    fireEvent.click(await screen.findByRole('button', { name: prefix + 'suspend' }))
    const resume = await screen.findByRole('button', { name: prefix + 'resume' })
    expect(api.suspend).toHaveBeenCalledExactlyOnceWith('org-a', fixture.id)
    expect(screen.queryByRole('button', { name: prefix + 'suspend' })).toBeNull()
    expect(screen.queryByRole('button', { name: prefix + 'activate' })).toBeNull()

    fireEvent.click(resume)
    await screen.findByRole('button', { name: prefix + 'suspend' })
    expect(api.activate).toHaveBeenCalledExactlyOnceWith('org-a', fixture.id)
    expect(screen.queryByRole('button', { name: prefix + 'resume' })).toBeNull()
  })

  it('keeps the connection paused after a failed restore and permits retry', async () => {
    const paused = { ...fixture, status: 'SUSPENDED' }
    api.list.mockResolvedValue([paused])
    api.activate.mockRejectedValueOnce(new Error('Restore failed')).mockImplementationOnce(async () => {
      api.list.mockResolvedValue([fixture])
      return fixture
    })
    renderConnections(true)

    const resume = await screen.findByRole<HTMLButtonElement>('button', { name: prefix + 'resume' })
    fireEvent.click(resume)
    await waitFor(() => {
      expect(api.activate).toHaveBeenCalledTimes(1)
      expect(resume.disabled).toBe(false)
    })
    expect(screen.getByText(prefix + 'status.SUSPENDED')).toBeTruthy()
    fireEvent.click(resume)
    await screen.findByRole('button', { name: prefix + 'suspend' })
    expect(api.activate).toHaveBeenCalledTimes(2)
  })

  it.each([
    { status: 'SUSPENDED', canManage: false },
    { status: 'DISABLED', canManage: true },
  ])('hides restore for status $status with canManage=$canManage', async ({ status, canManage }) => {
    api.list.mockResolvedValue([{ ...fixture, status }])
    renderConnections(canManage)
    await screen.findByText(prefix + 'status.' + status)
    expect(screen.queryByRole('button', { name: prefix + 'resume' })).toBeNull()
    expect(api.activate).not.toHaveBeenCalled()
  })

  it('creates SCIM through the shared chooser and only shows the token once without caching it', async () => {
    const token = 'fixture-once-token'
    api.list.mockResolvedValue([])
    api.create.mockImplementation(async () => {
      api.list.mockResolvedValue([{ ...fixture, bootstrapToken: token }])
      return { ...fixture, bootstrapToken: token }
    })
    renderConnections(true)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationDirectoryWorkspace.addSource' }))
    fireEvent.click(screen.getByRole('button', { name: new RegExp(prefix + 'scim') }))
    const setup = within(await screen.findByRole('dialog', { name: prefix + 'create' }))
    fireEvent.click(setup.getByRole('button', { name: prefix + 'create' }))
    const credentials = within(await screen.findByRole('dialog', { name: prefix + 'tokenTitle' }))
    expect(credentials.getByText(defaultEndpoint)).toBeTruthy()
    expect(credentials.getByText(token)).toBeTruthy()
    await waitFor(() => expect(api.list).toHaveBeenCalledTimes(2))
    expect(JSON.stringify(queryClient.getQueryCache().getAll().map(({ state }) => state.data))).not.toContain(token)
    expect(JSON.stringify(queryClient.getMutationCache().getAll().map(({ state }) => state.data))).not.toContain(token)
    fireEvent.click(credentials.getByRole('button', { name: 'dialog.close' }))
    expect(screen.queryByText(token)).toBeNull()
    expect(screen.queryByText(defaultEndpoint)).toBeNull()
    fireEvent.click(await screen.findByRole('button', { name: 'organizationDirectoryWorkspace.sourceSettings' }))
    expect(await screen.findByText(defaultEndpoint)).toBeTruthy()
    expect(screen.queryByText(token)).toBeNull()
    expect(api.create).toHaveBeenCalledExactlyOnceWith('org-a')
  })

  it.each([
    { base: '', endpoint: fixture.scimBaseUrl, expected: defaultEndpoint },
    {
      base: '/skillhub/',
      endpoint: fixture.scimBaseUrl,
      expected: window.location.origin + '/skillhub' + fixture.scimBaseUrl,
    },
    {
      base: 'https://api.example.test/skillhub/',
      endpoint: fixture.scimBaseUrl,
      expected: 'https://api.example.test/skillhub' + fixture.scimBaseUrl,
    },
    {
      base: '/skillhub/',
      endpoint: 'https://directory.example.test/provisioning/scim/v2',
      expected: 'https://directory.example.test/provisioning/scim/v2',
    },
  ])('shows and copies $expected for the configured API base $base', async ({ base, endpoint, expected }) => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: base }
    api.list.mockResolvedValue([{ ...fixture, scimBaseUrl: endpoint }])
    renderConnections(false)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationDirectoryWorkspace.sourceSettings' }))
    const settings = within(await screen.findByRole('dialog'))
    expect(settings.getByText(expected)).toBeTruthy()
    fireEvent.click(settings.getByRole('button', { name: 'organizationDirectoryWorkspace.copyEndpoint' }))
    expect(copy).toHaveBeenCalledExactlyOnceWith(expected)
  })

  it('gives a secret manager the one-time rotation result without enabling lifecycle controls', async () => {
    const token = 'fixture-rotated-token'
    api.rotateSecret.mockImplementation(async () => {
      api.list.mockResolvedValue([{ ...fixture, secretVersion: 3 }])
      return { ...fixture, secretVersion: 3, bootstrapToken: token }
    })
    renderConnections(false, true)
    expect(screen.queryByRole('button', { name: 'organizationDirectoryWorkspace.addSource' })).toBeNull()
    fireEvent.click(await screen.findByRole('button', { name: 'organizationDirectoryWorkspace.sourceSettings' }))
    const settings = within(await screen.findByRole('dialog'))
    expect(settings.queryByRole('button', { name: prefix + 'disable' })).toBeNull()
    fireEvent.click(settings.getByRole('button', { name: prefix + 'rotate' }))
    expect(await settings.findByText(token)).toBeTruthy()
    expect(JSON.stringify(queryClient.getMutationCache().getAll().map(({ state }) => state.data))).not.toContain(token)
    await waitFor(() => expect(settings.getByRole<HTMLButtonElement>('button', { name: 'dialog.close' }).disabled).toBe(false))
    fireEvent.click(settings.getByRole('button', { name: 'dialog.close' }))
    expect(screen.queryByText(token)).toBeNull()
  })
})
