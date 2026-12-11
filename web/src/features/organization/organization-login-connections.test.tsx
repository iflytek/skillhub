// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  list: vi.fn(),
  management: vi.fn(),
  get: vi.fn(),
  create: vi.fn(),
  createLdap: vi.fn(),
  createFeishu: vi.fn(),
  reviseFeishu: vi.fn(),
  ldapRevisions: vi.fn(),
  writeSecret: vi.fn(),
  test: vi.fn(),
  activate: vi.fn(),
  resume: vi.fn(),
  changeStatus: vi.fn(),
}))

const registrations = vi.hoisted(() => ({ list: vi.fn(), candidates: vi.fn(), lookup: vi.fn(), confirm: vi.fn(), revoke: vi.fn() }))
const feishuRegistrations = vi.hoisted(() => ({ list: vi.fn(), candidates: vi.fn(), register: vi.fn(), revoke: vi.fn() }))
const bindings = vi.hoisted(() => ({ list: vi.fn(), revoke: vi.fn() }))
vi.mock('@/api/client', () => ({
  organizationConnectionApi: api,
  organizationLdapRegistrationApi: registrations,
  organizationFeishuRegistrationApi: feishuRegistrations,
  organizationLdapBindingApi: bindings,
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { success: vi.fn(), error: vi.fn() } }))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))

import { toast } from '@/shared/lib/toast'
import { OrganizationLoginConnections } from './organization-login-connections'

const fixture = {
  id: 'connection-a',
  displayName: 'Company sign-in',
  status: 'DRAFT',
  latestRevision: { id: 'draft-a', revision: 1, issuer: 'https://idp.example.org', clientId: 'public-client-id' },
}

const activeRevision = {
  id: 'active-a',
  revision: 2,
  issuer: 'https://live-idp.example.org',
  clientId: 'live-client',
  secretConfigured: true,
}

const ldapRevision = {
  id: 'ldap-current', revision: 3, secretConfigured: true,
  ldapConfiguration: {
    authority: 'staff', url: 'ldaps://directory.example.org', directoryType: 'OPENLDAP', baseDn: 'dc=example,dc=org',
    loginAttribute: 'uid', bindDn: 'cn=reader,dc=example,dc=org',
  },
}
const ldapConnection = { id: 'directory', displayName: 'Staff directory', protocol: 'LDAP', status: 'DRAFT', latestRevision: ldapRevision }
const missingSelectMethods = (['scrollIntoView', 'hasPointerCapture', 'releasePointerCapture'] as const)
  .filter((method) => typeof Element.prototype[method] !== 'function')

beforeAll(() => {
  for (const method of missingSelectMethods) Object.defineProperty(Element.prototype, method, { configurable: true, value: () => false })
})
afterAll(() => {
  for (const method of missingSelectMethods) Reflect.deleteProperty(Element.prototype, method)
})
let queryClient: QueryClient

function renderConnections(canManage: boolean, canWriteSecret: boolean) {
  render(
    <QueryClientProvider client={queryClient}>
      <OrganizationLoginConnections viewerId="viewer-a" organizationId="org-a"
        canManage={canManage} canWriteSecret={canWriteSecret} />
    </QueryClientProvider>,
  )
}

async function showDetails() {
  fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))
  await screen.findByText('organizationConnections.configurationDetails')
}

beforeEach(() => {
  vi.resetAllMocks()
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  api.management.mockResolvedValue({ enabled: true })
  api.list.mockResolvedValue({ items: [{ id: fixture.id, displayName: fixture.displayName, status: fixture.status }], total: 1 })
  api.get.mockResolvedValue(fixture)
  registrations.list.mockResolvedValue({ items: [], total: 0 })
  registrations.candidates.mockResolvedValue({ items: [], total: 0 })
})

afterEach(() => {
  cleanup()
  queryClient.clear()
})

const feishuRevision = {
  id: 'feishu-draft', revision: 1, secretConfigured: false,
  feishuConfiguration: { appId: 'cli_testpilot0001', tenantKeys: ['tenant-a'] },
}
const feishuConnection = {
  id: 'feishu-a', displayName: 'Feishu sign-in', protocol: 'FEISHU', status: 'DRAFT', latestRevision: feishuRevision,
}

describe('OrganizationLoginConnections', () => {
  it('creates a Feishu connection with app id and tenant keys', async () => {
    api.list.mockResolvedValue({ items: [{ id: 'feishu-a', displayName: 'Feishu sign-in', adapterKey: 'feishu', status: 'DRAFT' }], total: 1 })
    api.get.mockResolvedValue(feishuConnection)
    api.createFeishu.mockResolvedValue(feishuConnection)
    renderConnections(true, true)

    fireEvent.click(await screen.findByRole('button', { name: 'organizationFeishu.create' }))
    fireEvent.change(screen.getByLabelText('organizationConnections.name'), { target: { value: 'Feishu sign-in' } })
    fireEvent.change(screen.getByLabelText('organizationFeishu.appId'), { target: { value: 'cli_testpilot0001' } })
    fireEvent.change(screen.getByLabelText('organizationFeishu.tenantKeys'), { target: { value: 'tenant-a, tenant-b' } })
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.saveDraft' }))

    await waitFor(() => expect(api.createFeishu).toHaveBeenCalledWith('org-a', {
      displayName: 'Feishu sign-in',
      configuration: {
        appId: 'cli_testpilot0001', tenantKeys: ['tenant-a', 'tenant-b'],
        authorizeUri: undefined, tokenUri: undefined, userInfoUri: undefined,
      },
    }))
  })


  it('keeps summaries available when connection management is disabled', async () => {
    api.management.mockResolvedValue({ enabled: false })
    renderConnections(true, true)

    expect(await screen.findByText(fixture.displayName)).toBeTruthy()
    await waitFor(() => expect(api.management).toHaveBeenCalledWith('org-a'))
    expect(screen.queryByRole('button', { name: 'organizationConnections.create' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.details' })).toBeNull()
    expect(api.get).not.toHaveBeenCalled()
  })

  it('skips management and credential details for read-only users', async () => {
    renderConnections(false, false)

    expect(await screen.findByText(fixture.displayName)).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizationConnections.create' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.details' })).toBeNull()
    expect(api.management).not.toHaveBeenCalled()
    expect(api.get).not.toHaveBeenCalled()
  })

  it('shows a retryable message if the server omits both configuration versions', async () => {
    api.get.mockResolvedValueOnce({ id: fixture.id, displayName: fixture.displayName, status: 'ACTIVE' })
    renderConnections(true, true)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))

    expect(await screen.findByText('organizationConnections.revisionUnavailable')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'organizations.retry' }))
    expect(await screen.findByRole('region', { name: 'organizationConnections.draftRevision' })).toBeTruthy()
    expect(screen.queryByText('organizationConnections.revisionUnavailable')).toBeNull()
  })

  it('pins credential input to the reviewed version and clears it when a write fails', async () => {
    api.writeSecret.mockRejectedValue(new Error('server accidentally echoes fake-secret'))
    renderConnections(false, true)
    await showDetails()

    expect(screen.queryByRole('button', { name: 'organizationConnections.edit' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.test' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.writeSecret' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText(fixture.latestRevision.issuer)).toBeTruthy()
    const password = dialog.getByLabelText<HTMLInputElement>('organizationConnections.secret')
    fireEvent.change(password, { target: { value: 'fake-secret' } })
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.writeSecret' }))

    expect(api.writeSecret).toHaveBeenCalledExactlyOnceWith('org-a', fixture.id, 'draft-a', { clientSecret: 'fake-secret' })
    expect(password.value).toBe('')
    expect((await dialog.findByRole('alert')).textContent).toBe('organizationConnections.secretError')
    expect(queryClient.getMutationCache().getAll()).toEqual([])
  })

  it('blocks a credential write when a newer draft arrives during review', async () => {
    renderConnections(false, true)
    await showDetails()
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.writeSecret' }))
    const dialog = within(await screen.findByRole('dialog'))

    act(() => {
      queryClient.setQueryData(
        ['organizations', 'viewer-a', 'detail', 'org-a', 'login-connections', 'connection', fixture.id],
        { ...fixture, latestRevision: { ...fixture.latestRevision, id: 'draft-b' } },
      )
    })

    expect((await dialog.findByRole('alert')).textContent).toBe('organizationConnections.staleDraft')
    const submit = dialog.getByRole<HTMLButtonElement>('button', { name: 'organizationConnections.writeSecret' })
    expect(submit.disabled).toBe(true)
    fireEvent.click(submit)
    expect(api.writeSecret).not.toHaveBeenCalled()
  })

  it('waits for a passing test of the same revision before offering activation', async () => {
    let primary = { ...fixture, latestRevision: { ...fixture.latestRevision, secretConfigured: true }, lastTestedRevisionId: '', activeRevisionId: '' }
    const other = { ...fixture, id: 'connection-b', displayName: 'Other sign-in' }
    api.list.mockResolvedValue({ items: [fixture, other], total: 2 })
    api.get.mockImplementation(async (_organizationId, connectionId) => connectionId === other.id ? other : primary)
    api.test.mockImplementation(async () => {
      primary = { ...primary, lastTestedRevisionId: fixture.latestRevision.id }
      return { success: true, revisionId: fixture.latestRevision.id }
    })
    api.activate.mockImplementation(async () => {
      primary = { ...primary, status: 'ACTIVE', activeRevisionId: primary.latestRevision.id }
      return primary
    })
    renderConnections(true, false)
    const primaryRow = within((await screen.findByText(fixture.displayName)).closest('li')!)
    const otherRow = within(screen.getByText(other.displayName).closest('li')!)
    fireEvent.click(await primaryRow.findByRole('button', { name: 'organizationConnections.details' }))
    await primaryRow.findByRole('button', { name: 'organizationConnections.test' })

    expect(screen.queryByRole('button', { name: 'organizationConnections.writeSecret' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.test' }))
    await waitFor(() => expect(api.test).toHaveBeenCalledExactlyOnceWith('org-a', fixture.id, fixture.latestRevision.id))
    await waitFor(() => expect(primaryRow.getByRole('status').textContent).toBe('organizationConnections.probePassed'))
    expect(toast.success).not.toHaveBeenCalled()

    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.action.activate' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(api.activate).not.toHaveBeenCalled()
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.action.activate' }))
    await waitFor(() => expect(api.activate).toHaveBeenCalledExactlyOnceWith('org-a', fixture.id, fixture.latestRevision.id))
    expect(await primaryRow.findByText('organizationConnections.feedback.activate')).toBeTruthy()
    expect(primaryRow.getByRole('status').textContent).toBe('organizationConnections.feedback.activate')
    expect(toast.success).not.toHaveBeenCalled()
    fireEvent.click(otherRow.getByRole('button', { name: 'organizationConnections.details' }))
    await otherRow.findByRole('region', { name: 'organizationConnections.draftRevision' })
    expect(otherRow.queryByText('organizationConnections.feedback.activate')).toBeNull()
  })

  it('shows active and draft configurations separately and scopes probe errors to the draft', async () => {
    api.get.mockResolvedValue({
      ...fixture,
      status: 'ACTIVE',
      activeRevisionId: activeRevision.id,
      activeRevision,
      health: { status: 'FAILED', failureReason: 'UPSTREAM_UNAVAILABLE' },
    })
    renderConnections(true, true)
    await showDetails()

    const active = within(screen.getByRole('region', { name: 'organizationConnections.activeRevision' }))
    const draft = within(screen.getByRole('region', { name: 'organizationConnections.draftRevision' }))
    const configuration = screen.getByText('organizationConnections.configurationDetails')
    const disclosure = configuration.closest('details')!
    expect(disclosure.open).toBe(false)
    fireEvent.click(configuration)
    expect(disclosure.open).toBe(true)
    expect(within(disclosure).getByText(activeRevision.issuer)).toBeTruthy()
    expect(within(disclosure).getByText(fixture.latestRevision.issuer)).toBeTruthy()
    expect(active.getByText('organizationConnections.secretReady')).toBeTruthy()
    expect(active.getByRole('button', { name: 'organizationConnections.action.suspend' })).toBeTruthy()
    expect(active.queryByText('organizationConnections.probeFailed')).toBeNull()
    expect(draft.getByText('organizationConnections.secretMissing')).toBeTruthy()
    expect(draft.getByText('organizationConnections.probeFailure.unavailable')).toBeTruthy()
    expect(draft.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
  })

  it('keeps a single active section with configuration controls when there is no newer draft', async () => {
    api.get.mockResolvedValue({
      ...fixture,
      status: 'ACTIVE',
      activeRevisionId: activeRevision.id,
      activeRevision,
      latestRevision: activeRevision,
    })
    renderConnections(true, true)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))

    const active = within(await screen.findByRole('region', { name: 'organizationConnections.activeRevision' }))
    expect(active.getByRole('button', { name: 'organizationConnections.edit' })).toBeTruthy()
    expect(active.getByRole('button', { name: 'organizationConnections.writeSecret' })).toBeTruthy()
    expect(screen.queryByRole('region', { name: 'organizationConnections.draftRevision' })).toBeNull()
    expect(screen.getAllByText(activeRevision.issuer)).toHaveLength(1)
  })

  it('resumes the previous active revision through confirmation while the latest draft has failed', async () => {
    const paused = {
      ...fixture,
      status: 'SUSPENDED',
      activeRevisionId: activeRevision.id,
      activeRevision,
      health: { status: 'FAILED', failureReason: 'INVALID_METADATA' },
    }
    api.get.mockResolvedValue(paused)
    api.resume.mockImplementation(async () => {
      const resumed = { ...paused, status: 'ACTIVE' }
      api.get.mockResolvedValue(resumed)
      return resumed
    })
    renderConnections(true, true)
    await showDetails()

    const previous = within(screen.getByRole('region', { name: 'organizationConnections.previousRevision' }))
    fireEvent.click(previous.getByRole('button', { name: 'organizationConnections.action.resume' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText('organizationConnections.resumeImpact')).toBeTruthy()
    expect(api.resume).not.toHaveBeenCalled()
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.action.resume' }))
    await waitFor(() => expect(api.resume).toHaveBeenCalledExactlyOnceWith('org-a', fixture.id, activeRevision.id))
    expect(api.activate).not.toHaveBeenCalled()
    expect(await screen.findByRole('region', { name: 'organizationConnections.activeRevision' })).toBeTruthy()
    expect(await screen.findByText('organizationConnections.feedback.resume')).toBeTruthy()
    const draft = within(screen.getByRole('region', { name: 'organizationConnections.draftRevision' }))
    expect(draft.getByText('organizationConnections.probeFailure.invalidMetadata')).toBeTruthy()
    expect(draft.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
  })

  it('explains the terminal effect and keeps a failed disable visible until retried', async () => {
    api.changeStatus.mockRejectedValueOnce(new Error('Unable to update connection'))
      .mockImplementation(async () => {
        const disabled = { ...fixture, status: 'DISABLED' }
        api.get.mockResolvedValue(disabled)
        return disabled
      })
    renderConnections(true, false)
    await showDetails()

    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.action.disable' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText('organizationConnections.disableImpact')).toBeTruthy()
    expect(api.changeStatus).not.toHaveBeenCalled()
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.action.disable' }))
    await waitFor(() => expect(dialog.getByRole('status').textContent).toContain('Unable to update connection'))
    expect(toast.error).not.toHaveBeenCalled()
    expect(api.changeStatus).toHaveBeenCalledExactlyOnceWith('org-a', fixture.id, 'disable')
    fireEvent.click(dialog.getByRole('button', { name: 'dialog.cancel' }))
    expect(await screen.findByText(/Unable to update connection/)).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.action.disable' }))
    const retry = within(await screen.findByRole('dialog'))
    expect(retry.queryByText(/Unable to update connection/)).toBeNull()
    fireEvent.click(retry.getByRole('button', { name: 'organizationConnections.action.disable' }))
    expect(await screen.findByText('organizationConnections.feedback.disable')).toBeTruthy()
    expect(screen.queryByText(/Unable to update connection/)).toBeNull()
  })

  it('creates a typed LDAP draft when only LDAP management is enabled', async () => {
    api.management.mockResolvedValue({ enabled: false, ldapEnabled: true })
    api.createLdap.mockResolvedValue(ldapConnection)
    renderConnections(true, true)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationLdapConnection.create' }))
    expect(screen.queryByRole('button', { name: 'organizationConnections.create' })).toBeNull()
    const dialog = within(screen.getByRole('dialog'))
    fireEvent.change(dialog.getByLabelText('organizationConnections.name'), { target: { value: 'Staff directory' } })
    const { directoryType, ...fields } = ldapRevision.ldapConfiguration
    for (const [name, value] of Object.entries(fields)) {
      fireEvent.change(dialog.getByLabelText(`organizationLdapConnection.fields.${name}`), { target: { value } })
    }
    expect(dialog.queryByLabelText('organizationLdapConnection.secret')).toBeNull()
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.saveDraft' }))
    await waitFor(() => expect(api.createLdap).toHaveBeenCalledExactlyOnceWith('org-a', {
      displayName: 'Staff directory', configuration: { ...fields, directoryType },
    }))
  })

  it('tests and activates the chosen historical LDAP version', async () => {
    const previous = { ...ldapRevision, id: 'ldap-previous', revision: 1,
      ldapConfiguration: { ...ldapRevision.ldapConfiguration, url: 'ldaps://previous.example.org' } }
    api.management.mockResolvedValue({ enabled: false, ldapEnabled: true })
    api.list.mockResolvedValue({ items: [{ ...ldapConnection, adapterKey: 'ldap' }], total: 1 })
    api.get.mockResolvedValue(ldapConnection)
    api.ldapRevisions.mockResolvedValue({ items: [ldapRevision, previous], total: 2 })
    api.activate.mockResolvedValue(ldapConnection)
    api.test.mockImplementation(async () => {
      api.get.mockResolvedValue({ ...ldapConnection, lastTestedRevisionId: previous.id })
      return { success: true, revisionId: previous.id }
    })
    renderConnections(true, false)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))
    fireEvent.click(await screen.findByRole('button', { name: 'organizationLdapConnection.history' }))
    fireEvent.keyDown(await screen.findByRole('combobox', { name: 'organizationLdapConnection.historyVersion' }), { key: 'ArrowDown' })
    fireEvent.click(await screen.findByRole('option', { name: 'organizationLdapConnection.version' }))
    const historical = within(await screen.findByRole('region', { name: 'organizationLdapConnection.version' }))
    const previousConfiguration = screen.getByText(previous.ldapConfiguration.url).closest('details')!
    expect(previousConfiguration.open).toBe(false)
    fireEvent.click(within(previousConfiguration).getByText('organizationConnections.configurationDetails'))
    expect(previousConfiguration.open).toBe(true)
    expect(historical.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    fireEvent.click(historical.getByRole('button', { name: 'organizationConnections.test' }))
    await waitFor(() => expect(api.test).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, previous.id))
    fireEvent.click(await historical.findByRole('button', { name: 'organizationConnections.action.activate' }))
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.action.activate' }))
    await waitFor(() => expect(api.activate).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, previous.id))
  })

  it('confirms a registration for the chosen pending membership and revokes it separately', async () => {
    const active = { ...ldapConnection, status: 'ACTIVE', activeRevision: ldapRevision, activeRevisionId: ldapRevision.id }
    api.management.mockResolvedValue({ enabled: false, ldapEnabled: true })
    api.list.mockResolvedValue({ items: [{ ...active, adapterKey: 'ldap' }], total: 1 })
    api.get.mockResolvedValue(active)
    registrations.candidates.mockResolvedValue({ items: [{ membershipId: 'pending-a', displayName: 'Pending employee' }], total: 1 })
    registrations.lookup.mockResolvedValue({ attempt: 'scoped-proof', loginName: 'employee', displayName: 'Directory employee' })
    registrations.confirm.mockImplementation(async () => {
      registrations.list.mockResolvedValue({ items: [{ id: 'registration-a', membershipId: 'pending-a', displayName: 'Pending employee', status: 'PENDING' }], total: 1 })
      return { id: 'registration-a', membershipId: 'pending-a', status: 'PENDING' }
    })
    renderConnections(true, false)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))
    const registration = await screen.findByRole('region', { name: 'organizationLdapRegistration.title' })
    const configuration = screen.getByText('organizationConnections.configurationDetails')
    const history = screen.getByRole('button', { name: 'organizationLdapConnection.history' })
    expect(registration.compareDocumentPosition(configuration) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    expect(registration.compareDocumentPosition(history) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    fireEvent.click(await screen.findByRole('button', { name: 'organizationLdapRegistration.add' }))
    const dialog = within(await screen.findByRole('dialog'))
    await waitFor(() => expect(dialog.queryByRole('status')).toBeNull())
    fireEvent.keyDown(dialog.getByRole('combobox', { name: 'organizationLdapRegistration.member' }), { key: 'ArrowDown' })
    fireEvent.click(await screen.findByRole('option', { name: 'Pending employee' }))
    fireEvent.change(dialog.getByLabelText('login.ldapUsername'), { target: { value: 'employee' } })
    fireEvent.click(dialog.getByRole('button', { name: 'organizationLdapRegistration.lookup' }))

    expect(await dialog.findByText('Directory employee')).toBeTruthy()
    expect(registrations.lookup).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, { username: 'employee', membershipId: 'pending-a' })
    expect(registrations.confirm).not.toHaveBeenCalled()
    fireEvent.click(dialog.getByRole('button', { name: 'organizationLdapRegistration.confirm' }))
    await waitFor(() => expect(registrations.confirm).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, { attempt: 'scoped-proof' }))

    fireEvent.click(await screen.findByRole('button', { name: 'organizationLdapRegistration.revoke' }))
    const confirmation = within(await screen.findByRole('dialog', { name: 'organizationLdapRegistration.revokeTitle' }))
    expect(registrations.revoke).not.toHaveBeenCalled()
    fireEvent.click(confirmation.getByRole('button', { name: 'organizationLdapRegistration.revoke' }))
    await waitFor(() => expect(registrations.revoke).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, 'registration-a'))
  })

  it.each([true, false])('applies the LDAP binding management permission %s', async (canManage) => {
    api.list.mockResolvedValue({ items: [{ ...ldapConnection, adapterKey: 'ldap' }], total: 1 })
    const active = { id: 'binding-a', userId: 'user-a', displayName: 'Employee A', status: 'ACTIVE' }
    const revoked = { id: 'binding-b', userId: 'user-b', displayName: 'Employee B', status: 'REVOKED' }
    bindings.list.mockResolvedValue({ items: [active, revoked], total: 2 })
    bindings.revoke.mockResolvedValue(null)
    renderConnections(canManage, false)

    fireEvent.click(await screen.findByRole('button', { name: 'organizationLdapBinding.title' }))
    expect(await screen.findByText('Employee A')).toBeTruthy()
    expect(screen.getByText('organizationLdapBinding.status.REVOKED')).toBeTruthy()
    const revoke = screen.queryByRole('button', { name: 'organizationLdapBinding.revoke' })
    if (!canManage) {
      expect(revoke).toBeNull()
      return
    }

    fireEvent.click(revoke!)
    const dialog = within(await screen.findByRole('dialog'))
    expect(bindings.revoke).not.toHaveBeenCalled()
    fireEvent.click(dialog.getByRole('button', { name: 'organizationLdapBinding.revoke' }))
    await waitFor(() => expect(bindings.revoke).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, active.id))
  })
})
