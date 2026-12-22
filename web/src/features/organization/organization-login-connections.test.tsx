// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  list: vi.fn(),
  management: vi.fn(),
  get: vi.fn(),
  create: vi.fn(),
  gatewayTrial: vi.fn(),
  reviseGateway: vi.fn(),
  createLdap: vi.fn(),
  reviseLdap: vi.fn(),
  createFeishu: vi.fn(),
  reviseFeishu: vi.fn(),
  createWorkplace: vi.fn(),
  createDingtalk: vi.fn(),
  reviseDingtalk: vi.fn(),
  ldapRevisions: vi.fn(),
  checkLdapEmployee: vi.fn(),
  writeSecret: vi.fn(),
  test: vi.fn(),
  activate: vi.fn(),
  resume: vi.fn(),
  changeStatus: vi.fn(),
}))

const registrations = vi.hoisted(() => ({ list: vi.fn(), candidates: vi.fn(), lookup: vi.fn(), confirm: vi.fn(), revoke: vi.fn() }))
const feishuRegistrations = vi.hoisted(() => ({ list: vi.fn(), candidates: vi.fn(), register: vi.fn(), revoke: vi.fn() }))
const dingtalkRegistrations = vi.hoisted(() => ({ list: vi.fn(), candidates: vi.fn(), register: vi.fn(), revoke: vi.fn() }))
const bindings = vi.hoisted(() => ({ list: vi.fn(), revoke: vi.fn() }))
const copy = vi.hoisted(() => vi.fn())
vi.mock('@/shared/lib/clipboard', () => ({ useCopyToClipboard: () => [false, copy] }))
vi.mock('@/api/client', () => ({
  organizationConnectionApi: api,
  organizationLdapDirectoryApi: { list: async () => ({ enabled: false, sources: [] }) },
  organizationLdapRegistrationApi: registrations,
  workplaceRegistrationApi: () => feishuRegistrations,
  organizationGatewayRegistrationApi: registrations,
  organizationFeishuRegistrationApi: feishuRegistrations,
  organizationDingtalkRegistrationApi: dingtalkRegistrations,
  organizationLdapBindingApi: bindings,
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { success: vi.fn(), error: vi.fn() } }))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'en' } }),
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
const authentik = {
  ...ldapRevision,
  ldapConfiguration: { ...ldapRevision.ldapConfiguration, directoryType: 'AUTHENTIK', baseDn: 'ou=users,dc=example,dc=org', loginAttribute: 'cn' },
  ldapConnectionCheck: { success: true, revisionId: ldapRevision.id },
}
const testedLdap = { ...ldapConnection, latestRevision: authentik, lastTestedRevisionId: authentik.id }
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

async function showLdapDetails(canManage = true) {
  api.management.mockResolvedValue({ enabled: false, ldapEnabled: true })
  api.list.mockResolvedValue({ items: [{ ...ldapConnection, adapterKey: 'ldap' }], total: 1 })
  renderConnections(canManage, true)
  await showDetails()
}

beforeEach(() => {
  vi.resetAllMocks()
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  api.management.mockResolvedValue({ enabled: true })
  api.list.mockResolvedValue({ items: [{ id: fixture.id, displayName: fixture.displayName, status: fixture.status }], total: 1 })
  api.get.mockResolvedValue(fixture)
  registrations.list.mockResolvedValue({ items: [], total: 0 })
  registrations.candidates.mockResolvedValue({ items: [], total: 0 })
  dingtalkRegistrations.list.mockResolvedValue({ items: [], total: 0 })
  dingtalkRegistrations.candidates.mockResolvedValue({ items: [], total: 0 })
})

afterEach(() => {
  cleanup()
  queryClient.clear()
  window.history.replaceState({}, '', '/')
  vi.unstubAllGlobals()
})

const feishuRevision = {
  id: 'feishu-draft', revision: 1, secretConfigured: false,
  feishuConfiguration: { appId: 'cli_testpilot0001', tenantKeys: ['tenant-a'] },
}
const feishuConnection = {
  id: 'feishu-a', displayName: 'Feishu sign-in', protocol: 'FEISHU', status: 'DRAFT', latestRevision: feishuRevision,
}
const dingtalkRevision = {
  id: 'dingtalk-draft', revision: 1, secretConfigured: false,
  dingtalkConfiguration: { appKey: 'ding_app_key_001' },
}
const dingtalkConnection = {
  id: 'dingtalk-a', displayName: 'DingTalk sign-in', protocol: 'DINGTALK', status: 'DRAFT', latestRevision: dingtalkRevision,
  dingtalkCallbackUrl: 'https://skillhub.example/api/v1/auth/enterprise/dingtalk/callback',
}

describe('OrganizationLoginConnections', () => {
  it.each([['wecom', '100023']])('creates an organization-scoped %s draft without credentials', async (provider, appId) => {
    api.management.mockResolvedValue({ enabled: false, [provider + 'Enabled']: true })
    api.createWorkplace.mockResolvedValue({ id: 'new' })
    renderConnections(true, true)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.wizardWecom' }))
    fireEvent.change(screen.getByLabelText('organizationConnections.name'), { target: { value: ' Work ' } })
    fireEvent.change(screen.getByLabelText('organizationWorkplace.corpId'), { target: { value: ' corp ' } })
    const app = screen.getByLabelText(`organizationWorkplace.${provider}.appId`)
    const submit = screen.getByRole('button', { name: 'organizationConnections.saveDraft' })
    if (provider === 'wecom') {
      fireEvent.change(app, { target: { value: 'not-an-agent-id' } })
      expect(submit.hasAttribute('disabled')).toBe(true)
    }
    fireEvent.change(app, { target: { value: appId } })
    fireEvent.click(submit)
    await waitFor(() => expect(api.createWorkplace).toHaveBeenCalledWith('org-a', provider, {
      displayName: 'Work', configuration: { corpId: 'corp', appId },
    }))
  })

  it.each([false, true])('requires a live trial for the exact draft before activation (passed=%s)', async (passed) => {
    api.management.mockResolvedValue({ wecomEnabled: true })
    const item = { id: 'wx', adapterKey: 'wecom', displayName: 'WeCom', status: 'DRAFT' }
    api.list.mockResolvedValue({ items: [item], total: 1 })
    api.get.mockResolvedValue({ ...item, protocol: 'WECOM', health: { status: 'SUCCEEDED' }, lastTestedRevisionId: passed ? 'current' : 'old',
      latestRevision: { id: 'current', revision: 2, secretConfigured: true, wecomConfiguration: { corpId: 'c', appId: '123' } } })
    feishuRegistrations.list.mockResolvedValue({ items: [], total: 0 })
    renderConnections(true, false)
    await showDetails()
    expect(screen.getByRole('button', { name: 'organizationWorkplace.trial' }).hasAttribute('disabled')).toBe(false)
    expect(!!screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBe(passed)
    expect(screen.queryByRole('button', { name: 'organizationFeishu.writeSecret' })).toBeNull()
  })

  it('requires a browser trial and retains the trusted issuer and audience when rotating gateway keys', async () => {
    const trust = { issuer: 'https://gateway.example', loginUrl: 'https://gateway.example/start', audience: 'skillhub',
      keys: [{ kid: 'current', publicKey: 'QUJD', expiresAt: '2099-02-03T04:05:06Z' }] }
    api.management.mockResolvedValue({ gatewayEnabled: true })
    api.list.mockResolvedValue({ items: [{ id: fixture.id, displayName: fixture.displayName, adapterKey: 'gateway', status: 'DRAFT' }], total: 1 })
    api.get.mockResolvedValue({ ...fixture, protocol: 'GATEWAY', gatewayCallbackUrl: 'https://skills.example/callback',
      latestRevision: { id: 'draft-a', revision: 2, gatewayConfiguration: trust } })
    api.gatewayTrial.mockResolvedValue({ authorizationUrl: 'http://untrusted.example/' })
    renderConnections(true, true)
    await showDetails()
    expect(screen.queryByRole('button', { name: 'organizationConnections.writeSecret' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'organizationGateway.trial' }))
    expect((await screen.findByRole('alert')).textContent).toBe('organizationSamlAdmin.trialError')
    expect(api.gatewayTrial).toHaveBeenCalledWith('org-a', fixture.id, expect.objectContaining({ revision: 'draft-a' }))
    expect(api.test).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.edit' }))
    expect(screen.getByLabelText('organizationConnections.issuer').hasAttribute('readonly')).toBe(true)
    expect(screen.getByLabelText('organizationGateway.audience').hasAttribute('readonly')).toBe(true)
    fireEvent.click(screen.getByRole('button', { name: 'organizationGateway.add' }))
    fireEvent.change(screen.getAllByLabelText('organizationGateway.kid')[1], { target: { value: 'next' } })
    fireEvent.change(screen.getAllByLabelText('organizationGateway.publicKey')[1], { target: { value: 'REVG' } })
    fireEvent.change(screen.getAllByLabelText('organizationGateway.expires')[1], { target: { value: '2099-05-06T00:00' } })
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.saveDraft' }))
    await waitFor(() => expect(api.reviseGateway).toHaveBeenCalledWith('org-a', fixture.id, {
      expectedRevisionId: 'draft-a', configuration: { ...trust, keys: [
        { ...trust.keys[0], expiresAt: '2099-02-03T04:05:06.000Z' },
        { kid: 'next', publicKey: 'REVG', expiresAt: '2099-05-06T00:00:00.000Z' },
      ] },
    }))
  })

  it('creates a Feishu connection with app id and tenant keys', async () => {
    api.list.mockResolvedValue({ items: [{ id: 'feishu-a', displayName: 'Feishu sign-in', adapterKey: 'feishu', status: 'DRAFT' }], total: 1 })
    api.get.mockResolvedValue(feishuConnection)
    api.createFeishu.mockResolvedValue(feishuConnection)
    renderConnections(true, true)

    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.wizardFeishu' }))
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


  it('creates a DingTalk connection with app key and advanced endpoints', async () => {
    api.list.mockResolvedValue({ items: [{ id: 'dingtalk-a', displayName: 'DingTalk sign-in', adapterKey: 'dingtalk', status: 'DRAFT' }], total: 1 })
    api.get.mockResolvedValue(dingtalkConnection)
    api.createDingtalk.mockResolvedValue(dingtalkConnection)
    renderConnections(true, true)

    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.wizardDingtalk' }))
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.change(dialog.getByLabelText('organizationConnections.name'), { target: { value: 'DingTalk sign-in' } })
    fireEvent.change(dialog.getByLabelText('organizationDingtalk.appKey'), { target: { value: 'ding_app_key_001' } })
    fireEvent.change(dialog.getByLabelText('organizationDingtalk.authorizeUri'), { target: { value: 'https://login.dingtalk.com/oauth2/auth' } })
    fireEvent.change(dialog.getByLabelText('organizationDingtalk.corpTokenUri'), { target: { value: 'https://api.dingtalk.com/gettoken' } })
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.saveDraft' }))

    await waitFor(() => expect(api.createDingtalk).toHaveBeenCalledExactlyOnceWith('org-a', {
      displayName: 'DingTalk sign-in',
      configuration: {
        appKey: 'ding_app_key_001',
        authorizeUri: 'https://login.dingtalk.com/oauth2/auth',
        tokenUri: undefined,
        userInfoUri: undefined,
        corpTokenUri: 'https://api.dingtalk.com/gettoken',
        corpMemberUri: undefined,
      },
    }))
  })

  it('revises DingTalk endpoints while keeping the app key read-only', async () => {
    api.list.mockResolvedValue({ items: [{ ...dingtalkConnection, adapterKey: 'dingtalk' }], total: 1 })
    api.get.mockResolvedValue(dingtalkConnection)
    api.reviseDingtalk.mockResolvedValue(dingtalkConnection)
    renderConnections(true, false)

    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.edit' }))
    const dialog = within(await screen.findByRole('dialog'))
    const appKey = dialog.getByLabelText<HTMLInputElement>('organizationDingtalk.appKey')
    expect(appKey.readOnly).toBe(true)
    expect(appKey.value).toBe('ding_app_key_001')
    fireEvent.change(dialog.getByLabelText('organizationDingtalk.tokenUri'), { target: { value: 'https://api.dingtalk.com/v1/oauth2/userAccessToken' } })
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.saveDraft' }))

    await waitFor(() => expect(api.reviseDingtalk).toHaveBeenCalledExactlyOnceWith('org-a', 'dingtalk-a', {
      expectedRevisionId: 'dingtalk-draft',
      configuration: {
        appKey: 'ding_app_key_001',
        authorizeUri: undefined,
        tokenUri: 'https://api.dingtalk.com/v1/oauth2/userAccessToken',
        userInfoUri: undefined,
        corpTokenUri: undefined,
        corpMemberUri: undefined,
      },
    }))
  })

  it('shows the DingTalk callback URL, secret hint, and live trial target', async () => {
    const location = { pathname: '/dashboard/organizations/org-a', search: '?section=identity&view=login', href: '' }
    vi.stubGlobal('location', location)
    const tested = { ...dingtalkConnection, latestRevision: { ...dingtalkRevision, secretConfigured: true } }
    api.list.mockResolvedValue({ items: [{ ...tested, adapterKey: 'dingtalk' }], total: 1 })
    api.get.mockResolvedValue(tested)
    renderConnections(true, true)

    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))
    expect(await screen.findByText(dingtalkConnection.dingtalkCallbackUrl)).toBeTruthy()
    expect(screen.getByText('organizationDingtalk.callback')).toBeTruthy()
    expect(screen.getByText('organizationDingtalk.callbackHint')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'organizationDingtalk.copyCallback' }))
    await waitFor(() => expect(copy).toHaveBeenCalledExactlyOnceWith(dingtalkConnection.dingtalkCallbackUrl))

    fireEvent.click(screen.getByRole('button', { name: 'organizationDingtalk.trial' }))
    expect(location.href).toBe('/api/v1/organizations/org-a/login-connections/dingtalk-a/dingtalk-trial'
      + `?revisionId=dingtalk-draft&returnTo=${encodeURIComponent('/dashboard/organizations/org-a?section=identity&view=login')}`)

    fireEvent.click(screen.getByRole('button', { name: 'organizationDingtalk.writeSecret' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText('organizationDingtalk.secretHint')).toBeTruthy()
    expect(dialog.getByLabelText<HTMLInputElement>('organizationDingtalk.appSecret').type).toBe('password')
    expect(dialog.queryByDisplayValue(/secret/i)).toBeNull()
  })

  it.each(['passed', 'unavailable'] as const)('reports DingTalk trial feedback %s', async (result) => {
    window.history.replaceState({}, '', `/dashboard/organizations/org-a?dingtalkTrial=${result}`)
    renderConnections(true, true)
    const feedback = await screen.findByText(result === 'passed' ? 'organizationDingtalk.trialPassed' : 'organizationDingtalk.trialFailed')
    expect(feedback.getAttribute('role')).toBe(result === 'passed' ? 'status' : 'alert')
  })

  it('registers a DingTalk employee through the DingTalk registration endpoints', async () => {
    const activeRevision = { ...dingtalkRevision, id: 'dingtalk-active', secretConfigured: true }
    const active = { ...dingtalkConnection, status: 'ACTIVE', activeRevisionId: activeRevision.id, activeRevision, latestRevision: activeRevision }
    api.list.mockResolvedValue({ items: [{ ...active, adapterKey: 'dingtalk' }], total: 1 })
    api.get.mockResolvedValue(active)
    dingtalkRegistrations.register.mockResolvedValue({ id: 'registration-a', status: 'PENDING' })
    renderConnections(true, true)

    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))
    expect(await screen.findByRole('region', { name: 'organizationDingtalkRegistration.title' })).toBeTruthy()
    fireEvent.click(await screen.findByRole('button', { name: 'organizationDingtalkRegistration.add' }))
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.change(dialog.getByLabelText('organizationDingtalkRegistration.subject'), { target: { value: 'union-id-1' } })
    fireEvent.change(dialog.getByLabelText('organizationDingtalkRegistration.displayName'), { target: { value: 'Ding employee' } })
    fireEvent.click(dialog.getByRole('button', { name: 'organizationLdapRegistration.confirm' }))

    await waitFor(() => expect(dingtalkRegistrations.register).toHaveBeenCalledExactlyOnceWith('org-a', 'dingtalk-a', {
      expectedRevisionId: 'dingtalk-active', subject: 'union-id-1', displayName: 'Ding employee',
    }))
    expect(dingtalkRegistrations.list).toHaveBeenCalledWith('org-a', 'dingtalk-a', 0, 20, expect.any(AbortSignal))
    expect(feishuRegistrations.register).not.toHaveBeenCalled()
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
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.wizardLdap' }))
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

  it('requires a custom login attribute and separate employee evidence before activation', async () => {
    api.management.mockResolvedValue({ ldapEnabled: true })
    api.createLdap.mockResolvedValue(ldapConnection)
    renderConnections(true, true)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.wizardLdap' }))
    const dialog = within(screen.getByRole('dialog'))
    fireEvent.keyDown(dialog.getByRole('combobox'), { key: 'ArrowDown' })
    fireEvent.click(await screen.findByRole('option', { name: 'organizationLdapConnection.types.CUSTOM' }))
    fireEvent.change(dialog.getByLabelText('organizationConnections.name'), { target: { value: 'Staff' } })
    for (const name of ['authority', 'url', 'baseDn', 'bindDn'] as const) {
      fireEvent.change(dialog.getByLabelText(`organizationLdapConnection.fields.${name}`), { target: { value: ldapRevision.ldapConfiguration[name] } })
    }
    const save = dialog.getByRole<HTMLButtonElement>('button', { name: 'organizationConnections.saveDraft' })
    expect(save.disabled).toBe(true)
    fireEvent.change(dialog.getByLabelText('organizationLdapConnection.fields.loginAttribute'), { target: { value: 'staffLogin' } })
    fireEvent.click(save)
    await waitFor(() => expect(api.createLdap).toHaveBeenCalledWith('org-a', { displayName: 'Staff',
      configuration: { ...ldapRevision.ldapConfiguration, directoryType: 'CUSTOM', loginAttribute: 'staffLogin' } }))
  })

  it('blocks a custom version with a passing connection test but no unique employee check', async () => {
    api.get.mockResolvedValue({ ...testedLdap, latestRevision: { ...authentik,
      ldapConfiguration: { ...authentik.ldapConfiguration, directoryType: 'CUSTOM', loginAttribute: 'staffLogin' } } })
    await showLdapDetails()
    expect(screen.getByLabelText('organizationLdapConnection.sampleLogin')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
  })

  it('uses the authentik user subtree verbatim, fixes the login attribute and explains the stable identifier', async () => {
    api.management.mockResolvedValue({ ldapEnabled: true })
    api.createLdap.mockResolvedValue(ldapConnection)
    renderConnections(true, true)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.wizardLdap' }))
    const dialog = within(screen.getByRole('dialog'))
    fireEvent.keyDown(dialog.getByRole('combobox'), { key: 'ArrowDown' })
    fireEvent.click(await screen.findByRole('option', { name: 'organizationLdapConnection.types.AUTHENTIK' }))
    expect(dialog.getByText('organizationLdapConnection.mapping.AUTHENTIK')).toBeTruthy()
    expect(dialog.getByText('organizationLdapConnection.baseHint')).toBeTruthy()
    const login = dialog.getByLabelText<HTMLInputElement>('organizationLdapConnection.fields.loginAttribute')
    expect(login.readOnly).toBe(true)
    expect(login.value).toBe('cn')
    fireEvent.change(dialog.getByLabelText('organizationConnections.name'), { target: { value: 'Staff' } })
    for (const name of ['authority', 'url', 'baseDn', 'bindDn'] as const) {
      fireEvent.change(dialog.getByLabelText(`organizationLdapConnection.fields.${name}`), { target: { value: authentik.ldapConfiguration[name] } })
    }
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.saveDraft' }))
    await waitFor(() => expect(api.createLdap).toHaveBeenCalledExactlyOnceWith('org-a', { displayName: 'Staff', configuration: authentik.ldapConfiguration }))
  })

  it('keeps employee checks read-only, allows correction and requires both results again after retesting', async () => {
    api.get.mockResolvedValue(testedLdap)
    api.checkLdapEmployee.mockImplementation(async (_org, _connection, revisionId, { username }) => {
      const result = username === 'MiXeD*(Name)' ? { revisionId, success: true } : { revisionId, success: false, failureReason: 'LDAP_NOT_FOUND' }
      api.get.mockResolvedValue({ ...testedLdap, latestRevision: { ...authentik, ldapEmployeeCheck: result } })
      return result
    })
    api.test.mockImplementation(async () => {
      api.get.mockResolvedValue(testedLdap)
      return authentik.ldapConnectionCheck
    })
    await showLdapDetails()
    const draft = within(screen.getByRole('region', { name: 'organizationConnections.draftRevision' }))
    const sample = draft.getByLabelText<HTMLInputElement>('organizationLdapConnection.sampleLogin')
    const check = draft.getByRole<HTMLButtonElement>('button', { name: 'organizationLdapConnection.checkEmployee' })
    const activate = () => draft.queryByRole('button', { name: 'organizationConnections.action.activate' })
    expect(activate()).toBeNull()
    expect(check.disabled).toBe(true)
    expect(sample.form?.querySelector('input[type=password]')).toBeNull()
    fireEvent.change(sample, { target: { value: 'wrong' } })
    fireEvent.click(check)
    expect(await draft.findByText('organizationLdapConnection.failure.LDAP_NOT_FOUND')).toBeTruthy()
    expect(draft.getByText('organizationLdapConnection.subjectCheck').nextElementSibling?.textContent).toBe('organizationLdapConnection.notRun')
    expect(activate()).toBeNull()
    fireEvent.change(sample, { target: { value: 'MiXeD*(Name)' } })
    fireEvent.click(check)
    await waitFor(() => expect(activate()).toBeTruthy())
    expect(api.checkLdapEmployee).toHaveBeenLastCalledWith('org-a', ldapConnection.id, authentik.id, { username: 'MiXeD*(Name)' })
    expect(registrations.lookup).not.toHaveBeenCalled()
    expect(registrations.confirm).not.toHaveBeenCalled()
    expect(sample.value).toBe('')
    expect(draft.getByText('organizationOnboardingOverview.noRevisionLogin')).toBeTruthy()
    fireEvent.click(draft.getByRole('button', { name: 'organizationConnections.test' }))
    await waitFor(() => expect(activate()).toBeNull())
    expect(draft.getByText('organizationLdapConnection.lookup').nextElementSibling?.textContent).toBe('organizationLdapConnection.notRun')
  })

  it('ignores stale evidence from another version and never echoes rejected sample data', async () => {
    api.get.mockResolvedValue({ ...testedLdap, latestRevision: { ...authentik, ldapEmployeeCheck: { revisionId: 'other', success: true } } })
    api.checkLdapEmployee.mockRejectedValue(new Error('raw details from directory'))
    await showLdapDetails()
    fireEvent.change(screen.getByLabelText('organizationLdapConnection.sampleLogin'), { target: { value: 'sample-name' } })
    fireEvent.click(screen.getByRole('button', { name: 'organizationLdapConnection.checkEmployee' }))
    expect(await screen.findByText('organizationLdapConnection.requestFailed')).toBeTruthy()
    expect(screen.queryByText(/raw details/)).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    expect(queryClient.getMutationCache().getAll()).toEqual([])
  })

  it.each(['connection', 'employee'])('clears activation and employee evidence when approval is withdrawn before a %s recheck', async (stage) => {
    const failed = { revisionId: authentik.id, success: false, failureReason: 'LDAP_TARGET' }
    api.get.mockResolvedValue({ ...testedLdap, latestRevision: { ...authentik, ldapEmployeeCheck: authentik.ldapConnectionCheck } })
    const recheck = stage === 'connection' ? api.test : api.checkLdapEmployee
    recheck.mockImplementation(async () => {
      api.get.mockResolvedValue({ ...ldapConnection, latestRevision: { ...authentik, ldapConnectionCheck: failed } })
      return failed
    })
    await showLdapDetails()
    const draft = within(screen.getByRole('region', { name: 'organizationConnections.draftRevision' }))
    expect(draft.getByRole('button', { name: 'organizationConnections.action.activate' })).toBeTruthy()
    if (stage === 'employee') {
      fireEvent.change(draft.getByLabelText('organizationLdapConnection.sampleLogin'), { target: { value: 'sample' } })
      fireEvent.click(draft.getByRole('button', { name: 'organizationLdapConnection.checkEmployee' }))
    } else {
      fireEvent.click(draft.getByRole('button', { name: 'organizationConnections.test' }))
    }
    expect((await draft.findByRole('alert')).textContent).toBe('organizationLdapConnection.failure.LDAP_TARGET')
    expect(draft.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    expect(draft.queryByLabelText('organizationLdapConnection.sampleLogin')).toBeNull()
    for (const step of ['lookup', 'subjectCheck']) {
      expect(draft.getByText(`organizationLdapConnection.${step}`).nextElementSibling?.textContent).toBe('organizationLdapConnection.notRun')
    }
  })

  it('shows a failed basic stage with no employee checks and keeps the live revision independent', async () => {
    const live = { ...authentik, id: 'live', revision: 1, lastSuccessfulLoginAt: '2026-11-30T11:00:00Z',
      ldapConnectionCheck: { revisionId: 'live', success: true }, ldapEmployeeCheck: { revisionId: 'live', success: true } }
    api.get.mockResolvedValue({ ...testedLdap, status: 'ACTIVE', activeRevision: live, activeRevisionId: live.id,
      latestRevision: { ...authentik, ldapConnectionCheck: { revisionId: authentik.id, success: false, failureReason: 'LDAP_SERVICE_BIND' } } })
    await showLdapDetails()
    const active = within(screen.getByRole('region', { name: 'organizationConnections.activeRevision' }))
    const draft = within(screen.getByRole('region', { name: 'organizationConnections.draftRevision' }))
    expect(active.getByText('organizationOnboardingOverview.activeRevisionLogin').nextElementSibling?.querySelector('time')?.dateTime).toBe(live.lastSuccessfulLoginAt)
    expect(active.getByRole('button', { name: 'organizationConnections.test' })).toBeTruthy()
    expect(active.getByRole('button', { name: 'organizationConnections.action.suspend' })).toBeTruthy()
    expect(draft.getByText('organizationLdapConnection.failure.LDAP_SERVICE_BIND')).toBeTruthy()
    expect(draft.getByText('organizationLdapConnection.lookup').nextElementSibling?.textContent).toBe('organizationLdapConnection.notRun')
    expect(screen.queryByLabelText('organizationLdapConnection.sampleLogin')).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
  })

  it.each(['OPENLDAP', 'ACTIVE_DIRECTORY'])('warns on an invalid identifier but still allows %s activation', async (directoryType) => {
    api.get.mockResolvedValue({ ...testedLdap, latestRevision: { ...authentik, ldapConfiguration: { ...ldapRevision.ldapConfiguration, directoryType },
      ldapEmployeeCheck: { revisionId: authentik.id, success: false, failureReason: 'LDAP_INVALID_SUBJECT' } } })
    await showLdapDetails()
    expect(screen.getByText(/organizationLdapConnection.optionalWarning/)).toBeTruthy()
    expect(screen.getByText('organizationLdapConnection.lookup').nextElementSibling?.textContent).toBe('organizationOnboardingOverview.probeStatus.SUCCEEDED')
    expect(screen.getByText('organizationLdapConnection.subjectCheck').nextElementSibling?.textContent).toBe('organizationOnboardingOverview.probeStatus.FAILED')
    expect(screen.getByRole('button', { name: 'organizationConnections.action.activate' })).toBeTruthy()
  })

  it.each(['OPENLDAP', 'ACTIVE_DIRECTORY'])('keeps the optional warning on active %s and allows resume after a failed employee check', async (directoryType) => {
    const live = { ...ldapRevision, id: 'live', revision: 2, ldapConfiguration: { ...ldapRevision.ldapConfiguration, directoryType },
      ldapConnectionCheck: { revisionId: 'live', success: true }, ldapEmployeeCheck: { revisionId: 'live', success: false, failureReason: 'LDAP_NOT_FOUND' } }
    const connection = { ...ldapConnection, status: 'ACTIVE', activeRevision: live, activeRevisionId: live.id,
      latestRevision: { ...ldapRevision, ldapConfiguration: live.ldapConfiguration }, lastTestedRevisionId: ldapRevision.id }
    api.get.mockResolvedValue(connection)
    await showLdapDetails()
    const active = within(screen.getByRole('region', { name: 'organizationConnections.activeRevision' }))
    expect(active.getByText(/organizationLdapConnection.optionalWarning/)).toBeTruthy()
    api.get.mockResolvedValue({ ...connection, status: 'SUSPENDED' })
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.refresh' }))
    const paused = within(await screen.findByRole('region', { name: 'organizationConnections.previousRevision' }))
    expect(paused.getByRole('button', { name: 'organizationConnections.action.resume' })).toBeTruthy()
    expect(paused.queryByText(/organizationLdapConnection.resume/)).toBeNull()
  })

  it('shows saved checks to a secret writer without offering directory queries or activation', async () => {
    api.get.mockResolvedValue(testedLdap)
    await showLdapDetails(false)
    expect(screen.getByText('organizationOnboardingOverview.probeStatus.SUCCEEDED')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizationConnections.test' })).toBeNull()
    expect(screen.queryByLabelText('organizationLdapConnection.sampleLogin')).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    expect(screen.getByRole('button', { name: 'organizationLdapConnection.writeSecret' })).toBeTruthy()
  })

  it.each([true, false])('uses the paused authentik version’s own checks for resume (employee passed: %s)', async (success) => {
    const previous = { ...authentik, id: 'paused', revision: 2, ldapConnectionCheck: { revisionId: 'paused', success: true },
      ldapEmployeeCheck: { revisionId: 'paused', success } }
    api.get.mockResolvedValue({ ...testedLdap, status: 'SUSPENDED', activeRevisionId: previous.id, activeRevision: previous })
    await showLdapDetails()
    const paused = within(screen.getByRole('region', { name: 'organizationConnections.previousRevision' }))
    expect(!!paused.queryByRole('button', { name: 'organizationConnections.action.resume' })).toBe(success)
    expect(!!paused.queryByText('organizationLdapConnection.resumeTest')).toBe(!success)
    expect(paused.queryByText('organizationLdapConnection.retest')).toBeNull()
    expect(paused.queryByLabelText('organizationLdapConnection.sampleLogin')).toBeNull()
    expect(paused.getByRole('button', { name: 'organizationConnections.test' })).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.edit' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByRole<HTMLButtonElement>('combobox').disabled).toBe(true)
    expect(dialog.getByLabelText<HTMLInputElement>('organizationLdapConnection.fields.authority').readOnly).toBe(true)
    expect(dialog.getByLabelText<HTMLInputElement>('organizationLdapConnection.fields.url').readOnly).toBe(false)
  })

  it('guides a paused authentik revision from missing checks to resume even when a newer draft passed', async () => {
    const previous = { ...ldapRevision, id: 'paused', revision: 2, ldapConfiguration: authentik.ldapConfiguration }
    const paused = { ...testedLdap, status: 'SUSPENDED', activeRevisionId: previous.id, activeRevision: previous,
      latestRevision: { ...authentik, ldapEmployeeCheck: authentik.ldapConnectionCheck } }
    const result = { revisionId: previous.id, success: true }
    const tested = { ...paused, lastTestedRevisionId: previous.id, activeRevision: { ...previous, ldapConnectionCheck: result } }
    api.get.mockResolvedValue(paused)
    api.test.mockImplementation(async () => {
      api.get.mockResolvedValue(tested)
      return result
    })
    api.checkLdapEmployee.mockImplementation(async () => {
      api.get.mockResolvedValue({ ...tested, activeRevision: { ...tested.activeRevision, ldapEmployeeCheck: result } })
      return result
    })
    await showLdapDetails()
    const section = within(screen.getByRole('region', { name: 'organizationConnections.previousRevision' }))
    expect(section.getByText('organizationLdapConnection.resumeTest')).toBeTruthy()
    expect(section.queryByRole('button', { name: 'organizationConnections.action.resume' })).toBeNull()
    fireEvent.click(section.getByRole('button', { name: 'organizationConnections.test' }))
    const sample = await section.findByLabelText<HTMLInputElement>('organizationLdapConnection.sampleLogin')
    await waitFor(() => expect(sample.disabled).toBe(false))
    expect(api.test).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, previous.id)
    expect(section.getByText('organizationLdapConnection.resumeEmployee')).toBeTruthy()
    expect(section.queryByRole('button', { name: 'organizationConnections.action.resume' })).toBeNull()
    fireEvent.change(sample, { target: { value: 'sample' } })
    fireEvent.click(section.getByRole('button', { name: 'organizationLdapConnection.checkEmployee' }))
    const resume = await section.findByRole<HTMLButtonElement>('button', { name: 'organizationConnections.action.resume' })
    await waitFor(() => expect(resume.disabled).toBe(false))
    expect(api.checkLdapEmployee).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, previous.id, { username: 'sample' })
    expect(section.queryByText(/organizationLdapConnection.resume/)).toBeNull()
    fireEvent.click(resume)
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.action.resume' }))
    await waitFor(() => expect(api.resume).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, previous.id))
  })

  it('requires fresh checks on the selected historical authentik revision and never uses a draft’s success', async () => {
    const old = { ...authentik, id: 'old', revision: 1, ldapConnectionCheck: { revisionId: 'old', success: true } }
    const passed = { ...old, ldapEmployeeCheck: { revisionId: old.id, success: true } }
    api.get.mockResolvedValue({ ...testedLdap, latestRevision: { ...authentik, ldapEmployeeCheck: authentik.ldapConnectionCheck } })
    api.ldapRevisions.mockResolvedValue({ items: [authentik, passed], total: 2 })
    api.test.mockImplementation(async () => {
      api.get.mockResolvedValue({ ...testedLdap, lastTestedRevisionId: old.id })
      api.ldapRevisions.mockResolvedValue({ items: [authentik, old], total: 2 })
      return old.ldapConnectionCheck
    })
    api.checkLdapEmployee.mockImplementation(async () => {
      api.ldapRevisions.mockResolvedValue({ items: [authentik, passed], total: 2 })
      return passed.ldapEmployeeCheck
    })
    await showLdapDetails()
    fireEvent.click(screen.getByRole('button', { name: 'organizationLdapConnection.history' }))
    fireEvent.keyDown(await screen.findByRole('combobox', { name: 'organizationLdapConnection.historyVersion' }), { key: 'ArrowDown' })
    fireEvent.click(await screen.findByRole('option', { name: 'organizationLdapConnection.version' }))
    const historical = within(await screen.findByRole('region', { name: 'organizationLdapConnection.version' }))
    expect(historical.getByText('organizationLdapConnection.retest')).toBeTruthy()
    expect(historical.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    fireEvent.click(historical.getByRole('button', { name: 'organizationConnections.test' }))
    const sample = await historical.findByLabelText<HTMLInputElement>('organizationLdapConnection.sampleLogin')
    await waitFor(() => expect(sample.disabled).toBe(false))
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    fireEvent.change(sample, { target: { value: 'Sample' } })
    fireEvent.click(historical.getByRole('button', { name: 'organizationLdapConnection.checkEmployee' }))
    const activate = await historical.findByRole<HTMLButtonElement>('button', { name: 'organizationConnections.action.activate' })
    await waitFor(() => expect(activate.disabled).toBe(false))
    expect(api.checkLdapEmployee).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, old.id, { username: 'Sample' })
    fireEvent.click(activate)
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.action.activate' }))
    await waitFor(() => expect(api.activate).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, old.id))
  })

  it.each([
    { change: 'type', directoryType: 'ACTIVE_DIRECTORY', authority: 'staff', compatible: false },
    { change: 'realm', directoryType: 'OPENLDAP', authority: 'former', compatible: false },
    { change: 'endpoint', directoryType: 'OPENLDAP', authority: 'staff', compatible: true },
  ])('edits the correct LDAP configuration after first activating a historical version with a different $change', async ({ directoryType, authority, compatible }) => {
    const previous = { ...ldapRevision, id: 'ldap-previous', revision: 2,
      ldapConfiguration: { directoryType, authority, url: 'ldaps://previous.example.org', baseDn: 'ou=staff,dc=example,dc=org',
        bindDn: 'cn=previous,dc=example,dc=org', loginAttribute: 'employeeNumber' } }
    const tested = { ...previous, ldapConnectionCheck: { success: true, revisionId: previous.id } }
    api.management.mockResolvedValue({ enabled: false, ldapEnabled: true })
    api.list.mockResolvedValue({ items: [{ ...ldapConnection, adapterKey: 'ldap' }], total: 1 })
    api.get.mockResolvedValue(ldapConnection)
    api.ldapRevisions.mockResolvedValue({ items: [ldapRevision, previous], total: 2 })
    api.activate.mockImplementation(async () => {
      const activated = { ...ldapConnection, status: 'ACTIVE', activeRevisionId: previous.id, activeRevision: tested, lastTestedRevisionId: previous.id }
      api.get.mockResolvedValue(activated)
      return activated
    })
    api.test.mockImplementation(async () => {
      api.get.mockResolvedValue({ ...ldapConnection, lastTestedRevisionId: previous.id })
      api.ldapRevisions.mockResolvedValue({ items: [ldapRevision, tested], total: 2 })
      return tested.ldapConnectionCheck
    })
    renderConnections(true, true)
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
    const activate = await historical.findByRole<HTMLButtonElement>('button', { name: 'organizationConnections.action.activate' })
    await waitFor(() => expect(activate.disabled).toBe(false))
    fireEvent.click(activate)
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.action.activate' }))
    await waitFor(() => expect(api.activate).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, previous.id))
    await screen.findByText('organizationConnections.feedback.activate')
    const draft = within(screen.getByRole('region', { name: 'organizationConnections.draftRevision' }))
    expect(!!draft.queryByRole('button', { name: 'organizationLdapConnection.writeSecret' })).toBe(compatible)
    expect(!!draft.queryByRole('button', { name: 'organizationConnections.test' })).toBe(compatible)
    expect(!!draft.queryByText('organizationLdapConnection.incompatible')).toBe(!compatible)
    fireEvent.click(draft.getByRole('button', { name: 'organizationConnections.edit' }))
    const editor = within(await screen.findByRole('dialog'))
    const source = compatible ? ldapRevision.ldapConfiguration : previous.ldapConfiguration
    expect(editor.getByRole<HTMLButtonElement>('combobox').disabled).toBe(true)
    expect(editor.getByText(`organizationLdapConnection.mapping.${source.directoryType}`)).toBeTruthy()
    const realm = editor.getByLabelText<HTMLInputElement>('organizationLdapConnection.fields.authority')
    expect(realm.readOnly).toBe(true)
    expect(realm.value).toBe(source.authority)
    expect(editor.getByLabelText<HTMLInputElement>('organizationLdapConnection.fields.url').value).toBe(source.url)
    const url = 'ldaps://rotated.example.org'
    fireEvent.change(editor.getByLabelText('organizationLdapConnection.fields.url'), { target: { value: url } })
    fireEvent.click(editor.getByRole('button', { name: 'organizationConnections.saveDraft' }))
    await waitFor(() => expect(api.reviseLdap).toHaveBeenCalledExactlyOnceWith('org-a', ldapConnection.id, {
      expectedRevisionId: ldapRevision.id, configuration: { ...source, url },
    }))
  })

  it.each(['edit', 'secret'])('blocks an open LDAP %s when first activation changes the locked identity without changing the draft', async (kind) => {
    api.get.mockResolvedValue(ldapConnection)
    await showLdapDetails()
    const secret = kind === 'secret'
    const writeSecret = 'organizationLdapConnection.writeSecret'
    fireEvent.click(screen.getByRole('button', { name: secret ? writeSecret : 'organizationConnections.edit' }))
    const editor = within(await screen.findByRole('dialog'))
    const field = editor.getByLabelText(secret ? 'organizationLdapConnection.secret' : 'organizationLdapConnection.fields.authority')
    fireEvent.change(field, { target: { value: secret ? 'fake-password' : 'edited' } })
    const active = { ...authentik, id: 'previous', revision: 2 }
    act(() => {
      queryClient.setQueryData(['organizations', 'viewer-a', 'detail', 'org-a', 'login-connections', 'connection', ldapConnection.id],
        { ...ldapConnection, status: 'ACTIVE', activeRevisionId: active.id, activeRevision: active })
    })
    expect((await editor.findByRole('alert')).textContent).toBe('organizationConnections.staleDraft')
    const submit = editor.getByRole<HTMLButtonElement>('button', { name: secret ? writeSecret : 'organizationConnections.saveDraft' })
    expect(submit.disabled).toBe(true)
    fireEvent.submit(submit.form!)
    expect(api.reviseLdap).not.toHaveBeenCalled()
    expect(api.writeSecret).not.toHaveBeenCalled()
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
