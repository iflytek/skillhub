// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createMemoryHistory, createRootRoute, createRoute, createRouter, RouterProvider } from '@tanstack/react-router'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  ApiError, organizationConnectionApi, organizationDirectoryEmployeeApi, organizationOidcPreauthorizationApi, organizationLdapDirectoryApi,
  type OrganizationDirectoryEmployee, type OrganizationDirectoryEmployeeAccess,
} from '@/api/client'
import type { OrganizationDetailSearch } from '@/app/router'
import en from '@/i18n/locales/en.json'
import { OrganizationDirectoryEmployees } from './organization-directory-employees'
import { directoryEmployeeAccessKey, directoryEmployeeKey, directoryEmployeeListKey } from './organization-directory-employee-queries'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'

const scope = { viewerId: 'viewer-a', organizationId: 'org-a' }
const alice = {
  membershipId: 'member-a', displayName: 'Alice Directory', source: 'SCIM_2_0', membershipStatus: 'PROVISIONED',
  oidcLinked: false, registrationAllowed: true, directoryConnectionId: 'source-a',
} satisfies OrganizationDirectoryEmployee
const access = {
  groups: [{ id: 'group-a', displayName: 'Engineers', source: 'SCIM_2_0' }],
  groupsUnavailable: false,
  namespacesUnavailable: false,
  namespaces: [{
    namespaceSlug: 'team-a', namespaceDisplayName: 'Team A', canManageOwnership: true, manualRole: 'ADMIN', effectiveRole: 'ADMIN',
    directory: [{
      mappingId: 'mapping-a', groupDisplayName: 'Previous group', mappingStatus: 'ACTIVE', role: 'MEMBER',
      grantStatus: 'ACTIVE', grantedRole: 'MEMBER', currentGroupMember: false, latestRunId: 'run-a', latestRunStatus: 'PREVIEWED',
      pendingAction: 'REMOVE', canManage: true,
    }],
  }],
} satisfies OrganizationDirectoryEmployeeAccess
const list = vi.spyOn(organizationDirectoryEmployeeApi, 'list')
const ldap = vi.spyOn(organizationLdapDirectoryApi, 'list')
const readIdentity = vi.spyOn(organizationDirectoryEmployeeApi, 'get')
const readAccess = vi.spyOn(organizationDirectoryEmployeeApi, 'access')
const withdraw = vi.spyOn(organizationOidcPreauthorizationApi, 'withdraw')
const register = vi.spyOn(organizationOidcPreauthorizationApi, 'register')
const listConnections = vi.spyOn(organizationConnectionApi, 'list')
const readConnection = vi.spyOn(organizationConnectionApi, 'get')
let client: QueryClient

async function openWorkspace(entry: string, canPreauthorize = true) {
  const translations = createInstance()
  await translations.init({ lng: 'en', fallbackLng: false, resources: { en: { translation: en } } })
  const root = createRootRoute()
  const route = createRoute({
    getParentRoute: () => root,
    path: '/dashboard/organizations/$organizationId',
    validateSearch: (search: OrganizationDetailSearch) => search,
    component: function Workspace() {
      const { organizationId } = route.useParams()
      const search = route.useSearch()
      return <OrganizationDirectoryEmployees key={organizationId} viewerId={scope.viewerId} organizationId={organizationId}
        search={search} canPreauthorize={canPreauthorize} canViewDirectory />
    },
  })
  const namespaceMembers = createRoute({
    getParentRoute: () => root, path: '/dashboard/namespaces/$slug/members',
    validateSearch: (search: { view?: string }) => search,
  })
  const history = createMemoryHistory({ initialEntries: [`/dashboard/organizations/${entry}`] })
  const router = createRouter({ routeTree: root.addChildren([route, namespaceMembers]), history })
  render(<I18nextProvider i18n={translations}><QueryClientProvider client={client}><RouterProvider router={router} /></QueryClientProvider></I18nextProvider>)
  return history
}

const missingMethods = (['scrollIntoView', 'hasPointerCapture', 'releasePointerCapture'] as const)
  .filter((name) => typeof Element.prototype[name] !== 'function')
beforeAll(() => {
  for (const name of missingMethods) Object.defineProperty(Element.prototype, name, { configurable: true, value: () => false })
})
afterAll(() => {
  for (const name of missingMethods) Reflect.deleteProperty(Element.prototype, name)
})

beforeEach(() => {
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  list.mockReset().mockResolvedValue({ items: [alice], total: 61, page: 0, size: 20 })
  ldap.mockReset().mockResolvedValue({ enabled: false, sources: [] })
  readIdentity.mockReset().mockResolvedValue(alice)
  readAccess.mockReset().mockResolvedValue(access)
  withdraw.mockReset().mockResolvedValue(undefined)
  register.mockReset()
  listConnections.mockReset()
  readConnection.mockReset()
})

afterEach(() => {
  cleanup()
  client.clear()
})

describe('directory employee workspace', () => {
  it('offers batch registration from the list only for a paired active source', async () => {
    ldap.mockResolvedValue({ enabled: true, canRegister: true, sources: [{ id: 'directory', version: 1, status: 'ACTIVE', loginConnectionId: 'login' }] })
    list.mockResolvedValue({ items: [{ ...alice, source: 'LDAP' }], total: 1 })
    await openWorkspace('org-a?section=employees')
    expect(await screen.findByRole('button', { name: en.ldapSync.register })).toBeTruthy()
    expect(await screen.findByText(en.ldapSync.managed)).toBeTruthy()
  })
  it('keeps a search and page in the same-organization deep link and on return', async () => {
    const history = await openWorkspace('org-a?section=employees&q=Alice&page=2&fromMembers=true&memberPage=3')
    const row = await screen.findByRole('link', { name: /Alice Directory/ })
    expect(row.textContent).toContain('Ready to register')
    expect(list).toHaveBeenLastCalledWith('org-a', 2, 20, 'Alice', expect.any(AbortSignal))
    expect(document.activeElement).toBe(screen.getByRole('heading', { name: 'Directory employees' }))
    fireEvent.click(row)
    await screen.findByRole('heading', { name: 'Directory employee' })
    expect(history.location.pathname).toBe('/dashboard/organizations/org-a')
    expect(new URLSearchParams(history.location.search).get('membershipId')).toBe('member-a')
    const back = screen.getByRole('link', { name: 'Back to directory employees' })
    const search = new URL(back.getAttribute('href') ?? '', 'http://example.test').searchParams
    expect(Object.fromEntries(search)).toEqual({ section: 'employees', fromMembers: 'true', memberPage: '3', q: 'Alice', page: '2' })
    fireEvent.click(back)
    await screen.findByRole('link', { name: /Alice Directory/ })
    expect(screen.getByRole('searchbox', { name: 'Employee name' }).getAttribute('value')).toBe('Alice')
    expect(screen.getByRole('link', { name: 'Back to members' }).getAttribute('href')).toContain('section=members&page=3')
  })

  it('offers the legacy registration screen when the employee API is unavailable', async () => {
    list.mockRejectedValueOnce(new ApiError('not deployed', 404))
    await openWorkspace('org-a?section=employees')
    expect(await screen.findByText('Directory employees are unavailable for this organization.')).toBeTruthy()
    expect(screen.getByRole('link', { name: en.oidcPreauthorizations.title }).getAttribute('href'))
      .toBe('/dashboard/organizations/org-a?section=identity&view=first-login')
    expect(screen.queryByRole('searchbox')).toBeNull()
  })

  it('keeps authorization available during identity failure and retries only the affected read', async () => {
    readIdentity.mockRejectedValueOnce(new ApiError('private response detail', 503))
    await openWorkspace('org-a?section=employees&membershipId=member-a')
    const identity = within(await screen.findByRole('region', { name: 'Identity and first sign-in' }))
    expect(await identity.findByText('Could not load employee identity.')).toBeTruthy()
    expect(screen.queryByText('private response detail')).toBeNull()
    expect(await screen.findByText('Engineers')).toBeTruthy()
    fireEvent.click(identity.getByRole('button', { name: 'Retry' }))
    expect(await identity.findByText('Alice Directory')).toBeTruthy()
    expect(readAccess).toHaveBeenCalledTimes(1)
  })

  it('separates directory facts, pending revocation, and independent manual access', async () => {
    readAccess.mockResolvedValueOnce({ ...access, groupsUnavailable: true, groups: [] })
    await openWorkspace('org-a?section=employees&membershipId=member-a')
    expect(await screen.findByText('Outside group')).toBeTruthy()
    expect(screen.getByText('Active · Member')).toBeTruthy()
    expect(screen.getByText('Revoke')).toBeTruthy()
    expect(screen.getAllByText('Admin')).toHaveLength(2)
    expect(screen.getByRole('link', { name: 'History' }).getAttribute('href')).toContain('runId=run-a')
    expect(screen.getByRole('link', { name: 'Manage Skill ownership' }).getAttribute('href'))
      .toBe('/dashboard/namespaces/team-a/members?view=ownership-remediation')
    const groups = within(screen.getByRole('region', { name: 'Current directory groups' }))
    expect(groups.getByText('Could not load directory groups.')).toBeTruthy()
    readAccess.mockResolvedValue({ ...access, namespaces: [{ ...access.namespaces[0], directory: [{
      ...access.namespaces[0].directory[0], grantStatus: 'REVOKED', latestRunStatus: 'APPLIED', pendingAction: undefined,
    }] }] })
    fireEvent.click(groups.getByRole('button', { name: 'Retry' }))
    expect(await screen.findByText('Revoked · Member')).toBeTruthy()
    expect(screen.getAllByText('Admin')).toHaveLength(2)
    expect(readIdentity).toHaveBeenCalledTimes(1)
  })

  it('shows an applied first-sign-in approval before the employee has an effective role', async () => {
    readAccess.mockResolvedValueOnce({ ...access, namespaces: [{
      namespaceSlug: 'team-a', namespaceDisplayName: 'Team A', canManageOwnership: false,
      directory: [{ mappingId: 'mapping-a', groupDisplayName: 'Engineers', mappingStatus: 'ACTIVE', role: 'MEMBER',
        currentGroupMember: true, firstLoginApprovalPending: true, latestRunStatus: 'APPLIED', canManage: false }],
    }] })
    await openWorkspace('org-a?section=employees&membershipId=member-a')
    expect(await screen.findByText('Approved, awaiting first sign-in')).toBeTruthy()
    expect(screen.getByText(en.organizationDirectoryEmployees.effectiveRole).nextElementSibling?.textContent).toBe('None')
    expect(screen.queryByText('No grant applied')).toBeNull()
  })

  it('uses the confirmed active connection revision and the employee’s membership ID', async () => {
    const active = { id: 'conn-a', displayName: 'Company SSO', adapterKey: 'oidc-standard', status: 'ACTIVE', activeRevisionId: 'revision-active' } as const
    listConnections.mockResolvedValue({ items: [active], page: 0, total: 1, size: 20 })
    readConnection.mockResolvedValue({ ...active,
      activeRevision: { id: active.activeRevisionId, issuer: 'https://idp.example/active', clientId: 'employee-app' },
      latestRevision: { id: 'revision-draft', issuer: 'https://idp.example/draft', clientId: 'draft-app' },
    })
    register.mockImplementation(async () => {
      readIdentity.mockResolvedValue({ ...alice, registrationAllowed: false, pendingRegistration: { claimId: 'claim-a', loginConnectionId: active.id } })
      return { membershipId: alice.membershipId, claimId: 'claim-a', loginConnectionId: active.id }
    })
    await openWorkspace('org-a?section=employees&membershipId=member-a')
    fireEvent.click(await screen.findByRole('button', { name: en.oidcPreauthorizations.register }))
    const dialog = within(await screen.findByRole('dialog'))
    const select = dialog.getByRole('combobox', { name: en.oidcPreauthorizations.connection })
    await waitFor(() => expect(select.hasAttribute('disabled')).toBe(false))
    fireEvent.click(select)
    fireEvent.click(await screen.findByRole('option', { name: active.displayName }))
    const confirm = await dialog.findByRole('button', { name: en.oidcPreauthorizations.confirmRevision })
    const submit = dialog.getByRole<HTMLButtonElement>('button', { name: en.oidcPreauthorizations.register })
    fireEvent.change(dialog.getByLabelText(en.oidcPreauthorizations.subject), { target: { value: ' Fixture Subject ' } })
    expect(submit.disabled).toBe(true)
    await waitFor(() => expect(confirm.hasAttribute('disabled')).toBe(false))
    fireEvent.click(confirm)
    fireEvent.click(submit)
    expect(await screen.findByText('Awaiting first sign-in')).toBeTruthy()
    expect(register).toHaveBeenCalledExactlyOnceWith('org-a', {
      membershipId: 'member-a', loginConnectionId: 'conn-a', expectedActiveRevisionId: 'revision-active', subject: ' Fixture Subject ',
    })
  })

  it('withdraws a pending registration when creation is disabled and invalidates the affected identity caches', async () => {
    const pending: OrganizationDirectoryEmployee = { ...alice, registrationAllowed: false, membershipStatus: 'SUSPENDED',
      pendingRegistration: { claimId: 'claim-a', loginConnectionId: 'private-connection-id' } }
    readIdentity.mockResolvedValue(pending)
    const listKey = [...directoryEmployeeListKey(scope), 0, '']
    const overview = onboardingOverviewKey(scope.viewerId, scope.organizationId)
    const otherEmployee = directoryEmployeeKey(scope, 'member-b')
    const otherOrgOverview = onboardingOverviewKey(scope.viewerId, 'org-b')
    client.setQueryData(listKey, { items: [pending] })
    client.setQueryData(overview, { firstLogin: { pendingCount: 1 } })
    client.setQueryData(otherEmployee, { ...alice, membershipId: 'member-b' })
    client.setQueryData(otherOrgOverview, { firstLogin: { pendingCount: 2 } })
    withdraw.mockImplementation(async () => { readIdentity.mockResolvedValue({ ...pending, pendingRegistration: undefined }) })
    await openWorkspace('org-a?section=employees&membershipId=member-a')
    expect(await screen.findByText('Awaiting first sign-in')).toBeTruthy()
    expect(screen.getByText('Suspended')).toBeTruthy()
    expect(screen.queryByText('private-connection-id')).toBeNull()
    const button = await screen.findByRole('button', { name: /withdraw/i })
    fireEvent.click(button)
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.click(dialog.getByRole('button', { name: /withdraw/i }))
    await waitFor(() => expect(withdraw).toHaveBeenCalledExactlyOnceWith('org-a', 'claim-a'))
    expect(await screen.findByText('No pending registration')).toBeTruthy()
    expect(client.getQueryState(listKey)?.isInvalidated).toBe(true)
    expect(client.getQueryState(overview)?.isInvalidated).toBe(true)
    expect(client.getQueryState(otherEmployee)?.isInvalidated).toBe(false)
    expect(client.getQueryState(otherOrgOverview)?.isInvalidated).toBe(false)
    expect(client.getQueryState([...directoryEmployeeAccessKey(scope), 'member-a'])?.isInvalidated).toBe(false)
    expect(readAccess).toHaveBeenCalledTimes(1)
  })

  it('omits registration details from read-only roles and hides access after a cross-organization denial', async () => {
    readIdentity.mockResolvedValue({ ...alice, pendingRegistration: { claimId: 'claim-a', loginConnectionId: 'conn-a' } })
    const history = await openWorkspace('org-a?section=employees&membershipId=member-a', false)
    expect(await screen.findByText('Alice Directory')).toBeTruthy()
    expect(screen.queryByText('Awaiting first sign-in')).toBeNull()
    expect(screen.queryByRole('button', { name: /withdraw|register/i })).toBeNull()
    readIdentity.mockRejectedValue(new ApiError('sensitive origin', 404))
    readAccess.mockRejectedValue(new ApiError('sensitive access', 404))
    act(() => history.push('/dashboard/organizations/org-b?section=employees&membershipId=member-a'))
    expect(await screen.findByText('This directory employee is unavailable.')).toBeTruthy()
    expect(screen.queryByText('Alice Directory')).toBeNull()
    expect(screen.queryByText('Engineers')).toBeNull()
    expect(screen.queryByText(/sensitive/)).toBeNull()
    expect(readIdentity).toHaveBeenLastCalledWith('org-b', 'member-a', expect.any(AbortSignal))
  })
})
