// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { OrganizationDetailSearch } from '@/app/router'
import { ApiError } from '@/api/client'

const state = vi.hoisted(() => ({
  owner: false,
  canManageMembers: false,
  canViewMembers: true,
  canViewLoginConnections: false,
  oidcEnabled: false,
  casEnabled: false,
  samlEnabled: false,
  samlLink: undefined as 'linked' | 'restart' | 'unavailable' | undefined,
  casLink: undefined as 'linked' | 'restart' | 'unavailable' | undefined,
  canSelfLinkOidc: undefined as boolean | undefined,
  hasLinkedOidc: false,
  canSelfLinkDingtalk: undefined as boolean | undefined,
  hasLinkedDingtalk: false,
  oidcLink: undefined as string | undefined,
  dingtalkLink: undefined as string | undefined,
  dingtalkTrial: undefined as string | undefined,
  canManageLoginConnections: false,
  canRotateLoginSecrets: false,
  canViewDirectoryConnections: false,
  canManageDirectoryConnections: false,
  canRotateDirectorySecrets: false,
  viewerId: 'viewer-a',
  routeViewerId: 'viewer-a',
  organizationId: 'org-a',
  section: undefined as OrganizationDetailSearch['section'],
  view: undefined as OrganizationDetailSearch['view'],
  membershipId: undefined as string | undefined,
  directoryManaged: false,
  page: undefined as number | undefined,
  query: vi.fn(),
  membersError: null as Error | null,
  mutate: vi.fn(),
  detailError: null as Error | null,
}))

vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))
vi.mock('@tanstack/react-router', () => ({
  useParams: () => ({ organizationId: state.organizationId }),
  useRouteContext: () => ({ user: { userId: state.routeViewerId } }),
  useSearch: () => ({ section: state.section, view: state.view, oidcLink: state.oidcLink, casLink: state.casLink, samlLink: state.samlLink,
    dingtalkLink: state.dingtalkLink, dingtalkTrial: state.dingtalkTrial, page: state.page, membershipId: state.membershipId }),
  useNavigate: () => vi.fn(),
  Link: ({ children, to, search, 'aria-label': label, 'aria-current': current }: {
    children: React.ReactNode
    to: string
    search?: OrganizationDetailSearch
    'aria-label'?: string
    'aria-current'?: 'page'
  }) => {
    const params = new URLSearchParams()
    if (search?.section) params.set('section', search.section)
    if (search?.view) params.set('view', search.view)
    if (search?.sourceId) params.set('sourceId', search.sourceId)
    if (search?.membershipId) params.set('membershipId', search.membershipId)
    if (search?.fromMembers) params.set('fromMembers', String(search.fromMembers))
    if (search?.memberPage) params.set('memberPage', String(search.memberPage))
    return <a href={params.size ? `${to}?${params}` : to} aria-label={label} aria-current={current}>{children}</a>
  },
}))
vi.mock('@/api/client', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/api/client')>(),
  getEnterpriseOidcRuntimeConfig: () => ({ enabled: state.oidcEnabled }),
  getEnterpriseCasRuntimeConfig: () => ({ enabled: state.casEnabled }),
  getEnterpriseSamlRuntimeConfig: () => ({ enabled: state.samlEnabled }),
  getEnterpriseGatewayRuntimeConfig: () => ({ enabled: false }),
}))
vi.mock('@/features/namespace-enrollment/namespace-enrollment', () => ({
  NamespaceEnrollment: ({ organizationId }: { organizationId: string }) => <section aria-label="Enrollment">{organizationId}</section>,
}))
vi.mock('@/features/organization/organization-onboarding-overview', () => ({ OrganizationOnboardingOverview: () => null }))
vi.mock('@/features/organization/organization-directory-employees', () => ({
  OrganizationDirectoryEmployees: ({ organizationId, search }: { organizationId: string; search: OrganizationDetailSearch }) => (
    <p>{organizationId}/{search.membershipId}</p>
  ),
}))
vi.mock('@/features/auth/use-auth', () => ({
  useAuth: () => ({ user: { userId: state.viewerId } }),
}))
vi.mock('@/features/organization/organization-directory-workspace', () => ({
  OrganizationDirectoryWorkspace: ({ canManage, canManageEnrollment, canRotateSecret, subview = 'sources', view, historyLink, backToSourcesLink }: {
    canManage: boolean
    canManageEnrollment?: boolean
    canRotateSecret: boolean
    subview?: 'sources' | 'entitlements'
    view: 'sources' | 'runs'
    historyLink: (id: string) => React.ReactNode
    backToSourcesLink: React.ReactNode
  }) => (
    <section aria-label={subview === 'entitlements' ? 'Namespace access mappings' : view === 'sources' ? 'Directory sources' : 'Directory runs'}>
      <h2 tabIndex={-1}>{subview === 'entitlements' ? 'Namespace access mappings' : view === 'sources' ? 'Directory sources' : 'Directory runs'}</h2>
      {subview !== 'entitlements' && (canManage ? 'Manage source' : 'View source')}
      {subview !== 'entitlements' && canRotateSecret ? ' · Rotate token' : ''}
      {subview === 'entitlements' && canManageEnrollment ? <section aria-label="Enrollment">org-a</section> : null}
      {subview !== 'entitlements' && (view === 'sources' ? historyLink('source-a') : backToSourcesLink)}
    </section>
  ),
}))
vi.mock('@/features/organization/organization-oidc-preauthorizations', () => ({
  OrganizationOidcPreauthorizations: () => (
    <section aria-label="OIDC first sign-in">
      <h2 tabIndex={-1}>OIDC first sign-in</h2>
      Register subject
    </section>
  ),
}))
vi.mock('@/features/organization/organization-login-connections', () => ({
  OrganizationLoginConnections: ({ canManage, canWriteSecret }: { canManage: boolean; canWriteSecret: boolean }) => (
    <section aria-label="Login connections">
      <h2 tabIndex={-1}>Login connections</h2>
      {canManage ? 'Manage connection' : 'View connection'}
      {canWriteSecret ? ' · Write secret' : ''}
    </section>
  ),
}))
vi.mock('@tanstack/react-query', () => ({
  useQueryClient: () => ({ invalidateQueries: vi.fn() }),
  useMutation: () => ({ isPending: false, mutate: state.mutate, mutateAsync: vi.fn(), reset: vi.fn() }),
  useQuery: ({ queryKey }: { queryKey: Array<string | number> }) => {
    state.query(queryKey)
    if (queryKey[2] === 'samlLinkOptions') {
      return { isSuccess: true, isFetchedAfterMount: true, data: [{ connectionId: 'saml-a', displayName: 'Staff SAML', oidcAvailable: true }] }
    }
    if (queryKey[2] === 'casLinkOptions') {
      return { isSuccess: true, isFetchedAfterMount: true, data: [{ connectionId: 'connection-a', displayName: 'Staff CAS' }] }
    }
    if (queryKey[2] === 'list') {
      return { data: { items: [{ id: 'org-a', slug: 'team-a', displayName: 'Team A', status: 'ACTIVE',
        canSelfLinkOidc: state.canSelfLinkOidc,
        hasLinkedOidc: state.hasLinkedOidc,
        canSelfLinkDingtalk: state.canSelfLinkDingtalk,
        hasLinkedDingtalk: state.hasLinkedDingtalk,
        permissions: {
          canViewMembers: state.owner,
          canViewLoginConnections: state.canViewLoginConnections,
          canViewDirectoryConnections: state.canViewDirectoryConnections,
        } }], total: 1 } }
    }
    if (queryKey.length === 4) {
      if (state.detailError) return { data: undefined, error: state.detailError, isPending: false }
      return { data: {
        id: 'org-a', displayName: 'Team A', slug: 'team-a',
        roles: state.owner ? ['ORG_OWNER'] : ['ORG_AUDITOR'],
        permissions: {
          canViewMembers: state.canViewMembers,
          canManageMembers: state.canManageMembers,
          canViewRoles: state.owner || !state.canManageMembers,
          canViewLoginConnections: state.canViewLoginConnections,
          canManageLoginConnections: state.canManageLoginConnections,
          canRotateLoginSecrets: state.canRotateLoginSecrets,
          canViewDirectoryConnections: state.canViewDirectoryConnections,
          canManageDirectoryConnections: state.canManageDirectoryConnections,
          canRotateDirectorySecrets: state.canRotateDirectorySecrets,
        },
      } }
    }
    return { data: { items: [{
      id: 'membership-a', userId: 'user-a', displayName: 'Alice', status: 'ACTIVE',
      directoryManaged: state.directoryManaged,
      roles: [{ id: 'binding-a', role: 'ORG_AUDITOR' }],
    }], total: 1 }, error: state.membersError }
  },
}))

import { OrganizationMembersPage, OrganizationsPage } from './organizations'

afterEach(cleanup)

describe('OrganizationMembersPage permissions', () => {
  beforeEach(() => {
    state.owner = false
    state.canManageMembers = false
    state.canViewMembers = true
    state.canViewLoginConnections = false
    state.oidcEnabled = false
    state.casEnabled = false
    state.samlEnabled = false
    state.samlLink = undefined
    state.casLink = undefined
    state.canSelfLinkOidc = undefined
    state.hasLinkedOidc = false
    state.canSelfLinkDingtalk = undefined
    state.hasLinkedDingtalk = false
    state.oidcLink = undefined
    state.dingtalkLink = undefined
    state.dingtalkTrial = undefined
    state.canManageLoginConnections = false
    state.canRotateLoginSecrets = false
    state.canViewDirectoryConnections = false
    state.canManageDirectoryConnections = false
    state.canRotateDirectorySecrets = false
    state.viewerId = 'viewer-a'
    state.routeViewerId = 'viewer-a'
    state.organizationId = 'org-a'
    state.section = 'members'
    state.view = undefined
    state.membershipId = undefined
    state.directoryManaged = false
    state.page = undefined
    state.query.mockClear()
    state.membersError = null
    state.mutate.mockClear()
    state.detailError = null
  })

  it('renders an enterprise-login guide instead of loading forever when required', () => {
    state.detailError = new ApiError('需要企业登录', 403, undefined, undefined,
      'error.auth.organization.enterpriseLoginRequired', { organizationSlug: 'acme' })
    render(<OrganizationMembersPage />)
    expect(screen.getByText('organizations.enterpriseLoginRequiredTitle')).toBeTruthy()
    expect(screen.queryByText('organizations.loading')).toBeNull()
    const link = screen.getByRole('link', { name: 'organizations.enterpriseLoginAction' })
    expect(link.getAttribute('href')).toContain('/login?organization=acme')
  })

  it('keeps member and role actions hidden from a read-only member', () => {
    render(<OrganizationMembersPage />)
    expect(screen.getByText('Alice')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizations.addMember' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizations.grantMemberRole' })).toBeNull()
  })

  it('opens the enrollment section only for an organization owner', () => {
    state.section = 'namespace-enrollment'
    const { rerender } = render(<OrganizationMembersPage />)
    expect(screen.queryByRole('region', { name: 'Enrollment' })).toBeNull()
    expect(screen.getByText('organizations.noSectionAccess')).toBeTruthy()

    state.owner = true
    rerender(<OrganizationMembersPage />)
    expect(screen.getByRole('region', { name: 'Enrollment' }).textContent).toBe('org-a')
    expect(screen.getByRole('link', { name: 'organizations.directorySync' }).getAttribute('aria-current')).toBe('page')
  })

  it('links only directory-backed rows and carries the current members page', () => {
    state.page = 2
    const { rerender } = render(<OrganizationMembersPage />)
    expect(screen.queryByRole('link', { name: 'organizationDirectoryEmployees.openFor' })).toBeNull()
    state.directoryManaged = true
    rerender(<OrganizationMembersPage />)
    expect(screen.getByRole('link', { name: 'organizationDirectoryEmployees.openFor' }).getAttribute('href')).toBe(
      '/dashboard/organizations/$organizationId?section=employees&membershipId=membership-a&fromMembers=true&memberPage=2',
    )
  })

  it('requires member or login-management authority for the employee route', () => {
    state.section = 'employees'
    state.membershipId = 'membership-a'
    state.canViewMembers = false
    state.canViewDirectoryConnections = true
    const { rerender } = render(<OrganizationMembersPage />)
    expect(screen.queryByText('org-a/membership-a')).toBeNull()
    state.canManageLoginConnections = true
    rerender(<OrganizationMembersPage />)
    expect(screen.getByText('org-a/membership-a')).toBeTruthy()
  })

  it('links to the member section only when a member-only organization grants access', () => {
    const { rerender } = render(<OrganizationsPage />)
    expect(screen.queryByRole('link', { name: 'organizations.viewOrganizationMembers' })).toBeNull()
    state.owner = true
    rerender(<OrganizationsPage />)
    expect(screen.getByRole('link', { name: 'organizations.viewOrganizationMembers' }).getAttribute('href'))
      .toBe('/dashboard/organizations/$organizationId?section=members')
  })

  it.each(['canViewLoginConnections', 'canViewDirectoryConnections'] as const)(
    'makes organization detail reachable when %s is the only view permission',
    (permission) => {
      state[permission] = true
      render(<OrganizationsPage />)
      expect(screen.getByRole('link', { name: 'organizationConnections.viewOrganization' }).getAttribute('href'))
        .toBe('/dashboard/organizations/$organizationId')
    },
  )

  it('offers SAML binding on an active member organization and explains failed account proof', () => {
    state.samlLink = 'unavailable'
    state.samlEnabled = true
    render(<OrganizationsPage />)
    expect(screen.getByText('employeeSaml.result.unavailable').getAttribute('role')).toBe('alert')
    expect(screen.getByRole('button', { name: 'employeeSaml.openFor' })).toBeTruthy()
    expect(state.query).toHaveBeenCalledWith(['organizations', 'viewer-a', 'samlLinkOptions', 'org-a'])
  })

  it.each(['linked', 'restart', 'unavailable'] as const)('surfaces CAS self-link result %s in My organizations', (status) => {
    state.casLink = status
    const { rerender } = render(<OrganizationsPage />)
    expect(screen.getByText(`organizationCas.linkResult.${status}`).getAttribute('role')).toBe(status === 'unavailable' ? 'alert' : 'status')
    expect(screen.queryByRole('button', { name: 'organizationCas.openFor' })).toBeNull()

    state.casEnabled = true
    rerender(<OrganizationsPage />)
    expect(screen.getByRole('button', { name: 'organizationCas.openFor' })).toBeTruthy()
    expect(state.query).toHaveBeenCalledWith(['organizations', 'viewer-a', 'casLinkOptions', 'org-a'])
  })

  it('defaults the existing detail URL to an overview with permission-filtered links', () => {
    state.section = undefined
    state.canViewDirectoryConnections = true
    render(<OrganizationMembersPage />)
    const nav = within(screen.getByRole('navigation', { name: 'organizations.sectionNavigation' }))
    const overview = nav.getByRole('link', { name: 'organizations.overview', current: 'page' })
    expect(overview.getAttribute('href')).toBe('/dashboard/organizations/$organizationId')
    expect(nav.getAllByRole('link', { current: 'page' })).toEqual([overview])
    expect(nav.getByRole('link', { name: 'organizations.membersAndTeams' }).getAttribute('href'))
      .toBe('/dashboard/organizations/$organizationId?section=members')
    expect(nav.getByRole('link', { name: 'organizations.identityAndLogin' }).getAttribute('href'))
      .toBe('/dashboard/organizations/$organizationId?section=identity')
    expect(nav.getByRole('link', { name: 'organizations.directorySync' }).getAttribute('href'))
      .toBe('/dashboard/organizations/$organizationId?section=identity&view=directory')
    expect(nav.getAllByRole('link')).toHaveLength(4)
    expect(screen.queryByText('Alice')).toBeNull()
    expect(screen.queryByRole('region', { name: 'Directory sources' })).toBeNull()
    expect(state.query).toHaveBeenCalledExactlyOnceWith(['organizations', 'viewer-a', 'detail', 'org-a'])
  })

  it('requires login-management authority to open first-login registrations', () => {
    state.section = 'identity'
    state.view = 'first-login'
    state.canViewDirectoryConnections = true
    const { rerender } = render(<OrganizationMembersPage />)
    expect(screen.getByText('organizations.noSectionAccess')).toBeTruthy()
    expect(screen.queryByRole('region', { name: 'OIDC first sign-in' })).toBeNull()

    state.canManageLoginConnections = true
    rerender(<OrganizationMembersPage />)
    expect(screen.getByRole('region', { name: 'OIDC first sign-in' }).textContent).toContain('Register subject')
  })

  it.each(['directory', 'feishu-history'] as const)('gates the %s direct link and scopes management and secret access separately', (view) => {
    state.section = 'identity'
    state.view = view
    const name = view === 'directory' ? 'Directory sources' : 'Directory runs'
    const { rerender } = render(<OrganizationMembersPage />)
    expect(screen.queryByRole('region', { name })).toBeNull()
    expect(screen.getByText('organizations.noSectionAccess')).toBeTruthy()

    state.canViewDirectoryConnections = true
    rerender(<OrganizationMembersPage />)
    const workspace = screen.getByRole('region', { name })
    expect(workspace.textContent).toContain('View source')
    const nestedLink = within(workspace).getByRole('link', {
      name: view === 'directory' ? 'organizations.directoryRuns' : 'organizations.backToDirectorySources',
    })
    expect(nestedLink.getAttribute('href')).toBe(
      `/dashboard/organizations/$organizationId?section=identity&view=${view === 'directory' ? 'feishu-history&sourceId=source-a' : 'directory'}`,
    )
    expect(screen.queryByText('organizations.noSectionAccess')).toBeNull()
    const nav = within(screen.getByRole('navigation', { name: 'organizations.sectionNavigation' }))
    const selected = nav.getByRole('link', {
      name: 'organizations.directorySync',
      current: 'page',
    })
    expect(nav.getAllByRole('link', { current: 'page' })).toEqual([selected])

    state.canManageDirectoryConnections = true
    rerender(<OrganizationMembersPage />)
    expect(workspace.textContent).toContain('Manage source')

    state.canRotateDirectorySecrets = true
    rerender(<OrganizationMembersPage />)
    expect(workspace.textContent).toContain('Manage source · Rotate token')
    expect(workspace.textContent).not.toContain('Register subject')
    state.canManageLoginConnections = true
    rerender(<OrganizationMembersPage />)
    expect(workspace.textContent).not.toContain('Register subject')
    expect(state.query.mock.calls.every(([key]) => key.length === 4)).toBe(true)

    state.canViewDirectoryConnections = false
    rerender(<OrganizationMembersPage />)
    expect(screen.queryByRole('region', { name })).toBeNull()
    expect(screen.getByText('organizations.noSectionAccess')).toBeTruthy()
  })

  it('mounts OIDC connections only in their authorized section, retaining secret administration permissions', () => {
    state.canViewLoginConnections = true
    state.canRotateLoginSecrets = true
    const { rerender } = render(<OrganizationMembersPage />)
    expect(screen.queryByRole('region', { name: 'Login connections' })).toBeNull()

    state.section = 'identity'
    state.view = 'login'
    rerender(<OrganizationMembersPage />)
    expect(screen.getByRole('region', { name: 'Login connections' }).textContent).toContain('View connection · Write secret')
    expect(screen.queryByText('Alice')).toBeNull()

    state.canManageLoginConnections = true
    rerender(<OrganizationMembersPage />)
    expect(screen.getByRole('region', { name: 'Login connections' }).textContent).toContain('Manage connection · Write secret')
  })

  it('shows permitted identity panels in reading order with a single navigation row', () => {
    state.section = 'identity'
    state.canViewLoginConnections = true
    state.canViewDirectoryConnections = true
    render(<OrganizationMembersPage />)
    expect(screen.getAllByRole('navigation')).toHaveLength(1)
    expect(screen.getAllByRole('region').map((region) => region.getAttribute('aria-label'))).toEqual([
      'Login connections',
    ])
    expect(document.activeElement).toBe(document.body)
  })

  it('shows binding only when both organization sign-in and server eligibility permit it', () => {
    const { rerender } = render(<OrganizationsPage />)
    expect(screen.queryByRole('button', { name: 'organizationOidcLink.openFor' })).toBeNull()
    state.oidcEnabled = true
    rerender(<OrganizationsPage />)
    expect(screen.queryByRole('button', { name: 'organizationOidcLink.openFor' })).toBeNull()
    state.canSelfLinkOidc = false
    rerender(<OrganizationsPage />)
    expect(screen.queryByRole('button', { name: 'organizationOidcLink.openFor' })).toBeNull()
    state.canSelfLinkOidc = true
    rerender(<OrganizationsPage />)
    expect(screen.getByRole('button', { name: 'organizationOidcLink.openFor' })).toBeTruthy()
    expect(screen.queryByRole('link', { name: 'organizationConnections.viewOrganization' })).toBeNull()
    state.viewerId = 'viewer-b'
    rerender(<OrganizationsPage />)
    expect(screen.queryByRole('button', { name: 'organizationOidcLink.openFor' })).toBeNull()
  })

  it('shows the saved binding after reload and offers another account only if available', () => {
    state.oidcEnabled = true
    state.hasLinkedOidc = true
    const { rerender } = render(<OrganizationsPage />)
    expect(screen.getByText('organizationOidcLink.bound')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizationOidcLink.openFor' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationOidcLink.openAnotherFor' })).toBeNull()

    state.canSelfLinkOidc = true
    rerender(<OrganizationsPage />)
    expect(screen.getByText('organizationOidcLink.bound')).toBeTruthy()
    expect(screen.getByRole('button', { name: 'organizationOidcLink.openAnotherFor' })).toBeTruthy()
  })

  it('offers DingTalk binding on a member organization and shows the linked badge', () => {
    state.canSelfLinkDingtalk = true
    state.hasLinkedDingtalk = true
    render(<OrganizationsPage />)
    expect(screen.getByText('organizationDingtalkLink.bound')).toBeTruthy()
    expect(screen.getByRole('button', { name: 'organizationDingtalkLink.openAnotherFor' })).toBeTruthy()

    state.hasLinkedDingtalk = false
    cleanup()
    render(<OrganizationsPage />)
    expect(screen.queryByText('organizationDingtalkLink.bound')).toBeNull()
    expect(screen.getByRole('button', { name: 'organizationDingtalkLink.openFor' })).toBeTruthy()
  })

  it.each(['linked', 'restart', 'unavailable'] as const)('surfaces DingTalk self-link result %s in My organizations', (status) => {
    state.dingtalkLink = status
    render(<OrganizationsPage />)
    expect(screen.getByText(status === 'unavailable'
      ? 'organizationDingtalkLink.callbackUnavailable'
      : `organizationDingtalkLink.${status}`).getAttribute('role')).toBe(status === 'unavailable' ? 'alert' : 'status')
  })

  it.each(['passed', 'unavailable'] as const)('surfaces DingTalk trial feedback %s in My organizations', (status) => {
    state.dingtalkTrial = status
    render(<OrganizationsPage />)
    expect(screen.getByText(status === 'passed' ? 'organizationDingtalk.trialPassed' : 'organizationDingtalk.trialFailed')
      .getAttribute('role')).toBe(status === 'passed' ? 'status' : 'alert')
  })

  it.each(['linked', 'restart'])('announces binding outcome %s', (outcome) => {
    state.oidcEnabled = true
    state.oidcLink = outcome
    render(<OrganizationsPage />)
    expect(screen.getByRole('status').textContent).toBe(`organizationOidcLink.${outcome}`)
  })

  it('displays a safe retry message for unavailable binding callbacks', () => {
    state.oidcEnabled = true
    state.oidcLink = 'unavailable'
    render(<OrganizationsPage />)
    expect(screen.getByRole('alert').textContent).toBe('organizationOidcLink.callbackUnavailable')
  })

  it('focuses the requested identity section and restores focus on return from Feishu history', () => {
    state.section = 'identity'
    state.canViewLoginConnections = true
    state.canViewDirectoryConnections = true
    state.view = 'login'
    const { rerender } = render(<OrganizationMembersPage />)
    expect(document.activeElement).toBe(screen.getByRole('heading', { name: 'Login connections' }))

    state.view = 'feishu-history'
    rerender(<OrganizationMembersPage />)
    expect(screen.getByRole('region', { name: 'Directory runs' })).toBeTruthy()
    expect(screen.queryByRole('region', { name: 'Login connections' })).toBeNull()

    state.view = 'directory'
    rerender(<OrganizationMembersPage />)
    expect(screen.queryByRole('region', { name: 'Login connections' })).toBeNull()
    expect(screen.getByRole('region', { name: 'Directory sources' })).toBeTruthy()
    expect(document.activeElement).toBe(screen.getByRole('heading', { name: 'Directory sources' }))
  })

  it('renders only the permitted directory panel and allows recovery from a denied login view', () => {
    state.section = 'identity'
    state.canViewDirectoryConnections = true
    state.view = 'directory'
    const { rerender } = render(<OrganizationMembersPage />)
    expect(screen.getByRole('region', { name: 'Directory sources' })).toBeTruthy()
    expect(screen.queryByRole('region', { name: 'Login connections' })).toBeNull()

    state.view = 'login'
    rerender(<OrganizationMembersPage />)
    expect(screen.getByText('organizations.noSectionAccess')).toBeTruthy()
    expect(screen.queryByRole('region', { name: 'Login connections' })).toBeNull()
    expect(screen.queryByRole('region', { name: 'Directory sources' })).toBeNull()
    expect(screen.getByRole('link', { name: 'organizations.identityAndLogin' }).getAttribute('href'))
      .toBe('/dashboard/organizations/$organizationId?section=identity')
  })

  it('keeps a denied member deep link from querying the member list', () => {
    state.canViewMembers = false
    render(<OrganizationMembersPage />)
    expect(screen.getByText('organizations.noSectionAccess')).toBeTruthy()
    expect(screen.queryByText('Alice')).toBeNull()
    expect(state.query).toHaveBeenCalledExactlyOnceWith(['organizations', 'viewer-a', 'detail', 'org-a'])
  })

  it('lets a member administrator add members but not grant roles', () => {
    state.canManageMembers = true
    render(<OrganizationMembersPage />)
    expect(screen.queryByRole('button', { name: 'organizations.grantMemberRole' })).toBeNull()
    expect(screen.queryByText('organizations.roles.ORG_AUDITOR')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'organizations.addMember' }))
    const dialog = within(screen.getByRole('dialog', { name: 'organizations.addMember' }))
    expect(dialog.getByText('organizations.addMemberHint')).toBeTruthy()
    fireEvent.change(dialog.getByLabelText('organizations.userId'), { target: { value: ' user-b ' } })
    fireEvent.click(dialog.getByRole('button', { name: 'organizations.addMember' }))
    expect(state.mutate).toHaveBeenCalledExactlyOnceWith('user-b')
  })

  it('lets the owner choose a role with the shared keyboard-accessible picker', async () => {
    state.owner = true
    state.canManageMembers = true
    const restoreScroll = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'scrollIntoView')
    Object.defineProperty(HTMLElement.prototype, 'scrollIntoView', { configurable: true, value: vi.fn() })
    render(<OrganizationMembersPage />)
    try {
      fireEvent.click(screen.getByRole('button', { name: 'organizations.grantMemberRole' }))
      const dialog = within(screen.getByRole('dialog', { name: 'organizations.grantRole' }))
      const submit = dialog.getByRole<HTMLButtonElement>('button', { name: 'organizations.grantRole' })
      const trigger = dialog.getByRole('combobox', { name: 'organizations.selectRole' })
      expect(trigger.tagName).toBe('BUTTON')
      expect(submit.disabled).toBe(true)
      fireEvent.keyDown(trigger, { key: 'ArrowDown' })
      const picker = within(await screen.findByRole('listbox'))
      expect(picker.queryByRole('option', { name: 'organizations.roles.ORG_AUDITOR' })).toBeNull()
      fireEvent.keyDown(picker.getByRole('option', { name: 'organizations.roles.LOGIN_SECRET_ADMIN' }), { key: 'Enter' })
      await waitFor(() => expect(document.activeElement).toBe(trigger))
      expect(submit.disabled).toBe(false)
      fireEvent.click(submit)
      expect(state.mutate).toHaveBeenCalledExactlyOnceWith({ targetUserId: 'user-a', role: 'LOGIN_SECRET_ADMIN' })
    } finally {
      if (restoreScroll) Object.defineProperty(HTMLElement.prototype, 'scrollIntoView', restoreScroll)
      else delete (HTMLElement.prototype as Partial<HTMLElement>).scrollIntoView
    }
  })

  it.each(['viewerId', 'organizationId'] as const)('discards the grant dialog when %s changes', (key) => {
    state.owner = true
    const { rerender } = render(<OrganizationMembersPage />)
    fireEvent.click(screen.getByRole('button', { name: 'organizations.grantMemberRole' }))
    expect(screen.getByRole('dialog')).toBeTruthy()
    state[key] = 'new-scope'
    if (key === 'viewerId') state.routeViewerId = 'new-scope'
    rerender(<OrganizationMembersPage />)
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(state.mutate).not.toHaveBeenCalled()
  })

  it('closes the member editor when leaving the member section', () => {
    state.canManageMembers = true
    const { rerender } = render(<OrganizationMembersPage />)
    fireEvent.click(screen.getByRole('button', { name: 'organizations.addMember' }))
    expect(screen.getByRole('dialog')).toBeTruthy()

    state.section = undefined
    rerender(<OrganizationMembersPage />)
    expect(screen.queryByRole('dialog')).toBeNull()

    state.section = 'members'
    rerender(<OrganizationMembersPage />)
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(state.mutate).not.toHaveBeenCalled()
  })

  it('drops previously rendered member details when refresh fails', () => {
    const { rerender } = render(<OrganizationMembersPage />)
    expect(screen.getByText('Alice')).toBeTruthy()
    state.membersError = new Error('Forbidden')
    rerender(<OrganizationMembersPage />)
    expect(screen.getByRole('alert').textContent).toBe('Forbidden')
    expect(screen.queryByText('Alice')).toBeNull()
  })

  it('does not render the previous session while the router has a newer signed-in user', () => {
    state.routeViewerId = 'viewer-b'
    render(<OrganizationMembersPage />)
    expect(screen.queryByText('Alice')).toBeNull()
  })
})
