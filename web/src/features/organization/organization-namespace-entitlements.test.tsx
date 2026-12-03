// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
  suspend: vi.fn(),
  archive: vi.fn(),
  resume: vi.fn(),
  preview: vi.fn(),
  apply: vi.fn(),
  history: vi.fn(),
}))

vi.mock('@/api/client', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/api/client')>(),
  organizationNamespaceEntitlementApi: api,
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { success: vi.fn(), error: vi.fn() } }))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))

Element.prototype.scrollIntoView = vi.fn()
Element.prototype.hasPointerCapture = () => false
Element.prototype.releasePointerCapture = vi.fn()

import { OrganizationNamespaceEntitlements } from './organization-namespace-entitlements'

const mapping = {
  id: 'mapping-a',
  connectionId: 'connection-a',
  connectionProtocol: 'FEISHU',
  externalGroupId: 'group-a',
  groupDisplayName: 'Fixture Group',
  namespaceId: 9,
  namespaceSlug: 'team-a',
  namespaceRole: 'MEMBER',
  status: 'ACTIVE',
  revision: 0,
  latestRunStatus: 'APPLIED',
  manageable: true,
  canViewHistory: true,
}
const index = {
  manageable: true,
  mappings: [mapping],
  connections: [{
    id: 'connection-a',
    protocol: 'FEISHU',
    groups: [{ externalId: 'group-a', displayName: 'Fixture Group', memberCount: 2 }],
  }],
  namespaces: [{ id: 9, slug: 'team-a', displayName: 'Team A', canGrantOwner: false }],
  candidateLimit: 200,
  groupCandidatesTruncated: false,
  namespaceCandidatesTruncated: false,
}
const preview = {
  id: 'run-a',
  mappingId: 'mapping-a',
  status: 'PREVIEWED',
  mappingRevision: 0,
  sourceRevision: 'group:1',
  namespaceRevision: 1,
  changes: [{
    action: 'ADD',
    userId: 'user-a',
    displayName: 'Alice',
    namespaceId: 9,
    namespaceRole: 'MEMBER',
  }],
  createdAt: '2026-12-02T00:00:00Z',
}

let queryClient: QueryClient

function renderSection() {
  return render(
    <QueryClientProvider client={queryClient}>
      <OrganizationNamespaceEntitlements viewerId="viewer-a" organizationId="org-a" />
    </QueryClientProvider>,
  )
}

beforeEach(() => {
  vi.resetAllMocks()
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  api.list.mockResolvedValue(index)
  api.preview.mockResolvedValue(preview)
  api.apply.mockResolvedValue({ ...preview, status: 'APPLIED' })
  api.suspend.mockResolvedValue({ ...mapping, status: 'SUSPENDED' })
  api.archive.mockResolvedValue({ ...mapping, status: 'ARCHIVED' })
  api.history.mockResolvedValue([preview])
})

afterEach(cleanup)

describe('OrganizationNamespaceEntitlements', () => {
  it('does not call a loading read read-only', async () => {
    api.list.mockReturnValue(new Promise(() => {}))
    renderSection()

    expect((await screen.findByRole('status')).textContent).toContain('namespaceEntitlements.loading')
    expect(screen.queryByText('namespaceEntitlements.readOnly')).toBeNull()
  })

  it('does not call a failed read read-only', async () => {
    api.list.mockRejectedValue(new Error('fixture read failure'))
    renderSection()

    expect(await screen.findByText('fixture read failure')).toBeTruthy()
    expect(screen.queryByText('namespaceEntitlements.readOnly')).toBeNull()
  })

  it('hides mutation controls for read-only viewers', async () => {
    api.list.mockResolvedValue({
      ...index,
      manageable: false,
      mappings: [{ ...mapping, manageable: false, canViewHistory: false }],
    })
    renderSection()

    expect(await screen.findByText('Fixture Group')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.add' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.preview' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.suspend' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.history' })).toBeNull()
  })

  it('hides mutation controls when the target Namespace is not manageable', async () => {
    api.list.mockResolvedValue({
      ...index,
      mappings: [{ ...mapping, manageable: false, canViewHistory: false }],
    })
    renderSection()

    expect(await screen.findByText('Fixture Group')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.preview' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.suspend' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.remove' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.history' })).toBeNull()
  })

  it('discloses bounded candidate lists instead of silently truncating them', async () => {
    api.list.mockResolvedValue({ ...index, groupCandidatesTruncated: true })
    renderSection()

    expect(await screen.findByText(/namespaceEntitlements.candidateLimitReached/)).toBeTruthy()
  })

  it('shows pending-preview mapping status as a first-class state', async () => {
    api.list.mockResolvedValue({
      ...index,
      mappings: [{ ...mapping, latestRunStatus: 'PENDING_APPLY' }],
    })
    renderSection()

    expect(await screen.findByText('namespaceEntitlements.runStatus.PENDING_APPLY')).toBeTruthy()
  })

  it('does not present a stale pending run while a mapping is suspended', async () => {
    api.list.mockResolvedValue({
      ...index,
      mappings: [{
        ...mapping,
        status: 'SUSPENDED',
        latestRunStatus: 'PENDING_APPLY',
      }],
    })
    renderSection()

    expect(
      await screen.findByText('namespaceEntitlements.mappingStatus.SUSPENDED'),
    ).toBeTruthy()
    expect(screen.queryByText('namespaceEntitlements.runStatus.PENDING_APPLY')).toBeNull()
    expect(screen.getByRole('button', { name: 'namespaceEntitlements.resume' })).toBeTruthy()
  })

  it('previews then applies the exact run', async () => {
    renderSection()

    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.preview' }))

    expect(await screen.findByText('namespaceEntitlements.previewTitle')).toBeTruthy()
    expect(screen.getByText('Alice')).toBeTruthy()
    expect(screen.getByRole('columnheader', { name: 'namespaceEntitlements.action' })).toBeTruthy()
    expect(screen.getByRole('columnheader', { name: 'namespaceEntitlements.member' })).toBeTruthy()
    expect(screen.getByRole('columnheader', { name: 'namespaceEntitlements.role' })).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'namespaceEntitlements.apply' }))

    await waitFor(() => expect(api.apply).toHaveBeenCalledWith('org-a', 'mapping-a', 'run-a'))
  })

  it('opens the create mapping dialog and suspends an active mapping', async () => {
    renderSection()

    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.add' }))
    expect(await screen.findByText('namespaceEntitlements.createTitle')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'dialog.cancel' }))

    fireEvent.click(screen.getByRole('button', { name: 'namespaceEntitlements.suspend' }))
    await waitFor(() => expect(api.suspend).toHaveBeenCalledWith('org-a', 'mapping-a'))
  })

  it('does not offer OWNER when the caller can only administer the Namespace', async () => {
    renderSection()

    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.add' }))
    fireEvent.click(screen.getByLabelText('namespaceEntitlements.namespace'))
    fireEvent.click(await screen.findByRole('option', { name: 'team-a' }))
    fireEvent.click(await screen.findByLabelText('namespaceEntitlements.role'))

    expect(await screen.findByRole('option', { name: 'namespaceEntitlements.roles.ADMIN' })).toBeTruthy()
    expect(screen.getByRole('option', { name: 'namespaceEntitlements.roles.MEMBER' })).toBeTruthy()
    expect(screen.queryByRole('option', { name: 'namespaceEntitlements.roles.OWNER' })).toBeNull()
  })

  it('offers OWNER when the caller owns the Namespace', async () => {
    api.list.mockResolvedValue({
      ...index,
      namespaces: [{ ...index.namespaces[0], canGrantOwner: true }],
    })
    renderSection()

    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.add' }))
    fireEvent.click(screen.getByLabelText('namespaceEntitlements.namespace'))
    fireEvent.click(await screen.findByRole('option', { name: 'team-a' }))
    fireEvent.click(await screen.findByLabelText('namespaceEntitlements.role'))

    expect(await screen.findByRole('option', { name: 'namespaceEntitlements.roles.OWNER' })).toBeTruthy()
  })

  it('requires confirmation before archiving and revoking a mapping projection', async () => {
    renderSection()

    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.remove' }))
    expect(await screen.findByText('namespaceEntitlements.removeTitle')).toBeTruthy()
    expect(screen.getByText(/namespaceEntitlements.removeDescription/)).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'namespaceEntitlements.remove' }))

    await waitFor(() => expect(api.archive).toHaveBeenCalledWith('org-a', 'mapping-a'))
  })
})
