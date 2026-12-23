// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, type OrganizationDirectoryEmployeeAccess } from '@/api/client'
import { directoryEmployeeAccessKey } from './organization-directory-employee-queries'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'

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
const employeeAccess = vi.hoisted(() => vi.fn())

vi.mock('@/api/client', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/api/client')>(),
  organizationNamespaceEntitlementApi: api,
  organizationDirectoryEmployeeApi: { access: employeeAccess },
  organizationDirectoryReconciliationApi: { list: async () => ({ enabled: false, sources: [] }) },
  organizationDirectoryConnectionApi: { list: async () => [{ id: 'connection-a', status: 'ACTIVE' }] },
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { success: vi.fn(), error: vi.fn() } }))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string, values?: { action?: string }) => values?.action ? `${key} ${values.action}` : key, i18n: { language: 'en' } }),
}))

Element.prototype.scrollIntoView = vi.fn()
Element.prototype.hasPointerCapture = () => false
Element.prototype.releasePointerCapture = vi.fn()

import { OrganizationNamespaceEntitlements } from './organization-namespace-entitlements'
import { OrganizationDirectoryWorkspace } from './organization-directory-workspace'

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
  expiresAt: new Date(Date.now() + 600_000).toISOString(),
}

const employeeProjection = {
  groups: [], groupsUnavailable: false, namespacesUnavailable: false,
  namespaces: [{ namespaceSlug: 'team-a', canManageOwnership: false, directory: [{
    mappingId: 'mapping-a', mappingStatus: 'ACTIVE', role: 'MEMBER', currentGroupMember: false,
    latestRunId: 'run-a', latestRunStatus: 'PREVIEWED', pendingAction: 'REMOVE', canManage: true,
  }] }],
} satisfies OrganizationDirectoryEmployeeAccess

let queryClient: QueryClient

function renderSection(options?: { targetMappingId?: string; employeeMembershipId?: string; targetRunId?: string }) {
  return render(
    <QueryClientProvider client={queryClient}>
      <OrganizationNamespaceEntitlements viewerId="viewer-a" organizationId="org-a" {...options} />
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
  employeeAccess.mockResolvedValue(employeeProjection)
})

afterEach(() => {
  cleanup()
  queryClient.clear()
})

describe('OrganizationNamespaceEntitlements', () => {
  it('does not call a loading read read-only', async () => {
    api.list.mockReturnValue(new Promise(() => {}))
    renderSection()

    expect((await screen.findByRole('status')).textContent).toContain('namespaceEntitlements.loading')
    expect(screen.queryByText('namespaceEntitlements.readOnly')).toBeNull()
  })

  it('shows a localized read failure and recovers through Retry', async () => {
    api.list.mockRejectedValueOnce(new Error('fixture read failure'))
    renderSection()

    expect((await screen.findByRole('alert')).textContent).toBe('namespaceEntitlements.loadFailed')
    expect(screen.queryByText('fixture read failure')).toBeNull()
    expect(screen.queryByText('namespaceEntitlements.readOnly')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'organizations.retry' }))
    expect(await screen.findByText('Fixture Group')).toBeTruthy()
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('hides mutation controls for read-only viewers', async () => {
    api.list.mockResolvedValue({ ...index, manageable: false })
    renderSection()

    expect(await screen.findByText('Fixture Group')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.add' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.preview' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.suspend' })).toBeNull()
    expect(screen.getByRole('button', { name: 'namespaceEntitlements.history' })).toBeTruthy()
  })

  it('hides mutation controls when the target Namespace is not manageable', async () => {
    api.list.mockResolvedValue({
      ...index,
      mappings: [{ ...mapping, manageable: false }],
    })
    renderSection()

    expect(await screen.findByText('Fixture Group')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.preview' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.suspend' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.remove' })).toBeNull()
    expect(screen.getByRole('button', { name: 'namespaceEntitlements.history' })).toBeTruthy()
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

  it('distinguishes pending memberships from linked users in preview and applied history', async () => {
    const changes = [
      ...preview.changes,
      { ...preview.changes[0], userId: null, membershipId: 'member-b', displayName: 'Bob' },
      { ...preview.changes[0], userId: null, membershipId: 'member-c', displayName: null },
    ]
    api.list.mockResolvedValue({ ...index, mappings: [{ ...mapping, connectionProtocol: 'SCIM' }],
      connections: [{ ...index.connections[0], protocol: 'SCIM' }] })
    api.preview.mockResolvedValue({ ...preview, changes })
    api.history.mockResolvedValue([{ ...preview, status: 'APPLIED', changes: [
      ...changes,
      { ...preview.changes[0], action: 'REMOVE', userId: null, membershipId: 'member-d', displayName: 'Dana' },
      { ...preview.changes[0], action: 'REMOVE', userId: 'user-e', displayName: 'Emil' },
    ] }])
    render(
      <QueryClientProvider client={queryClient}>
        <OrganizationDirectoryWorkspace viewerId="viewer-a" organizationId="org-a" canManage
          canPreauthorize={false} canRotateSecret={false} subview="entitlements" view="sources" historyLink={null} backToSourcesLink={null} />
      </QueryClientProvider>,
    )

    function expectBeneficiaries() {
      const dialog = within(screen.getByRole('dialog'))
      const pendingLabel = 'namespaceEntitlements.pendingFirstLogin'
      expect(dialog.getByRole('row', { name: /Bob/ }).textContent).toContain(pendingLabel)
      expect(dialog.getByRole('row', { name: /member-c/ }).textContent).toContain(pendingLabel)
      expect(dialog.getByRole('row', { name: /Alice/ }).textContent).not.toContain(pendingLabel)
    }

    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.preview' }))
    const previewDialog = within(await screen.findByRole('dialog'))
    expectBeneficiaries()
    expect(api.apply).not.toHaveBeenCalled()
    fireEvent.click(previewDialog.getByRole('button', { name: 'namespaceEntitlements.apply' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(api.apply).toHaveBeenCalledExactlyOnceWith('org-a', 'mapping-a', 'run-a')

    fireEvent.click(screen.getByRole('button', { name: 'namespaceEntitlements.history' }))
    const historyDialog = within(await screen.findByRole('dialog'))
    fireEvent.click(await historyDialog.findByRole('button', { name: 'namespaceEntitlements.changeCount' }))
    expectBeneficiaries()
    const cancellation = within(historyDialog.getByRole('row', { name: /Dana/ }))
    expect(cancellation.getByText('namespaceEntitlements.cancelFirstLoginApproval')).toBeTruthy()
    expect(cancellation.queryByText('namespaceEntitlements.pendingFirstLogin')).toBeNull()
    expect(within(historyDialog.getByRole('row', { name: /Emil/ })).getByText('namespaceEntitlements.change.REMOVE')).toBeTruthy()
    expect(historyDialog.queryByRole('button', { name: 'namespaceEntitlements.apply' })).toBeNull()
  })

  it('shows the employee-specific impact of the exact run while confirming the full mapping', async () => {
    const scope = { viewerId: 'viewer-a', organizationId: 'org-a' }
    const otherEmployee = [...directoryEmployeeAccessKey(scope), 'member-b']
    const unrelatedEmployee = [...directoryEmployeeAccessKey(scope), 'member-c']
    const otherOrg = [...directoryEmployeeAccessKey({ ...scope, organizationId: 'org-b' }), 'member-a']
    const summary = onboardingOverviewKey(scope.viewerId, scope.organizationId)
    queryClient.setQueryData(otherEmployee, employeeProjection)
    queryClient.setQueryData(unrelatedEmployee, { ...employeeProjection, namespaces: [] })
    queryClient.setQueryData(otherOrg, employeeProjection)
    queryClient.setQueryData(summary, { entitlements: {} })
    api.preview.mockResolvedValue({ ...preview, changes: [...preview.changes, { ...preview.changes[0], userId: 'user-b', displayName: 'Bob' }] })
    renderSection({ targetMappingId: 'mapping-a', employeeMembershipId: 'member-a' })

    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.preview' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(await dialog.findByText('organizationDirectoryEmployees.employeeImpact namespaceEntitlements.change.REMOVE')).toBeTruthy()
    expect(dialog.getByText('Alice')).toBeTruthy()
    expect(dialog.getByText('Bob')).toBeTruthy()
    fireEvent.click(dialog.getByRole('button', { name: 'namespaceEntitlements.apply' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(api.apply).toHaveBeenCalledExactlyOnceWith('org-a', 'mapping-a', 'run-a')
    expect(queryClient.getQueryState(summary)?.isInvalidated).toBe(true)
    expect(queryClient.getQueryState(otherEmployee)?.isInvalidated).toBe(true)
    expect(queryClient.getQueryState(unrelatedEmployee)?.isInvalidated).toBe(false)
    expect(queryClient.getQueryState(otherOrg)?.isInvalidated).toBe(false)
  })

  it('requires a new preview after expiration or conflict', async () => {
    api.preview.mockResolvedValueOnce({ ...preview, expiresAt: '2020-01-01T00:00:00Z' })
    api.apply.mockRejectedValueOnce(new ApiError('revision changed', 409))
    renderSection()
    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.preview' }))
    expect(await screen.findByText('organizationDirectoryEmployees.previewExpired')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.apply' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'dialog.cancel' }))
    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.preview' }))
    fireEvent.click(await screen.findByRole('button', { name: 'namespaceEntitlements.apply' }))
    expect(await screen.findByText('organizationDirectoryEmployees.previewExpired')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'namespaceEntitlements.apply' })).toBeNull()
    expect(api.apply).toHaveBeenCalledTimes(1)
  })

  it('opens the persisted run selected by a directory employee history link', async () => {
    api.history.mockResolvedValue([{ ...preview, id: 'newer-run' }, { ...preview, status: 'APPLIED', appliedAt: preview.createdAt }])
    renderSection({ targetMappingId: 'mapping-a', employeeMembershipId: 'member-a', targetRunId: 'run-a' })
    const selected = await screen.findByText('organizationDirectoryEmployees.selectedRun')
    const run = selected.closest('li')
    expect(run?.textContent).toContain('namespaceEntitlements.runStatus.APPLIED')
    expect(run?.querySelectorAll(`time[datetime="${preview.createdAt}"]`)).toHaveLength(2)
    expect(api.history).toHaveBeenCalledExactlyOnceWith('org-a', 'mapping-a', expect.any(AbortSignal))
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
