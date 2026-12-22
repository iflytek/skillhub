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
vi.mock('./organization-directory-workspace', () => ({
  OrganizationDirectoryWorkspace: ({ view, canPreauthorize }: { view: 'runs' | 'sources'; canPreauthorize: boolean }) => (
    <>
      <h2 tabIndex={-1}>{view === 'runs' ? 'Feishu run history' : 'Directory source management'}</h2>
      {view === 'sources' && canPreauthorize ? (
        <h2 tabIndex={-1} data-organization-first-login-heading>First-login management</h2>
      ) : null}
      {view === 'sources' ? <h3 id="namespace-entitlements-heading" tabIndex={-1}>Namespace mapping management</h3> : null}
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
const openEmployeeSignIn = /Open employee sign-in page/
const copyEmployeeSignIn = en.organizationOnboardingOverview.copyEmployeeSignIn
const connectionRow = (name: string) => within(overview().getByRole('heading', { name }).closest('li')!)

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

  it('offers a direct test sign-in action for an available connection', async () => {
    readOverview.mockResolvedValue({ login })
    await setup()

    await screen.findByRole('region', { name: en.organizations.enterpriseOverview })
    const link = await overview().findByRole('link', { name: en.organizationOnboardingOverview.testConnectionLogin })
    expect(link.getAttribute('href')).toContain('/login?organization=work-org')
  })
  it('opens the current organization’s default-team settings from the owner’s onboarding overview', async () => {
    readDetail.mockImplementation(async (id) => ({ id, displayName: 'Organization ' + id, roles: ['ORG_OWNER'], permissions: admin }))
    readOverview.mockResolvedValue({ login })
    const fetcher = vi.fn(async (_input: string) => Response.json({ code: 0, data: { enabled: false, policies: [] } }))
    vi.stubGlobal('fetch', fetcher)
    const { router } = await setup('alpha')

    await screen.findByRole('heading', { name: 'Default teams for new employees' })
    fireEvent.click(overview().getByTestId('organization-onboarding-default-teams'))
    const heading = await screen.findByRole('heading', { name: 'Default namespace enrollment' })
    expect(document.activeElement).toBe(heading)
    expect(router.state.location.search).toMatchObject({ section: 'namespace-enrollment' })
    expect(await screen.findByText(/New grants are disabled/)).toBeTruthy()
    expect(fetcher.mock.calls.map(([input]) => new URL(input, 'https://skillhub.example').pathname))
      .toEqual(['/api/v1/organizations/alpha/namespace-enrollment/policies'])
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
    expect(overview().getAllByText(/Not configured/)).toHaveLength(2)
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

  it('reports evidence separately and focuses each deep-linked management section', async () => {
    readOverview.mockResolvedValue({ login, directory, firstLogin, entitlements })
    const { history } = await setup()
    await screen.findByText('Awaiting an employee test sign-in')
    expect(connectionRow('Work accounts').getByText('Connection test for this version').nextElementSibling?.textContent).toBe('Passed')
    expect(overview().getByText('No successful enterprise sign-in recorded.')).toBeTruthy()
    expect(overview().getByText(/Directory members received/)).toBeTruthy()
    expect(overview().getByText('Awaiting first application')).toBeTruthy()
    expect(overview().getByText('Eligible to register: 2')).toBeTruthy()
    expect(overview().getByText('Awaiting first sign-in: 1')).toBeTruthy()

    for (const [label, view, title] of [
      ['View directory sources', 'directory', 'Directory source management'],
      [en.organizations.directoryRuns, 'feishu-history', 'Feishu run history'],
      ['Manage first-login registrations', 'employees', 'Directory employees'],
      ['View entitlement mappings', 'entitlements', 'Namespace mapping management'],
    ]) {
      const link = overview().getByRole('link', { name: label })
      expect(link.getAttribute('href')).toBe(`/dashboard/organizations/alpha?${view === 'employees' ? 'section=employees' : `section=identity&view=${view}`}`)
      fireEvent.click(link)
      const destination = await screen.findByRole('heading', { name: title })
      await waitFor(() => expect(document.activeElement).toBe(destination))
      act(() => history.back())
      await screen.findByRole('region', { name: en.organizations.enterpriseOverview })
      await overview().findByText('Eligible to register: 2')
    }
  })

  it.each([['LDAP', 'LDAP/AD'], ['CAS', 'CAS'], ['DINGTALK', 'DingTalk'], ['WECOM', 'WeCom']] as const)('shows an organization using only %s and links to connection management', async (protocol, label) => {
    readOverview.mockResolvedValue({ login: { ...login, connections: [{ ...connection, protocol }] } })
    await setup()

    const management = await screen.findByRole('link', { name: 'Login connections' })
    const row = connectionRow('Work accounts')
    expect(row.getByText(new RegExp(`${label} · Active · Available to employees`))).toBeTruthy()
    expect(row.getByText('Active version').nextElementSibling?.textContent).toBe('2')
    expect(row.getByText('Awaiting an employee test sign-in')).toBeTruthy()
    expect(overview().getByRole('link', { name: openEmployeeSignIn })).toBeTruthy()
    fireEvent.click(management)
    expect(await screen.findByRole('heading', { name: 'Login connection management' })).toBeTruthy()
  })

  it('reports each protocol’s availability, test result and sign-in history independently', async () => {
    const revisionLogin = '2026-11-24T12:00:00Z'
    readOverview.mockResolvedValue({ login: { ...login, connections: [
      { ...connection, lastSuccessfulLoginAt: date, activeRevisionLastSuccessfulLoginAt: revisionLogin },
      { ...connection, id: 'ldap', displayName: 'Directory accounts', protocol: 'LDAP', activeRevisionNumber: 3,
        lastSuccessfulLoginAt: date },
      { ...connection, id: 'cas', displayName: 'Campus accounts', protocol: 'CAS', publiclyAvailable: false,
        activeRevisionTested: false, activeProbeStatus: 'FAILED' },
      { ...connection, id: 'draft', displayName: 'Draft accounts', protocol: 'CAS', status: 'DRAFT', publiclyAvailable: false,
        activeRevisionNumber: undefined, activeRevisionTested: false, activeProbeStatus: 'UNTESTED' },
    ] } })
    await setup()
    await screen.findByRole('heading', { name: 'Work accounts' })

    const oidc = connectionRow('Work accounts')
    expect(oidc.getByText(/OIDC · Active · Available to employees/)).toBeTruthy()
    expect(oidc.getByText('Last successful sign-in on this version').nextElementSibling?.querySelector('time')?.dateTime).toBe(revisionLogin)
    expect(oidc.getByText('Last successful sign-in on this connection').nextElementSibling?.querySelector('time')?.dateTime).toBe(date)
    expect(oidc.queryByText('Awaiting an employee test sign-in')).toBeNull()

    const ldap = connectionRow('Directory accounts')
    expect(ldap.getByText('Active version').nextElementSibling?.textContent).toBe('3')
    expect(ldap.getByText('Awaiting an employee test sign-in')).toBeTruthy()
    expect(ldap.getByText('Last successful sign-in on this connection').nextElementSibling?.querySelector('time')?.dateTime).toBe(date)

    const cas = connectionRow('Campus accounts')
    expect(cas.getByText(/CAS · Active · Unavailable to employees/)).toBeTruthy()
    expect(cas.getByText('Connection test for this version').nextElementSibling?.textContent).toBe('Failed')
    expect(cas.getByText('No successful sign-in on this version')).toBeTruthy()

    const draft = connectionRow('Draft accounts')
    expect(draft.getByText('No active version')).toBeTruthy()
    expect(draft.queryByText('Connection test for this version')).toBeNull()
    expect(overview().getAllByRole('link', { name: openEmployeeSignIn })).toHaveLength(1)
  })

  it('waits for an independent LDAP sign-in on the current version even after a check, account link or previous login', async () => {
    const ldap = { ...connection, protocol: 'LDAP' as const, lastSuccessfulLoginAt: date }
    readOverview.mockResolvedValueOnce({ login: { ...login, connections: [ldap] } })
      .mockResolvedValueOnce({ login: { ...login, connections: [ldap] } })
      .mockResolvedValue({ login: { ...login, connections: [{ ...ldap, activeRevisionLastSuccessfulLoginAt: date }] } })
    await setup()
    expect(await screen.findByText(en.organizationOnboardingOverview.ldapTrialHelp)).toBeTruthy()
    const refresh = screen.getByRole<HTMLButtonElement>('button', { name: 'Refresh overview' })
    fireEvent.click(refresh)
    await waitFor(() => expect(readOverview).toHaveBeenCalledTimes(2))
    await waitFor(() => expect(refresh.disabled).toBe(false))
    expect(screen.getByText('Awaiting an employee test sign-in')).toBeTruthy()
    fireEvent.click(refresh)
    await waitFor(() => expect(screen.queryByText('Awaiting an employee test sign-in')).toBeNull())
    expect(screen.queryByText(en.organizationOnboardingOverview.ldapTrialHelp)).toBeNull()
    expect(connectionRow('Work accounts').getByText('Last successful sign-in on this version').nextElementSibling?.querySelector('time')?.dateTime).toBe(date)
  })

  it('guides a manager to review an untested active connection that employees cannot use', async () => {
    readOverview.mockResolvedValue({ login: { ...login, shareableOrganizationSlug: undefined, connections: [
      { ...connection, publiclyAvailable: false, activeRevisionTested: false, activeProbeStatus: 'UNTESTED' },
    ] } })
    await setup()
    const review = await screen.findByRole('link', { name: 'Review login connection setup' })
    expect(review.getAttribute('href')).toBe('/dashboard/organizations/alpha?section=identity&view=login')
    expect(connectionRow('Work accounts').getByText('Not tested')).toBeTruthy()
    expect(overview().queryByRole('link', { name: openEmployeeSignIn })).toBeNull()
    expect(overview().queryByRole('button', { name: copyEmployeeSignIn })).toBeNull()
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

  it('keeps connection evidence read-only and hides it entirely without view access', async () => {
    readDetail.mockImplementation(async (id) => ({ id, displayName: `Organization ${id}`, permissions: id === 'alpha'
      ? { canViewLoginConnections: true } : { canViewDirectoryConnections: true } }))
    readOverview.mockResolvedValue({ login, directory })
    const { router } = await setup()
    expect(await screen.findByText('Awaiting an employee test sign-in')).toBeTruthy()
    expect(overview().getByRole('link', { name: 'Login connections' })).toBeTruthy()
    expect(overview().queryByRole('link', { name: openEmployeeSignIn })).toBeNull()
    expect(overview().queryByRole('button', { name: copyEmployeeSignIn })).toBeNull()

    await act(() => router.navigate({ to: dashboardPath, params: { organizationId: 'beta' } }))
    expect(await screen.findByText(/Directory members received/)).toBeTruthy()
    expect(overview().queryByRole('heading', { name: 'Enterprise sign-in' })).toBeNull()
    expect(overview().queryByRole('link', { name: 'Login connections' })).toBeNull()
    expect(overview().queryByRole('link', { name: openEmployeeSignIn })).toBeNull()
    expect(overview().queryByRole('button', { name: copyEmployeeSignIn })).toBeNull()
  })

  it('keeps successful rows during a partial failure and retries the scoped summary', async () => {
    readOverview.mockResolvedValueOnce({ login, directory: { unavailable: true }, entitlements })
      .mockResolvedValue({ login, directory, entitlements })
    await setup()
    const retry = await screen.findByRole('button', { name: 'Retry Directory sources' })
    expect(overview().getByRole('alert').textContent).toBe('Could not load this section.')
    expect(overview().getByRole('link', { name: 'Login connections' })).toBeTruthy()
    expect(overview().getByText(/Engineering → Tooling/)).toBeTruthy()
    fireEvent.click(retry)
    expect(await overview().findByText(/Directory members received/)).toBeTruthy()
    expect(overview().queryByRole('alert')).toBeNull()
    expect(readOverview.mock.calls.map(([id]) => id)).toEqual(['alpha', 'alpha'])
  })

  it('offers a retry when sign-in evidence fails to load and preserves directory visibility', async () => {
    readOverview.mockResolvedValueOnce({ login: { unavailable: true }, directory })
      .mockResolvedValue({ login, directory })
    await setup()

    const retry = await screen.findByRole('button', { name: 'Retry Enterprise sign-in' })
    expect(overview().getByText(/Directory members received/)).toBeTruthy()
    expect(overview().queryByRole('link', { name: openEmployeeSignIn })).toBeNull()
    expect(overview().queryByRole('button', { name: copyEmployeeSignIn })).toBeNull()

    fireEvent.click(retry)
    expect(await screen.findByRole('link', { name: openEmployeeSignIn })).toBeTruthy()
    expect(overview().queryByRole('alert')).toBeNull()
  })

  it('shows newer Feishu run results after a manual refresh', async () => {
    readOverview.mockResolvedValueOnce({ directory }).mockResolvedValue({
      directory: { ...directory, sources: [directory.sources[0], { ...directory.sources[1], latestRunStatus: 'FAILED' }] },
    })
    await setup()
    expect(await screen.findByText(/Ready to apply/)).toBeTruthy()
    fireEvent.click(overview().getByRole('button', { name: 'Refresh overview' }))
    expect(await overview().findByText(/Failed/)).toBeTruthy()
    expect(overview().queryByText(/Ready to apply/)).toBeNull()
    expect(overview().getByRole('link', { name: en.organizations.directoryRuns })).toBeTruthy()
  })

  it('preserves paused login and successful application history and keeps pending registrations manageable', async () => {
    readOverview.mockResolvedValue({
      login: { ...login, shareableOrganizationSlug: undefined, connections: [
        { ...connection, status: 'SUSPENDED', publiclyAvailable: false, lastSuccessfulLoginAt: date },
      ] },
      firstLogin: { ...firstLogin, registrationEnabled: false, eligibleCount: 0 },
      entitlements: { ...entitlements, mappings: [{ ...mapping, manageable: false, lastAppliedAt: date }] },
    })
    await setup()
    expect(await screen.findByText(/Paused · Unavailable to employees/)).toBeTruthy()
    expect(connectionRow('Work accounts').getByText('No successful sign-in on this version')).toBeTruthy()
    expect(connectionRow('Work accounts').getByText('Last successful sign-in on this connection').nextElementSibling?.querySelector('time')?.dateTime)
      .toBe(date)
    expect(overview().getByText(/Last successful application/).querySelector('time')?.dateTime).toBe(date)
    expect(overview().getByText('Latest run: Ready to apply')).toBeTruthy()
    expect(overview().getByText('Awaiting first sign-in: 1')).toBeTruthy()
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
    expect(overview().getByText('Latest run: Changes pending preview')).toBeTruthy()
    expect(overview().queryByText(/Last successful application/)?.querySelector('time')?.dateTime).toBe(lastAppliedAt)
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
