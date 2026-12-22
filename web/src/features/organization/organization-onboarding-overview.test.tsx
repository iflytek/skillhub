// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createMemoryHistory, createRootRoute, createRoute, createRouter, RouterProvider } from '@tanstack/react-router'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, organizationApi, organizationDirectoryEmployeeApi, type OrganizationDetail, type OrganizationOnboardingOverviewResponse } from '@/api/client'
import type { OrganizationDetailSearch } from '@/app/router'
import en from '@/i18n/locales/en.json'
import { OrganizationMembersPage } from '@/pages/dashboard/organizations'
import * as clipboard from '@/shared/lib/clipboard'

vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: { userId: 'viewer' } }) }))
vi.mock('./organization-login-connections', () => ({
  OrganizationLoginConnections: () => <h2 tabIndex={-1}>Login connection management</h2>,
}))
vi.mock('./organization-oidc-preauthorizations', () => ({
  OrganizationOidcPreauthorizations: () => (
    <h2 tabIndex={-1} data-organization-first-login-heading>First-login management</h2>
  ),
}))
vi.mock('./organization-directory-workspace', () => ({
  OrganizationDirectoryWorkspace: ({ view, subview = 'sources', canManageEnrollment }: {
    view: 'runs' | 'sources'
    subview?: 'sources' | 'entitlements'
    canManageEnrollment?: boolean
  }) => (
    <>
      {subview === 'entitlements' ? (
        <>
          <h2 id="namespace-entitlements-heading" tabIndex={-1}>Namespace mapping management</h2>
          {canManageEnrollment ? <h2 tabIndex={-1}>Default namespace enrollment</h2> : null}
        </>
      ) : <h2 tabIndex={-1}>{view === 'runs' ? 'Feishu run history' : 'Directory source management'}</h2>}
    </>
  ),
}))

const readOverview = vi.spyOn(organizationApi, 'onboardingOverview')
const readDetail = vi.spyOn(organizationApi, 'get')
const readEmployees = vi.spyOn(organizationDirectoryEmployeeApi, 'list')
const copyToClipboard = vi.spyOn(clipboard, 'copyToClipboard')
const admin: OrganizationDetail['permissions'] = {
  canViewLoginConnections: true,
  canViewDirectoryConnections: true,
  canManageDirectoryConnections: true,
  canManageLoginConnections: true,
}
const dashboardPath = '/dashboard/organizations/$organizationId' as const
const date = '2026-11-26T12:00:00Z'
const connection = {
  id: 'primary', displayName: 'Work accounts', protocol: 'OIDC', status: 'ACTIVE', publiclyAvailable: true,
  activeRevisionNumber: 2, activeRevisionTested: true, activeProbeStatus: 'SUCCEEDED',
} as const
const login = {
  unavailable: false, available: true, canManage: true, canRotateSecrets: true,
  shareableOrganizationSlug: 'work-org', connections: [connection],
} satisfies NonNullable<OrganizationOnboardingOverviewResponse['login']>
const directory = {
  unavailable: false, scimEnabled: true, feishuEnabled: true, canManage: true,
  canRotateSecrets: true,
  sources: [
    { id: 'scim', protocol: 'SCIM_2_0', status: 'ACTIVE', hasReceivedMembers: true },
    { id: 'feishu', protocol: 'FEISHU', status: 'ACTIVE', latestRunStatus: 'READY', latestRunAt: date },
  ],
} satisfies NonNullable<OrganizationOnboardingOverviewResponse['directory']>
const mapping = {
  id: 'mapping', status: 'ACTIVE', groupDisplayName: 'Engineering', namespaceDisplayName: 'Tooling',
  namespaceSlug: 'tooling', latestRunStatus: 'PREVIEWED', manageable: true,
} satisfies NonNullable<NonNullable<OrganizationOnboardingOverviewResponse['entitlements']>['mappings']>[number]
const entitlements = { unavailable: false, canManage: true, mappings: [mapping] }
const firstLogin = { unavailable: false, registrationEnabled: true, eligibleCount: 2, pendingCount: 1 }
let client: QueryClient
const translations = createInstance()

async function setup(organizationId = 'alpha', basepath = '/') {
  await translations.init({ lng: 'en', fallbackLng: false, resources: { en: { translation: en } } })
  const root = createRootRoute()
  const route = createRoute({
    getParentRoute: () => root,
    path: dashboardPath,
    beforeLoad: () => ({ user: { userId: 'viewer' } }),
    validateSearch: (search: OrganizationDetailSearch) => search,
    component: OrganizationMembersPage,
  })
  const loginRoute = createRoute({ getParentRoute: () => root, path: '/login' })
  const history = createMemoryHistory({ initialEntries: [`${basepath.replace(/\/$/, '')}/dashboard/organizations/${organizationId}`] })
  const router = createRouter({ routeTree: root.addChildren([route, loginRoute]), history, basepath })
  await router.load()
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <I18nextProvider i18n={translations}>
      <QueryClientProvider client={client}><RouterProvider router={router} /></QueryClientProvider>
    </I18nextProvider>,
  )
  return { history, router }
}

beforeEach(() => {
  readOverview.mockReset()
  copyToClipboard.mockReset().mockResolvedValue(undefined)
  readEmployees.mockReset().mockResolvedValue({ items: [], total: 0, page: 0, size: 20 })
  readDetail.mockReset().mockImplementation(async (id) => ({ id, displayName: `Organization ${id}`, permissions: admin }))
})

afterEach(() => {
  cleanup()
  client?.clear()
  vi.unstubAllGlobals()
})

const overview = () => within(screen.getByRole('region', { name: en.organizations.enterpriseOverview }))
const openEmployeeSignIn = new RegExp(en.organizationOnboardingOverview.openEmployeeSignIn)
const copyEmployeeSignIn = en.organizationOnboardingOverview.copyEmployeeSignIn

describe('Enterprise onboarding overview', () => {
  it('shows the connection impact summary from current mappings, members and policy', async () => {
    readOverview.mockResolvedValue({
      login, domains: { unavailable: false, enabledCount: 1 }, directory, firstLogin, entitlements,
      policy: { state: 'REQUIRED', required: true, version: 1 },
    })
    await setup()
    await screen.findByRole('region', { name: en.organizations.enterpriseOverview })

    const note = await overview().findByRole('note')
    expect(note.textContent).toContain(en.organizationOnboardingOverview.connectionImpactTitle)
    expect(note.textContent).toContain('1 team namespaces')
    expect(note.textContent).toContain('1 entitlement mappings')
    expect(note.textContent).toContain('2 registered members')
    expect(note.textContent).toContain(en.organizationLoginPolicy.state.REQUIRED)
  })

  it('offers one test sign-in entry and keeps connections compact', async () => {
    readOverview.mockResolvedValue({ login: { ...login, connections: [
      connection,
      { ...connection, id: 'draft', displayName: 'Draft accounts', status: 'DRAFT', publiclyAvailable: false },
    ] } })
    await setup()
    await screen.findByText('Work accounts')
    expect(overview().getByText('Draft accounts')).toBeTruthy()
    const link = overview().getByRole('link', { name: openEmployeeSignIn })
    expect(link.getAttribute('href')).toContain('/login?organization=work-org')
    expect(overview().getAllByRole('link', { name: openEmployeeSignIn })).toHaveLength(1)
  })

  it('opens the owner default-team settings in the directory access view', async () => {
    readDetail.mockImplementation(async (id) => ({ id, displayName: 'Organization ' + id, roles: ['ORG_OWNER'], permissions: admin }))
    readOverview.mockResolvedValue({ login })
    const { router } = await setup('alpha')
    await screen.findByRole('heading', { name: 'Default teams for new employees' })
    fireEvent.click(overview().getByTestId('organization-onboarding-default-teams'))
    expect(router.state.location.search).toMatchObject({ section: 'identity', view: 'entitlements' })
    expect(await screen.findByRole('heading', { name: 'Default namespace enrollment' })).toBeTruthy()
  })

  it('omits the default-team entry for an onboarding administrator without the organization-owner role', async () => {
    readOverview.mockResolvedValue({ login })
    await setup()
    await screen.findByText('Work accounts')
    expect(overview().queryByTestId('organization-onboarding-default-teams')).toBeNull()
  })

  it('distinguishes loading and empty setup, prioritizes login, and refreshes after browser Back', async () => {
    let respond!: (response: OrganizationOnboardingOverviewResponse) => void
    const empty = { login: { ...login, shareableOrganizationSlug: undefined, connections: [] }, directory: { ...directory, sources: [] } }
    readOverview.mockImplementationOnce(() => new Promise((resolve) => { respond = resolve })).mockResolvedValue({ login })
    const { history } = await setup()
    await screen.findByRole('region', { name: en.organizations.enterpriseOverview })
    expect(overview().getByRole('status').textContent).toBe(en.organizations.loading)
    expect(overview().queryByText(en.organizationConnections.empty)).toBeNull()
    respond(empty)

    const next = await overview().findByRole('link', { name: 'Set up enterprise sign-in' })
    expect(overview().getByText('0 active of 0 sources')).toBeTruthy()
    expect(overview().queryByRole('link', { name: openEmployeeSignIn })).toBeNull()
    expect(next.getAttribute('href')).toBe('/dashboard/organizations/alpha?section=identity&view=login')
    next.focus()
    fireEvent.click(next)
    const destination = await screen.findByRole('heading', { name: 'Login connection management' })
    await waitFor(() => expect(document.activeElement).toBe(destination))

    act(() => history.back())
    const returned = await screen.findByRole('region', { name: en.organizations.enterpriseOverview })
    await within(returned).findByText('Work accounts')
    expect(history.location.pathname).toBe('/dashboard/organizations/alpha')
    expect(document.activeElement).toBe(screen.getByRole('link', { name: en.organizations.overview }))
    expect(readOverview).toHaveBeenCalledTimes(2)
  })

  it('keeps compact management links and focuses each deep-linked section', async () => {
    readOverview.mockResolvedValue({ login, directory, firstLogin, entitlements })
    const { history } = await setup()
    await screen.findByText('Work accounts')
    expect(overview().queryByText('Directory members received')).toBeNull()
    expect(overview().getByText('2 active of 2 sources')).toBeTruthy()
    expect(overview().getByText('1 entitlement mappings configured')).toBeTruthy()

    for (const [label, search, title] of [
      ['View directory sources', 'section=identity&view=directory', 'Directory source management'],
      [en.organizations.directoryRuns, 'section=identity&view=feishu-history', 'Feishu run history'],
      ['Manage first-login registrations', 'section=identity&view=first-login', 'First-login management'],
      ['View entitlement mappings', 'section=identity&view=entitlements', 'Namespace mapping management'],
    ] as const) {
      const link = overview().getByRole('link', { name: label })
      expect(link.getAttribute('href')).toBe(`/dashboard/organizations/alpha?${search}`)
      fireEvent.click(link)
      const destination = await screen.findByRole('heading', { name: title })
      await waitFor(() => expect(document.activeElement).toBe(destination))
      act(() => history.back())
      await screen.findByRole('region', { name: en.organizations.enterpriseOverview })
      await overview().findByText('2 active of 2 sources')
    }
  })

  it.each(['LDAP', 'CAS', 'DINGTALK', 'WECOM'] as const)('shows an organization using only %s and links to connection management', async (protocol) => {
    readOverview.mockResolvedValue({ login: { ...login, connections: [{ ...connection, protocol }] } })
    await setup()
    const management = await screen.findByRole('link', { name: 'Login connections' })
    expect(overview().getByText('Work accounts')).toBeTruthy()
    expect(overview().getByRole('link', { name: openEmployeeSignIn })).toBeTruthy()
    fireEvent.click(management)
    expect(await screen.findByRole('heading', { name: 'Login connection management' })).toBeTruthy()
  })

  it('keeps compact connection health independent per protocol', async () => {
    readOverview.mockResolvedValue({ login: { ...login, connections: [
      { ...connection, activeRevisionLastSuccessfulLoginAt: date },
      { ...connection, id: 'ldap', displayName: 'Directory accounts', protocol: 'LDAP', activeRevisionNumber: 3 },
      { ...connection, id: 'cas', displayName: 'Campus accounts', protocol: 'CAS', publiclyAvailable: false,
        activeRevisionTested: false, activeProbeStatus: 'FAILED' },
      { ...connection, id: 'draft', displayName: 'Draft accounts', protocol: 'CAS', status: 'DRAFT', publiclyAvailable: false,
        activeRevisionNumber: undefined, activeRevisionTested: false, activeProbeStatus: 'UNTESTED' },
    ] } })
    await setup()
    await screen.findByText('Work accounts')
    expect(overview().getByText('Directory accounts')).toBeTruthy()
    expect(overview().getByText('Campus accounts')).toBeTruthy()
    expect(overview().getByText('Draft accounts')).toBeTruthy()
    expect(overview().getAllByRole('link', { name: openEmployeeSignIn })).toHaveLength(1)
  })

  it.each(['/', '/skillhub/'])('opens and copies the same stable organization URL at base path %s', async (basepath) => {
    readOverview.mockResolvedValue({ login: { ...login, shareableOrganizationSlug: '123' } })
    await setup('alpha', basepath)
    const link = await screen.findByRole('link', {
      name: en.organizationOnboardingOverview.openEmployeeSignIn,
      description: en.organizationOnboardingOverview.opensInNewTab,
    })
    const href = `${basepath}login?organization=123`
    expect(link.getAttribute('href')).toBe(href)
    expect(link.getAttribute('target')).toBe('_blank')
    expect(link.getAttribute('rel')).toContain('noopener')

    const copy = overview().getByRole('button', { name: copyEmployeeSignIn })
    copy.focus()
    fireEvent.click(copy)
    expect(await overview().findByText('Organization sign-in link copied.')).toBe(overview().getByRole('status').firstElementChild)
    expect(copyToClipboard).toHaveBeenCalledWith(new URL(href, window.location.origin).href)
    expect(document.activeElement).toBe(copy)
  })

  it('announces clipboard failure, leaves the link available and allows retry', async () => {
    readOverview.mockResolvedValue({ login })
    copyToClipboard.mockRejectedValueOnce(new Error('Clipboard denied'))
    await setup()
    const copy = await screen.findByRole('button', { name: copyEmployeeSignIn })
    fireEvent.click(copy)
    expect((await overview().findByRole('alert')).textContent).toBe(en.organizationOnboardingOverview.employeeSignInCopyFailed)
    expect(overview().getByRole('link', { name: openEmployeeSignIn })).toBeTruthy()
    fireEvent.click(copy)
    expect(await overview().findByText('Organization sign-in link copied.')).toBeTruthy()
    expect(overview().queryByRole('alert')).toBeNull()
  })

  it('keeps summary rows read-only and hides sections without view access', async () => {
    readDetail.mockImplementation(async (id) => ({ id, displayName: `Organization ${id}`, permissions: id === 'alpha'
      ? { canViewLoginConnections: true } : { canViewDirectoryConnections: true } }))
    readOverview.mockResolvedValue({ login, directory })
    const { router } = await setup()
    expect(await screen.findByText('Work accounts')).toBeTruthy()
    expect(overview().getByRole('link', { name: 'Login connections' })).toBeTruthy()
    expect(overview().queryByRole('link', { name: openEmployeeSignIn })).toBeNull()

    await act(() => router.navigate({ to: dashboardPath, params: { organizationId: 'beta' } }))
    const beta = within(await screen.findByRole('region', { name: en.organizations.enterpriseOverview }))
    expect(await beta.findByText('2 active of 2 sources')).toBeTruthy()
    expect(beta.queryByRole('heading', { name: 'Enterprise sign-in' })).toBeNull()
    expect(beta.queryByRole('link', { name: 'Login connections' })).toBeNull()
  })

  it('keeps successful rows during a partial failure and retries the scoped summary', async () => {
    readOverview.mockResolvedValueOnce({ login, directory: { unavailable: true }, entitlements })
      .mockResolvedValue({ login, directory, entitlements })
    await setup()
    const retry = await screen.findByRole('button', { name: 'Retry Directory sources' })
    expect(overview().getByRole('alert').textContent).toBe('Could not load this section.')
    expect(overview().getByRole('link', { name: 'Login connections' })).toBeTruthy()
    expect(overview().getByText('1 entitlement mappings configured')).toBeTruthy()
    fireEvent.click(retry)
    expect(await overview().findByText('2 active of 2 sources')).toBeTruthy()
    expect(overview().queryByRole('alert')).toBeNull()
    expect(readOverview.mock.calls.map(([id]) => id)).toEqual(['alpha', 'alpha'])
  })

  it('offers a retry when sign-in evidence fails to load and preserves directory visibility', async () => {
    readOverview.mockResolvedValueOnce({ login: { unavailable: true }, directory })
      .mockResolvedValue({ login, directory })
    await setup()
    const retry = await screen.findByRole('button', { name: 'Retry Enterprise sign-in' })
    expect(overview().getByText('2 active of 2 sources')).toBeTruthy()
    expect(overview().queryByRole('link', { name: openEmployeeSignIn })).toBeNull()
    fireEvent.click(retry)
    expect(await screen.findByRole('link', { name: openEmployeeSignIn })).toBeTruthy()
    expect(overview().queryByRole('alert')).toBeNull()
  })

  it('refreshes directory source counts from the manual refresh action', async () => {
    readOverview.mockResolvedValueOnce({ directory }).mockResolvedValue({
      directory: { ...directory, sources: [directory.sources[0], { ...directory.sources[1], status: 'DISABLED' }] },
    })
    await setup()
    await screen.findByRole('region', { name: en.organizations.enterpriseOverview })
    expect(await overview().findByText('2 active of 2 sources')).toBeTruthy()
    fireEvent.click(overview().getByRole('button', { name: 'Refresh overview' }))
    expect(await overview().findByText('1 active of 2 sources')).toBeTruthy()
    expect(overview().getByRole('link', { name: en.organizations.directoryRuns })).toBeTruthy()
  })

  it('keeps first-login and entitlement summaries manageable', async () => {
    readOverview.mockResolvedValue({
      login: { ...login, shareableOrganizationSlug: undefined, connections: [
        { ...connection, status: 'SUSPENDED', publiclyAvailable: false },
      ] },
      firstLogin,
      entitlements,
    })
    await setup()
    await screen.findByText('Work accounts')
    expect(overview().getByText('Eligible to register: 2')).toBeTruthy()
    expect(overview().getByText('Awaiting first sign-in: 1')).toBeTruthy()
    expect(overview().getByText('1 entitlement mappings configured')).toBeTruthy()
    expect(overview().getByRole('link', { name: 'Manage first-login registrations' })).toBeTruthy()
    expect(overview().getByRole('link', { name: 'Review login connection setup' })).toBeTruthy()
    expect(overview().queryByRole('link', { name: openEmployeeSignIn })).toBeNull()
  })

  it.each([undefined, date])('guides an administrator to re-preview a pending mapping with last application %s', async (lastAppliedAt) => {
    readOverview.mockResolvedValue({
      entitlements: { ...entitlements, mappings: [{ ...mapping, latestRunStatus: 'PENDING_APPLY', lastAppliedAt }] },
    })
    await setup()
    const next = await screen.findByRole('link', { name: en.organizationOnboardingOverview.reviewMappings })
    expect(next.getAttribute('href')).toBe('/dashboard/organizations/alpha?section=identity&view=entitlements')
    expect(overview().getByText('1 entitlement mappings configured')).toBeTruthy()
  })

  it('separates a secret administrator from an auditor and does not guide either to writes they cannot perform', async () => {
    readDetail.mockResolvedValueOnce({ id: 'alpha', permissions: { canViewLoginConnections: true, canRotateLoginSecrets: true } })
      .mockResolvedValue({ id: 'beta', permissions: { canViewLoginConnections: true, canViewDirectoryConnections: true } })
    readOverview.mockResolvedValueOnce({ login: { ...login, available: false, canManage: false,
      shareableOrganizationSlug: undefined, connections: [{ ...connection, publiclyAvailable: false }] } })
      .mockResolvedValue({ login: { ...login, canManage: false, canRotateSecrets: false, shareableOrganizationSlug: undefined }, entitlements: {
        ...entitlements, canManage: false, mappings: [{ ...mapping, manageable: false }],
      } })
    const { router } = await setup()
    expect(await screen.findByRole('link', { name: 'Login connections and secrets' })).toBeTruthy()
    expect(overview().getByText('Enterprise sign-in is unavailable for this organization.')).toBeTruthy()
    expect(overview().queryByText('Next step')).toBeNull()
    expect(overview().queryByRole('link', { name: 'Manage first-login registrations' })).toBeNull()

    await act(() => router.navigate({ to: dashboardPath, params: { organizationId: 'beta' } }))
    await screen.findByRole('link', { name: 'View entitlement mappings' })
    expect(overview().getByRole('link', { name: 'Login connections' })).toBeTruthy()
    expect(overview().queryByRole('link', { name: 'Login connections and secrets' })).toBeNull()
    expect(overview().queryByText('Next step')).toBeNull()
  })

  it('guides an identity administrator to configure connections while rollout is off', async () => {
    readOverview.mockResolvedValue({ login: { ...login, available: false, shareableOrganizationSlug: undefined, connections: [] } })
    await setup()
    expect(await screen.findByRole('link', { name: 'Configure login connections' })).toBeTruthy()
    expect(overview().getByText('Enterprise sign-in is unavailable for this organization.')).toBeTruthy()
    expect(overview().getByText(en.organizationOnboardingOverview.loginUnavailableHelp)).toBeTruthy()
  })

  it('never replaces the current organization with a late summary from the previous organization', async () => {
    let finishAlpha!: (response: OrganizationOnboardingOverviewResponse) => void
    readOverview.mockImplementation((id) => id === 'alpha'
      ? new Promise((resolve) => { finishAlpha = resolve })
      : Promise.resolve({ login: { ...login, shareableOrganizationSlug: 'beta-org', connections: [{ ...connection, displayName: 'Beta sign-in' }] } }))
    const { router } = await setup()
    await waitFor(() => expect(readOverview).toHaveBeenCalledTimes(1))
    await act(() => router.navigate({ to: dashboardPath, params: { organizationId: 'beta' } }))
    await screen.findByText('Beta sign-in')
    await act(async () => { finishAlpha({ login }) })
    expect(screen.queryByText('Work accounts')).toBeNull()
    expect(overview().getByRole('link', { name: 'Login connections' }).getAttribute('href'))
      .toBe('/dashboard/organizations/beta?section=identity&view=login')
    expect(overview().getByRole('link', { name: openEmployeeSignIn }).getAttribute('href')).toBe('/login?organization=beta-org')
  })

  it('distinguishes access denied from a retryable aggregate error', async () => {
    readOverview.mockRejectedValueOnce(new Error('unavailable')).mockRejectedValue(new ApiError('internal details', 403))
    await setup()
    const retry = await screen.findByRole('button', { name: en.organizations.retry })
    expect(overview().getByRole('alert').textContent).toBe('Could not load the onboarding overview.')
    fireEvent.click(retry)
    expect(await overview().findByText(en.organizations.noSectionAccess)).toBeTruthy()
    expect(overview().queryByRole('button', { name: en.organizations.retry })).toBeNull()
    expect(overview().queryByText('internal details')).toBeNull()
  })
})
