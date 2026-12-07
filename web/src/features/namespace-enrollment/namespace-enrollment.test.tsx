// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { EnrollmentBackfillItem, EnrollmentBackfillRun, EnrollmentGrant, EnrollmentPolicy } from '@/api/client'
import i18n from '@/i18n/config'
import { EnrollmentMemberAccessButton } from './enrollment-member-access'
import { NamespaceEnrollment } from './namespace-enrollment'

const adminBase = '/api/v1/admin/namespace-enrollment'
const orgBase = '/api/v1/organizations/org-a/namespace-enrollment'
const policyPath = '/policies/7'
const expiry = '2099-01-01T00:00:00Z'
const target = { id: 5, slug: 'alpha', displayName: 'Team Alpha' }
const alternateTarget = { id: 6, slug: 'beta', displayName: 'Team Beta' }
const policy = {
  id: 7, version: 2, status: 'ACTIVE', audience: 'ORGANIZATION', manageable: true, enabled: true,
  organizationId: 'org-a', targets: [target], sources: [],
} satisfies EnrollmentPolicy

function reply(data: unknown, status = 200) {
  return Response.json({ code: status >= 400 ? status : 0, msg: status >= 400 ? 'Denied' : 'ok', data }, { status })
}

function mount(element: React.ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity }, mutations: { gcTime: Infinity } } })
  const view = render(<QueryClientProvider client={client}>{element}</QueryClientProvider>)
  return { ...view, client }
}

type Request = { path: string; query: URLSearchParams; method: string; body: unknown; csrf: string | null }
function serve(handler: (request: Request) => Response | Promise<Response>) {
  const requests: Request[] = []
  vi.stubGlobal('fetch', vi.fn((input: string, init?: RequestInit) => {
    const url = new URL(input, 'https://skillhub.example')
    const request: Request = {
      path: url.pathname,
      query: url.searchParams,
      method: init?.method ?? 'GET',
      body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined,
      csrf: new Headers(init?.headers).get('X-XSRF-TOKEN'),
    }
    requests.push(request)
    return Promise.resolve(handler(request))
  }))
  return requests
}

const click = (testId: string) => fireEvent.click(screen.getByTestId(testId))
async function openMaintenance(testId: string) {
  const trigger = await screen.findByTestId('enrollment-maintain-7')
  fireEvent.keyDown(trigger, { key: 'Enter' })
  fireEvent.click(await screen.findByTestId(testId))
}
const writes = (requests: Request[]) => requests.filter(({ method }) => method === 'POST')
const list = (policies: EnrollmentPolicy[], enabled = true) => reply({ enabled, policies })
const originalScrollIntoView = Object.getOwnPropertyDescriptor(Element.prototype, 'scrollIntoView')

beforeEach(async () => {
  await i18n.changeLanguage('en')
  Object.defineProperty(Element.prototype, 'scrollIntoView', { configurable: true, value: vi.fn() })
  document.cookie = 'XSRF-TOKEN=enrollment-test; Path=/'
})

afterEach(() => {
  cleanup()
  if (originalScrollIntoView) Object.defineProperty(Element.prototype, 'scrollIntoView', originalScrollIntoView)
  else Reflect.deleteProperty(Element.prototype, 'scrollIntoView')
  vi.unstubAllGlobals()
  document.cookie = 'XSRF-TOKEN=; Max-Age=0; Path=/'
})

describe('namespace enrollment management', () => {
  it('shows authorization denial without exposing management controls or empty-state copy', async () => {
    const requests = serve(() => reply(null, 403))
    mount(<NamespaceEnrollment actorId="other-user" organizationId="org-a" />)
    expect((await screen.findByRole('alert')).textContent).toBe('You do not have permission to perform this enrollment operation.')
    expect(screen.queryByTestId('enrollment-create')).toBeNull()
    expect(screen.queryByText('There are no enrollment rules in this scope.')).toBeNull()
    expect(requests.map(({ path }) => path)).toEqual([orgBase + '/policies'])
  })

  it('selects configured external sources and requires separate consent before saving an all-account draft', async () => {
    const requests = serve(({ path, method }) => {
      if (path === adminBase + '/targets') return reply({ items: [target], total: 1 })
      if (path === adminBase + '/sources') return reply([{ id: 'public:work', label: 'Work SSO', kind: 'PUBLIC' }])
      if (path === adminBase + '/policies' && method === 'POST') return reply({ ...policy, audience: 'ALL_ACCOUNTS', status: 'DRAFT' })
      return list([], false)
    })
    mount(<NamespaceEnrollment actorId="super-admin" />)
    fireEvent.click(await screen.findByTestId('enrollment-create'))
    click('enrollment-audience-external')
    fireEvent.click(await screen.findByTestId('enrollment-source-public:work'))
    fireEvent.click(await screen.findByTestId('enrollment-target-5'))
    click('enrollment-audience-all')
    expect((screen.getByTestId('enrollment-create-draft') as HTMLButtonElement).disabled).toBe(true)
    expect(screen.getByText(/includes local sign-ups/)).toBeTruthy()
    expect(writes(requests)).toHaveLength(0)
    click('enrollment-confirm-all')
    click('enrollment-create-draft')
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(writes(requests)).toMatchObject([{ path: adminBase + '/policies', csrf: 'enrollment-test', body: {
      audience: 'ALL_ACCOUNTS', targetNamespaceIds: [5], sourceIds: [], role: 'MEMBER', confirmAllAccounts: true,
    } }])
  })

  it('pauses new enrollment and requires an explicit resume at the new revision', async () => {
    let current: EnrollmentPolicy = policy
    const requests = serve(({ path }) => {
      if (path.endsWith('/pause')) {
        current = { ...current, version: 3, status: 'PAUSED' }
        return reply(current)
      }
      if (path.endsWith('/enable')) {
        current = { ...current, version: 4, status: 'ACTIVE' }
        return reply(current)
      }
      return list([current])
    })
    mount(<NamespaceEnrollment actorId="org-owner" organizationId="org-a" />)
    await openMaintenance('enrollment-pause-7')
    expect(screen.getByText(/Existing grants keep working/)).toBeTruthy()
    expect(writes(requests)).toHaveLength(0)
    click('enrollment-lifecycle-confirm')
    await screen.findByText('Paused')
    expect(screen.queryByTestId('enrollment-backfill-7')).toBeNull()
    expect(screen.getByText('Enable the rule to backfill existing accounts.')).toBeTruthy()
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    click('enrollment-resume-7')
    expect(writes(requests)).toHaveLength(1)
    click('enrollment-lifecycle-confirm')
    await screen.findByText('Enabled')
    expect(writes(requests)).toMatchObject([
      { path: orgBase + policyPath + '/pause', body: { version: 2 } },
      { path: orgBase + policyPath + '/enable', body: { version: 3 } },
    ])
  })


  it('preserves the rule revision across previews and confirms only the reviewed edit or archive', async () => {
    let current: EnrollmentPolicy = { ...policy, targets: [target, alternateTarget] }
    let previewMode: 'UPDATE' | 'ARCHIVE' = 'UPDATE'
    const requests = serve(({ path, body }) => {
      if (path.endsWith('/targets')) return reply({ items: [target, alternateTarget], total: 2 })
      if (path.endsWith('/impact-preview')) {
        previewMode = body && typeof body === 'object' && 'action' in body && body.action === 'ARCHIVE' ? 'ARCHIVE' : 'UPDATE'
        return reply({ previewId: 'review-' + previewMode, version: current.version, expiresAt: expiry,
          action: previewMode, affectedAccounts: 1, affectedGrants: 2, source: 'DEFAULT_ENROLLMENT' })
      }
      if (path.endsWith('/impact-confirm')) {
        current = { ...current, version: previewMode === 'UPDATE' ? 3 : 4,
          status: previewMode === 'ARCHIVE' ? 'ARCHIVED' : 'ACTIVE', targets: [target] }
        return reply(current)
      }
      return list([current])
    })
    mount(<NamespaceEnrollment actorId="org-owner" organizationId="org-a" />)
    await openMaintenance('enrollment-edit-7')
    click('enrollment-selected-target-6')
    click('enrollment-impact-preview')
    const editReview = await screen.findByTestId('enrollment-impact')
    expect(within(editReview).getByText('Affected accounts')).toBeTruthy()
    expect(writes(requests)).toMatchObject([{ path: orgBase + policyPath + '/impact-preview', body: {
      action: 'UPDATE', version: 2, targetNamespaceIds: [5], sourceIds: [],
    } }])
    click('enrollment-impact-confirm')
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    await openMaintenance('enrollment-archive-7')
    click('enrollment-impact-preview')
    await screen.findByTestId('enrollment-impact')
    expect(writes(requests)).toHaveLength(3)
    click('enrollment-impact-confirm')
    await screen.findByText('Archived')
    expect(writes(requests).map(({ body }) => body)).toEqual([
      { action: 'UPDATE', version: 2, targetNamespaceIds: [5], sourceIds: [] },
      { previewId: 'review-UPDATE', version: 2, confirmed: true },
      { action: 'ARCHIVE', version: 3, targetNamespaceIds: [], sourceIds: [] },
      { previewId: 'review-ARCHIVE', version: 3, confirmed: true },
    ])
    expect(screen.queryByTestId('enrollment-backfill-7')).toBeNull()
  })

  it('reviews all selected snapshot pages and only reapproves accounts with eligible rows', async () => {
    const ordinary = { userId: 'ordinary', username: 'Ordinary', namespaceId: 5, status: 'PENDING' } satisfies EnrollmentBackfillItem
    const revoked = { userId: 'revoked', username: 'Revoked account', namespaceId: 5, status: 'REAPPROVAL_REQUIRED', reason: 'PREVIOUSLY_REVOKED' } satisfies EnrollmentBackfillItem
    const departed = { ...revoked, userId: 'departed', username: 'Departed employee' }
    const unbound = { ...revoked, userId: 'unbound', username: 'Unbound employee' }
    const later = { ...revoked, userId: 'valid-later', username: 'Later eligible employee' }
    const unboundSkipped = { ...unbound, status: 'SKIPPED', reason: 'IDENTITY_INELIGIBLE' } satisfies EnrollmentBackfillItem
    const selectedItems = [revoked, unboundSkipped, later].flatMap((item) =>
      Array.from({ length: 50 }, (_, team) => ({ ...item, namespaceId: 5 + team })))
    let resolveLaterPage!: (response: Response) => void
    const laterPage = new Promise<Response>((resolve) => { resolveLaterPage = resolve })
    const snapshot = { id: 'all', version: 2, selection: 'ALL', expiresAt: expiry, total: 21,
      statusCounts: { PENDING: 17, REAPPROVAL_REQUIRED: 4 } }
    const selected = { id: 'selected', version: 2, selection: 'SELECTED', expiresAt: expiry, total: selectedItems.length,
      statusCounts: { REAPPROVAL_REQUIRED: 100, SKIPPED: 50 } }
    const run = { id: '31', version: 2, status: 'COMPLETED', items: [{ ...revoked, status: 'GRANTED', reason: undefined }], total: 1 } satisfies EnrollmentBackfillRun
    const requests = serve(({ path, body, query }) => {
      if (path.endsWith('/backfill/previews')) {
        return reply(body && typeof body === 'object' && 'selection' in body && body.selection === 'SELECTED' ? selected : snapshot)
      }
      if (path.endsWith('/previews/all')) return reply({ ...snapshot, items: query.get('page') === '1' ? [revoked, departed, unbound, later] : [ordinary] })
      if (path.endsWith('/previews/selected')) {
        const size = Number(query.get('size'))
        const page = Number(query.get('page'))
        return page === 0 ? reply({ ...selected, items: selectedItems.slice(0, size) }) : laterPage
      }
      if (path.endsWith('/confirm') || path.endsWith('/runs/31')) return reply(run)
      return list([policy])
    })
    mount(<NamespaceEnrollment actorId="org-owner" organizationId="org-a" />)
    fireEvent.click(await screen.findByTestId('enrollment-backfill-7'))
    click('enrollment-backfill-preview')
    await screen.findByText('Ordinary')
    const results = within(screen.getByTestId('enrollment-preview-results'))
    expect(results.getByText('Grants to issue').nextElementSibling?.textContent).toBe('17')
    expect(results.getByText('Awaiting reapproval').nextElementSibling?.textContent).toBe('4')
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: /next/i }))
    await screen.findByText('Revoked account')
    expect(results.getByText('Grants to issue').nextElementSibling?.textContent).toBe('17')
    click('enrollment-select-reapproval-revoked-5')
    click('enrollment-select-reapproval-departed-5')
    click('enrollment-select-reapproval-unbound-5')
    click('enrollment-select-reapproval-valid-later-5')
    expect(writes(requests).map(({ body }) => body)).toEqual([{ version: 2, selection: 'ALL', userIds: [] }])
    expect(screen.queryByTestId('enrollment-backfill-confirm')).toBeNull()
    click('enrollment-preview-selected')
    await screen.findByText('Selected reapproval preview')
    await waitFor(() => expect(requests.some(({ path, query }) => path.endsWith('/previews/selected') && query.get('page') === '1')).toBe(true))
    expect((screen.getByTestId('enrollment-backfill-ack') as HTMLInputElement).disabled).toBe(true)
    expect((screen.getByTestId('enrollment-backfill-confirm') as HTMLButtonElement).disabled).toBe(true)
    resolveLaterPage(reply({ ...selected, items: selectedItems.slice(100) }))
    const skipped = within(await screen.findByTestId('enrollment-reapproval-skipped'))
    fireEvent.click(skipped.getByText('2 selected accounts skipped'))
    expect(skipped.getByText(/Departed employee.*Account no longer appears/)).toBeTruthy()
    expect(skipped.getByText(/Unbound employee.*No eligible grants/)).toBeTruthy()
    for (let page = 0; page < 5; page++) {
      fireEvent.click(results.getByRole('button', { name: 'Next' }))
    }
    expect(results.getByText('Later eligible employee')).toBeTruthy()
    const acknowledgement = await screen.findByTestId('enrollment-backfill-ack')
    expect((screen.getByTestId('enrollment-backfill-confirm') as HTMLButtonElement).disabled).toBe(true)
    fireEvent.click(acknowledgement)
    click('enrollment-backfill-confirm')
    expect(await screen.findByText('Granted')).toBeTruthy()
    expect(writes(requests).map(({ path, body }) => ({ path, body }))).toEqual([
      { path: orgBase + policyPath + '/backfill/previews', body: { version: 2, selection: 'ALL', userIds: [] } },
      { path: orgBase + policyPath + '/backfill/previews', body: { version: 2, selection: 'SELECTED', userIds: ['revoked', 'departed', 'unbound', 'valid-later'] } },
      { path: orgBase + policyPath + '/backfill/previews/selected/confirm', body: { confirmed: true, reapprovedUserIds: ['revoked', 'valid-later'] } },
    ])
  })

  it('creates a successor draft for the selected teams and keeps activation separate', async () => {
    const archived = { ...policy, id: 3, version: 4, status: 'ARCHIVED' } satisfies EnrollmentPolicy
    const readOnly = { ...archived, id: 4, manageable: false }
    const draft = { ...policy, status: 'DRAFT', version: 1, predecessorPolicyId: 3, predecessorPolicyVersion: 4 } satisfies EnrollmentPolicy
    let current: EnrollmentPolicy[] = [archived, readOnly]
    const requests = serve(({ path, method }) => {
      if (path === orgBase + '/targets') return reply({ items: [target, alternateTarget], total: 2 })
      if (path === orgBase + '/policies' && method === 'POST') {
        current = [...current, draft]
        return reply(draft)
      }
      return list(current)
    })
    mount(<NamespaceEnrollment actorId="org-owner" organizationId="org-a" />)
    const trigger = await screen.findByTestId('enrollment-create-successor-3')
    expect(screen.queryByTestId('enrollment-create-successor-4')).toBeNull()
    fireEvent.click(trigger)
    const dialog = within(screen.getByRole('dialog', { name: 'Create a successor draft' }))
    expect(dialog.getByText(/Rule #3 · Revision 4/)).toBeTruthy()
    expect((dialog.getByTestId('enrollment-create-draft') as HTMLButtonElement).disabled).toBe(true)
    fireEvent.click(await dialog.findByTestId('enrollment-target-5'))
    click('enrollment-create-draft')
    await screen.findByTestId('enrollment-enable-7')
    await waitFor(() => expect(document.activeElement).toBe(trigger))
    expect(screen.queryByTestId('enrollment-replacement-backfill-7')).toBeNull()
    expect(writes(requests).map(({ path, body }) => ({ path, body }))).toEqual([{
      path: orgBase + '/policies',
      body: { audience: 'ORGANIZATION', targetNamespaceIds: [5], sourceIds: [], role: 'MEMBER', confirmAllAccounts: false,
        predecessorPolicyId: 3, predecessorPolicyVersion: 4 },
    }])
  })

  it.each(['replacement', 'selected'] as const)('confirms only the reviewed %s snapshot on the successor', async (mode) => {
    const eligible = { userId: 'eligible', username: 'Eligible employee', namespaceId: 5, status: 'PENDING' } satisfies EnrollmentBackfillItem
    const revoked = { userId: 'revoked', username: 'Revoked employee', namespaceId: 5, status: 'REAPPROVAL_REQUIRED',
      reason: 'PREVIOUSLY_REVOKED' } satisfies EnrollmentBackfillItem
    const unverified = { ...revoked, userId: 'unverified', username: 'Employee with unverified history',
      reason: 'REPLACEMENT_EVIDENCE_UNVERIFIED' } satisfies EnrollmentBackfillItem
    const successor = { ...policy, predecessorPolicyId: 3, predecessorPolicyVersion: 4, targets: [target, alternateTarget] } satisfies EnrollmentPolicy
    const replacement = { id: 'replacement', selection: 'REPLACEMENT', version: 2, expiresAt: expiry, total: 3,
      predecessorPolicyId: 3, predecessorPolicyVersion: 4, items: [eligible, revoked, unverified] }
    const selected = { id: 'selected', selection: 'SELECTED', version: 2, expiresAt: expiry, total: 1, items: [revoked] }
    const run = { id: '31', version: 2, status: 'COMPLETED', total: 1,
      items: [{ ...(mode === 'selected' ? revoked : eligible), status: 'GRANTED', reason: undefined }] } satisfies EnrollmentBackfillRun
    const requests = serve(({ path, body }) => {
      if (path.endsWith('/backfill/previews')) {
        return reply(body && typeof body === 'object' && 'selection' in body && body.selection === 'SELECTED' ? selected : replacement)
      }
      if (path.endsWith('/previews/replacement')) return reply(replacement)
      if (path.endsWith('/previews/selected')) return reply(selected)
      if (path.endsWith('/confirm') || path.endsWith('/runs/31')) return reply(run)
      return list([successor])
    })
    mount(<NamespaceEnrollment actorId="org-owner" organizationId="org-a" />)
    fireEvent.click(await screen.findByTestId('enrollment-replacement-backfill-7'))
    click('enrollment-replacement-preview')
    const results = within(await screen.findByTestId('enrollment-preview-results'))
    expect(results.getByText('Rule #3 · Revision 4')).toBeTruthy()
    expect(results.getByText('Rule #7 · Revision 2')).toBeTruthy()
    expect(await results.findByText(/Access ended when the previous rule was archived/)).toBeTruthy()
    expect(results.getByText('Earlier enrollment access was revoked.')).toBeTruthy()
    expect(results.getByText(/The earlier grant or continuity/)).toBeTruthy()
    expect(results.queryByText('Team Beta')).toBeNull()
    expect(writes(requests).map(({ body }) => body)).toEqual([{ version: 2, selection: 'REPLACEMENT' }])

    if (mode === 'selected') {
      click('enrollment-select-reapproval-revoked-5')
      expect(screen.queryByTestId('enrollment-backfill-confirm')).toBeNull()
      click('enrollment-preview-selected')
      await screen.findByText('Selected reapproval preview')
      await screen.findByText('Revoked employee')
    }
    const ack = await screen.findByTestId('enrollment-backfill-ack')
    expect((screen.getByTestId('enrollment-backfill-confirm') as HTMLButtonElement).disabled).toBe(true)
    fireEvent.click(ack)
    click('enrollment-backfill-confirm')
    expect(await screen.findByText('Granted')).toBeTruthy()
    expect(writes(requests).map(({ path, body }) => ({ path, body }))).toEqual([
      { path: orgBase + policyPath + '/backfill/previews', body: { version: 2, selection: 'REPLACEMENT' } },
      ...(mode === 'selected' ? [{ path: orgBase + policyPath + '/backfill/previews',
        body: { version: 2, selection: 'SELECTED', userIds: ['revoked'] } }] : []),
      { path: orgBase + policyPath + '/backfill/previews/' + mode + '/confirm',
        body: { confirmed: true, reapprovedUserIds: mode === 'selected' ? ['revoked'] : [] } },
    ])
  })

  it('retries only the failed items in the existing run and renders updated outcomes', async () => {
    const items: EnrollmentBackfillItem[] = [
      { userId: 'first', namespaceId: 5, status: 'GRANTED' },
      { userId: 'second', namespaceId: 5, status: 'FAILED', reason: 'WRITE_FAILED' },
    ]
    let failed = true
    const requests = serve(({ path, method }) => {
      if (path.endsWith('/backfill/runs')) return reply({ items: [{ id: '31', status: 'COMPLETED', version: 2, actorId: 'org-owner', failedItems: 1 }], total: 1 })
      if (path.endsWith('/runs/31') || path.endsWith('/runs/31/retry')) {
        if (method === 'POST') failed = false
        return reply({ id: '31', version: 2, status: 'COMPLETED', retryable: failed, failedItems: failed ? 1 : 0, total: 2,
          items: failed ? items : items.map((item) => ({ ...item, status: 'GRANTED', reason: undefined })) })
      }
      return list([policy])
    })
    mount(<NamespaceEnrollment actorId="org-owner" organizationId="org-a" />)
    fireEvent.click(await screen.findByTestId('enrollment-records-7'))
    fireEvent.click(await screen.findByTestId('enrollment-open-run-31'))
    expect(await screen.findByText('The access grant could not be saved.')).toBeTruthy()
    click('enrollment-backfill-retry')
    await waitFor(() => expect(screen.getAllByText('Granted')).toHaveLength(2))
    expect(screen.queryByTestId('enrollment-backfill-retry')).toBeNull()
    expect(writes(requests)).toMatchObject([{ path: orgBase + policyPath + '/backfill/runs/31/retry', body: undefined }])
  })

  it('applies audit evidence filters together, resets paging, and localizes the withdrawal reason', async () => {
    const requests = serve(({ path, query }) => {
      if (!path.endsWith('/audit')) return list([policy])
      const fields = Object.fromEntries(query)
      if (fields.userId) {
        return reply({ items: [{ id: 2, action: 'NAMESPACE_ENROLLMENT_REVOKED', result: 'SUCCESS', createdAt: '2026-01-01T00:00:00Z',
          detail: JSON.stringify({ userId: 'team-user', namespaceId: 5, sourceKey: 'enterprise:connection', revision: 2, reason: 'CONNECTION_CHANGED' }) }], total: 1 })
      }
      return reply({ items: [{ id: 1, action: 'NAMESPACE_ENROLLMENT_POLICY_CREATED', result: 'SUCCESS', actorId: 'org-owner',
        detail: JSON.stringify({ reason: 'LEGACY_REASON' }) }], total: 21 })
    })
    mount(<NamespaceEnrollment actorId="org-owner" organizationId="org-a" />)
    fireEvent.click(await screen.findByTestId('enrollment-records-7'))
    click('enrollment-audit-7')
    await screen.findByText('Actor · org-owner')
    fireEvent.click(screen.getByText('Event details'))
    expect(screen.getByText('No further details are available.')).toBeTruthy()
    fireEvent.click(await within(screen.getByTestId('enrollment-history-audit')).findByRole('button', { name: /next/i }))
    await waitFor(() => expect(requests.some(({ query }) => query.get('page') === '1')).toBe(true))

    click('enrollment-audit-advanced')
    fireEvent.change(screen.getByTestId('enrollment-audit-user'), { target: { value: 'team-user' } })
    fireEvent.change(screen.getByTestId('enrollment-audit-namespace'), { target: { value: '5' } })
    fireEvent.change(screen.getByTestId('enrollment-audit-source'), { target: { value: 'enterprise:connection' } })
    fireEvent.keyDown(screen.getByTestId('enrollment-audit-action'), { key: 'ArrowDown' })
    fireEvent.click(await screen.findByRole('option', { name: 'Default enrollment access revoked' }))
    fireEvent.change(screen.getByTestId('enrollment-audit-revision'), { target: { value: '2' } })
    fireEvent.keyDown(screen.getByTestId('enrollment-audit-result'), { key: 'ArrowDown' })
    const success = await screen.findByRole('option', { name: 'Success' })
    expect(screen.queryByRole('option', { name: 'Denied' })).toBeNull()
    expect(screen.queryByRole('option', { name: 'Failed' })).toBeNull()
    fireEvent.click(success)
    expect(requests.some(({ query }) => query.has('userId'))).toBe(false)
    click('enrollment-audit-apply')

    const audit = within(screen.getByTestId('enrollment-history-audit'))
    expect(await audit.findByText('Team Alpha')).toBeTruthy()
    expect(screen.getByText('Filters applied', { exact: false })).toBeTruthy()
    fireEvent.click(screen.getByText('Event details'))
    expect(screen.getByText('The sign-in connection changed or was disabled.').closest('details')?.open).toBe(true)
    expect(screen.getByText('Actor · System')).toBeTruthy()
    expect(screen.getByText('Result · Success')).toBeTruthy()
    expect(Object.fromEntries(requests[requests.length - 1]?.query ?? [])).toEqual({ page: '0', size: '20', userId: 'team-user', namespaceId: '5',
      sourceKey: 'enterprise:connection', action: 'NAMESPACE_ENROLLMENT_REVOKED', revision: '2', result: 'SUCCESS' })
    click('enrollment-audit-clear')
    expect(await screen.findByText('Actor · org-owner')).toBeTruthy()
    expect(screen.getByTestId('enrollment-audit-result').textContent).toBe('All results')
    expect(screen.queryByText('The sign-in connection changed or was disabled.')).toBeNull()
  })

  it('withdraws only default enrollment from an account and preserves the displayed independent sources', async () => {
    let grant: EnrollmentGrant = { id: 11, namespaceId: 5, userId: 'account', policyId: 7, version: 1, policyVersion: 2,
      source: 'DEFAULT_ENROLLMENT', origin: 'BACKFILL', status: 'EFFECTIVE' }
    const requests = serve(({ path }) => {
      if (path.endsWith('/grants/11/revoke')) {
        grant = { ...grant, status: 'REVOKED' }
        return reply(grant)
      }
      return reply({ userId: 'account', namespaceId: 5, manualRole: 'ADMIN', directoryRole: 'MEMBER', grants: [grant] })
    })
    mount(<EnrollmentMemberAccessButton actorId="super-admin" slug="alpha" canUsePlatform canRevoke canUseOrganization={false} />)
    click('enrollment-member-access')
    fireEvent.change(screen.getByTestId('enrollment-member-account'), { target: { value: 'account' } })
    click('enrollment-member-lookup')
    expect(await screen.findByText('Manual grant')).toBeTruthy()
    expect(screen.getByText('Directory mapping')).toBeTruthy()
    click('enrollment-revoke-11')
    expect(writes(requests)).toHaveLength(0)
    click('enrollment-revoke-confirm')
    expect(await screen.findByText('Revoked')).toBeTruthy()
    expect(screen.getByText('Manual grant')).toBeTruthy()
    expect(screen.getByText('Directory mapping')).toBeTruthy()
    expect(requests[0].query.get('userId')).toBe('account')
    expect(writes(requests)).toMatchObject([{ path: adminBase + policyPath + '/grants/11/revoke', body: { version: 2 } }])
  })
})
