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
const admin: OrganizationDetail['permissions'] = {
  canViewLoginConnections: true,
  canViewDirectoryConnections: true,
  canManageDirectoryConnections: true,
  canManageLoginConnections: true,
}
const dashboardPath = '/dashboard/organizations/$organizationId' as const
const date = '2026-11-26T12:00:00Z'
const login = {
  unavailable: false, available: true, canManage: true, canRotateSecrets: true,
  connections: [{ id: 'primary', displayName: 'Work accounts', status: 'ACTIVE', activeRevisionTested: true }],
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

async function setup(organizationId = 'alpha') {
  await translations.init({ lng: 'en', fallbackLng: false, resources: { en: { translation: en } } })
  const root = createRootRoute()
  const route = createRoute({
    getParentRoute: () => root,
    path: dashboardPath,
    beforeLoad: () => ({ user: { userId: 'viewer' } }),
    validateSearch: (search: OrganizationDetailSearch) => search,
    component: OrganizationMembersPage,
  })
  const history = createMemoryHistory({ initialEntries: [`/dashboard/organizations/${organizationId}`] })
  const router = createRouter({ routeTree: root.addChildren([route]), history })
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
  readEmployees.mockReset().mockResolvedValue({ items: [], total: 0, page: 0, size: 20 })
  readDetail.mockReset().mockImplementation(async (id) => ({ id, displayName: `Organization ${id}`, permissions: admin }))
})

afterEach(() => {
  cleanup()
  client?.clear()
  vi.unstubAllGlobals()
})

const overview = () => within(screen.getByRole('region', { name: 'Enterprise onboarding' }))

describe('Enterprise onboarding overview', () => {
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
    const empty = { login: { ...login, connections: [] }, directory: { ...directory, sources: [] } }
    readOverview.mockImplementationOnce(() => new Promise((resolve) => { respond = resolve })).mockResolvedValue({ login })
    const { history } = await setup()

    await screen.findByRole('region', { name: 'Enterprise onboarding' })
    expect(overview().getByRole('status').textContent).toBe(en.organizations.loading)
    expect(overview().queryByText(en.organizationConnections.empty)).toBeNull()
    respond(empty)

    const next = await overview().findByRole('link', { name: 'Set up enterprise sign-in' })
    expect(overview().getAllByText(/Not configured/)).toHaveLength(2)
    expect(next.getAttribute('href')).toBe('/dashboard/organizations/alpha?section=identity&view=login')
    next.focus()
    fireEvent.click(next)
    const destination = await screen.findByRole('heading', { name: 'Login connection management' })
    await waitFor(() => expect(document.activeElement).toBe(destination))

    act(() => history.back())
    const returned = await screen.findByRole('region', { name: 'Enterprise onboarding' })
    await within(returned).findByText('Work accounts')
    expect(history.location.pathname).toBe('/dashboard/organizations/alpha')
    expect(document.activeElement).toBe(screen.getByRole('link', { name: en.organizations.overview }))
    expect(readOverview).toHaveBeenCalledTimes(2)
  })

  it('reports evidence separately and focuses each deep-linked management section', async () => {
    readOverview.mockResolvedValue({ login, directory, firstLogin, entitlements })
    const { history } = await setup()
    await screen.findByText('Active version passed its connection test.')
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
      await screen.findByRole('region', { name: 'Enterprise onboarding' })
      await overview().findByText('Eligible to register: 2')
    }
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
      login: { ...login, available: false, connections: [{ ...login.connections[0], status: 'SUSPENDED', lastSuccessfulLoginAt: date }] },
      firstLogin: { ...firstLogin, registrationEnabled: false, eligibleCount: 0 },
      entitlements: { ...entitlements, mappings: [{ ...mapping, manageable: false, lastAppliedAt: date }] },
    })
    await setup()
    expect(await screen.findByText(/Paused/)).toBeTruthy()
    expect(overview().getByText('Enterprise sign-in is unavailable for this organization.')).toBeTruthy()
    expect(overview().getByText(/Last successful sign-in on this connection/).querySelector('time')?.dateTime).toBe(date)
    expect(overview().getByText(/Last successful application/).querySelector('time')?.dateTime).toBe(date)
    expect(overview().getByText('Latest run: Ready to apply')).toBeTruthy()
    expect(overview().getByText('Awaiting first sign-in: 1')).toBeTruthy()
    expect(overview().getByRole('link', { name: 'Manage first-login registrations' })).toBeTruthy()
    expect(overview().queryByText('Next step')).toBeNull()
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
    readOverview.mockResolvedValueOnce({ login: { ...login, available: false, canManage: false } })
      .mockResolvedValue({ login: { ...login, canManage: false, canRotateSecrets: false }, entitlements: {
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
    readOverview.mockResolvedValue({ login: { ...login, available: false, connections: [] } })
    await setup()
    expect(await screen.findByRole('link', { name: 'Configure login connections' })).toBeTruthy()
    expect(overview().getByText('Enterprise sign-in is unavailable for this organization.')).toBeTruthy()
  })

  it('never replaces the current organization with a late summary from the previous organization', async () => {
    let finishAlpha!: (response: OrganizationOnboardingOverviewResponse) => void
    readOverview.mockImplementation((id) => id === 'alpha'
      ? new Promise((resolve) => { finishAlpha = resolve })
      : Promise.resolve({ login: { ...login, connections: [{ ...login.connections[0], displayName: 'Beta sign-in' }] } }))
    const { router } = await setup()
    await waitFor(() => expect(readOverview).toHaveBeenCalledTimes(1))
    await act(() => router.navigate({ to: dashboardPath, params: { organizationId: 'beta' } }))
    await screen.findByText('Beta sign-in')
    await act(async () => { finishAlpha({ login }) })
    expect(screen.queryByText('Work accounts')).toBeNull()
    expect(overview().getByRole('link', { name: 'Login connections' }).getAttribute('href'))
      .toBe('/dashboard/organizations/beta?section=identity&view=login')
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
