/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'
import { EnterpriseLoginEntry } from './enterprise-login-entry'
import { getEnterpriseLoginRecovery, rememberEnterpriseLogin } from './enterprise-login-recovery'

const { discoverEnterprise, loginEnterpriseLdap } = vi.hoisted(() => ({ discoverEnterprise: vi.fn(), loginEnterpriseLdap: vi.fn() }))

vi.mock('@/api/client', () => ({
  authApi: { discoverEnterprise, loginEnterpriseLdap },
  ApiError: class ApiError extends Error {},
}))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

function renderEntry(props: React.ComponentProps<typeof EnterpriseLoginEntry> = {}, client = new QueryClient()) {
  return render(<EnterpriseLoginEntry {...props} />, {
    wrapper: ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>,
  })
}

describe('EnterpriseLoginEntry', () => {
  afterEach(() => {
    cleanup()
    discoverEnterprise.mockReset()
    loginEnterpriseLdap.mockReset()
    vi.unstubAllGlobals()
    window.sessionStorage.clear()
  })

  it.each(['WECOM', 'DINGTALK'])('shows only local organization %s actions', async protocol => {
    discoverEnterprise.mockResolvedValueOnce({ publicMethods: [], organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [
        { protocol, displayName: 'Employees', actionUrl: '/api/v1/auth/enterprise/opaque/start' },
        { protocol, displayName: 'External', actionUrl: 'https://other.example/start' },
        { protocol, displayName: 'Public', actionUrl: '/oauth2/authorization/dingtalk' },
      ],
    }] })
    renderEntry({ organization: 'acme' })
    const button = await screen.findByRole('button', { name: 'Employees' })
    const label = protocol === 'DINGTALK' ? 'organizationDingtalk.protocol' : `organizationOnboardingOverview.protocol.${protocol}`
    expect(button.getAttribute('aria-describedby')).toEqual(screen.getByText(label).id)
    expect(screen.queryByRole('button', { name: /External|Public/ })).toBeNull()
  })

  it('submits only the normalized domain and focuses the differently named organization before its actions', async () => {
    discoverEnterprise.mockResolvedValueOnce({
      publicMethods: [],
      organizations: [{
        slug: 'acme',
        displayName: 'Acme',
        loginOptions: [{ displayName: 'Acme SSO', actionUrl: '/api/v1/auth/enterprise/opaque/start' }],
      }],
    })

    const client = new QueryClient()
    renderEntry({ returnTo: '/dashboard' }, client)
    fireEvent.change(screen.getByLabelText('login.enterpriseEmail'), { target: { value: 'employee+research@EXAMPLE.COM' } })
    expect(discoverEnterprise).not.toHaveBeenCalled()
    screen.getByRole('button', { name: 'login.enterpriseFind' }).focus()
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))

    await waitFor(() => expect(screen.getByRole('button', { name: 'Acme SSO' })).toBeTruthy())
    expect(document.activeElement).toBe(screen.getByRole('heading', { name: 'Acme' }))
    expect(screen.getByRole('button', { name: 'Acme SSO' }).getAttribute('aria-describedby')).toBe(
      screen.getByText('organizationOnboardingOverview.protocol.OIDC').id,
    )
    expect(discoverEnterprise).toHaveBeenCalledExactlyOnceWith({ emailDomain: 'example.com', returnTo: '/dashboard' }, expect.any(AbortSignal))
    expect(JSON.stringify(client.getQueryCache().getAll().map((query) => query.queryKey))).not.toContain('employee')
    expect(getEnterpriseLoginRecovery()).toBeUndefined()
    expect(window.location.href).not.toContain('employee')
    fireEvent.change(screen.getByLabelText('login.enterpriseEmail'), { target: { value: 'another@example.com' } })
    expect(screen.queryByRole('button', { name: 'Acme SSO' })).toBeNull()
    expect(discoverEnterprise).toHaveBeenCalledTimes(1)
  })

  it('does not expose a backend error body when discovery fails', async () => {
    discoverEnterprise.mockRejectedValueOnce(new Error('internal detail'))
    renderEntry()
    fireEvent.change(screen.getByLabelText('login.enterpriseEmail'), { target: { value: 'employee@example.com' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))

    await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('login.enterpriseDiscoveryUnavailable'))
    expect(screen.queryByText('internal detail')).toBeNull()
  })

  it.each([
    ['/dashboard/organizations', '/dashboard/organizations', false],
    [`/login/organization-confirmation?attempt=d${'a'.repeat(43)}`, `/login/organization-confirmation?attempt=d${'a'.repeat(43)}`, true],
    [`/login/organization-confirmation?attempt=d${'a'.repeat(43)}&next=bad`, '/', false],
  ] as const)('submits credentials only to the chosen LDAP connection and checks destination %s', async (returnTo, expected, pending) => {
    const assign = vi.fn()
    vi.stubGlobal('location', { assign })
    loginEnterpriseLdap.mockResolvedValue({ returnTo })
    discoverEnterprise.mockResolvedValue({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [
        { displayName: 'Acme SSO', actionUrl: '/api/v1/auth/enterprise/sso/start' },
        { displayName: 'First directory', protocol: 'LDAP', actionUrl: '/api/v1/auth/enterprise/ldap/first/login' },
        { displayName: 'Other directory', protocol: 'LDAP', actionUrl: '/api/v1/auth/enterprise/ldap/second/login' },
      ],
    }] })
    renderEntry({ returnTo: '/dashboard' })
    fireEvent.change(screen.getByLabelText('login.enterpriseEmail'), { target: { value: 'employee@example.com' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))
    expect(await screen.findByRole('button', { name: 'Acme SSO' })).toBeTruthy()
    expect(screen.queryByLabelText('login.ldapPassword')).toBeNull()

    fireEvent.click(screen.getByRole('button', { name: 'First directory' }))
    fireEvent.change(screen.getByLabelText('login.ldapPassword'), { target: { value: 'first-directory-password' } })
    fireEvent.click(screen.getByRole('button', { name: 'Other directory' }))
    const password = screen.getByLabelText<HTMLInputElement>('login.ldapPassword')
    expect(password.value).toBe('')
    fireEvent.change(screen.getByLabelText('login.ldapUsername'), { target: { value: 'employee' } })
    fireEvent.change(password, { target: { value: 'other-directory-password' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.ldapSignIn' }))

    expect(loginEnterpriseLdap).toHaveBeenCalledExactlyOnceWith('second', {
      username: 'employee', password: 'other-directory-password', returnTo: '/dashboard',
    }, expect.any(AbortSignal))
    expect(password.value).toBe('')
    await waitFor(() => expect(assign).toHaveBeenCalledExactlyOnceWith(expected))
    expect(!!getEnterpriseLoginRecovery()).toBe(pending)
  })

  it.each([['CAS', true], ['CAS', false], ['SAML', true], ['SAML', false], ['GATEWAY', true], ['GATEWAY', false]] as const)('filters %s starts by runtime policy (%s)', async (protocol, enabled) => {
    const location = { href: '' }
    vi.stubGlobal('location', location)
    const actionUrl = `/api/v1/auth/enterprise/${protocol.toLowerCase()}/opaque/start?returnTo=%2Fdashboard`
    discoverEnterprise.mockResolvedValue({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [
        { displayName: `Acme ${protocol}`, protocol, actionUrl },
        { displayName: 'Unexpected redirect', protocol, actionUrl: 'https://external.example/start' },
      ],
    }] })
    renderEntry({ oidcEnabled: false, ldapEnabled: false, casEnabled: protocol === 'CAS' && enabled, samlEnabled: protocol === 'SAML' && enabled,
      gatewayEnabled: protocol === 'GATEWAY' && enabled, returnTo: '/dashboard' })
    fireEvent.change(screen.getByLabelText('login.enterpriseEmail'), { target: { value: 'employee@example.com' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))

    if (enabled) {
      fireEvent.click(await screen.findByRole('button', { name: new RegExp(`Acme ${protocol}`) }))
      expect(screen.getByText(protocol === 'CAS' ? 'organizationCas.protocol' : `organizationOnboardingOverview.protocol.${protocol}`)).toBeTruthy()
      expect(location.href).toBe(actionUrl)
    } else {
      expect(await screen.findByText('login.noEnterpriseMethods')).toBeTruthy()
      expect(screen.queryByRole('button', { name: new RegExp(`Acme ${protocol}`) })).toBeNull()
    }
    expect(screen.queryByRole('button', { name: /Unexpected redirect/ })).toBeNull()
    expect(screen.queryByLabelText('login.ldapPassword')).toBeNull()
    expect(loginEnterpriseLdap).not.toHaveBeenCalled()
  })

  it.each([true, false])('filters DingTalk starts by OIDC runtime policy (%s)', async (enabled) => {
    const location = { href: '' }
    vi.stubGlobal('location', location)
    const actionUrl = '/api/v1/auth/enterprise/dingtalk/start?returnTo=%2Fdashboard'
    discoverEnterprise.mockResolvedValue({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [
        { displayName: 'Acme DingTalk', protocol: 'DINGTALK', actionUrl },
        { displayName: 'Unexpected redirect', protocol: 'DINGTALK', actionUrl: 'https://external.example/start' },
      ],
    }] })
    renderEntry({ oidcEnabled: enabled, ldapEnabled: false, casEnabled: false, samlEnabled: false, returnTo: '/dashboard' })
    fireEvent.change(screen.getByLabelText('login.enterpriseEmail'), { target: { value: 'employee@example.com' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))

    if (enabled) {
      fireEvent.click(await screen.findByRole('button', { name: /Acme DingTalk/ }))
      expect(screen.getByText('organizationDingtalk.protocol')).toBeTruthy()
      expect(location.href).toBe(actionUrl)
    } else {
      expect(await screen.findByText('login.noEnterpriseMethods')).toBeTruthy()
      expect(screen.queryByRole('button', { name: /Acme DingTalk/ })).toBeNull()
    }
    expect(screen.queryByRole('button', { name: /Unexpected redirect/ })).toBeNull()
    expect(loginEnterpriseLdap).not.toHaveBeenCalled()
  })

  it('keeps LDAP failures generic and returns focus to the cleared password for retry', async () => {
    loginEnterpriseLdap.mockRejectedValue(new Error('private directory diagnostic'))
    discoverEnterprise.mockResolvedValue({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [
        { displayName: 'Acme LDAP', protocol: 'LDAP', actionUrl: '/api/v1/auth/enterprise/ldap/acme/login' },
      ],
    }] })
    renderEntry()
    fireEvent.change(screen.getByLabelText('login.enterpriseEmail'), { target: { value: 'employee@example.com' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))
    fireEvent.click(await screen.findByRole('button', { name: 'Acme LDAP' }))
    fireEvent.change(screen.getByLabelText('login.ldapUsername'), { target: { value: 'employee' } })
    const passwordField = () => screen.getByLabelText<HTMLInputElement>('login.ldapPassword')
    fireEvent.change(passwordField(), { target: { value: 'directory-password' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.ldapSignIn' }))

    expect((await screen.findByRole('alert')).textContent).toBe('login.ldapFailed')
    // Clearing the failure re-renders the field, so compare against the current node.
    expect(passwordField().value).toBe('')
    expect(document.activeElement).toBe(passwordField())
    expect(screen.getByLabelText<HTMLInputElement>('login.ldapUsername').value).toBe('employee')
    expect(screen.queryByText('private directory diagnostic')).toBeNull()
    expect(getEnterpriseLoginRecovery()).toEqual({ organization: 'acme', returnTo: '/' })
  })

  it('discovers the current options on entry and stores the exact handoff only after choosing a method', async () => {
    const returnTo = '/space/team/release-notes?version=1.2.3#install'
    const actionUrl = `/api/v1/auth/enterprise/opaque/start?returnTo=${encodeURIComponent(returnTo)}`
    const location = { href: '' }
    vi.stubGlobal('location', location)
    discoverEnterprise.mockResolvedValue({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [{ displayName: 'Work account', actionUrl }],
    }] })

    renderEntry({ organization: 'acme', returnTo })
    const workAccount = await screen.findByRole('button', { name: 'Work account' })
    expect(screen.getByRole('region', { name: 'Acme' })).toBeTruthy()
    expect(screen.getByLabelText<HTMLInputElement>('login.enterpriseIdentifier').value).toBe('acme')
    expect(discoverEnterprise).toHaveBeenCalledExactlyOnceWith({ identifier: 'acme', returnTo }, expect.any(AbortSignal))
    expect(location.href).toBe('')
    expect(getEnterpriseLoginRecovery()).toBeUndefined()

    fireEvent.click(workAccount)
    expect(location.href).toBe(actionUrl)
    expect(getEnterpriseLoginRecovery()).toEqual({ organization: 'acme', returnTo })
  })

  it('clears recovery on organization change and ignores an older discovery response', async () => {
    let finishOldDiscovery!: (value: unknown) => void
    discoverEnterprise.mockReturnValueOnce(new Promise((resolve) => { finishOldDiscovery = resolve }))
    discoverEnterprise.mockResolvedValueOnce({ organizations: [] })
    rememberEnterpriseLogin('acme', '/space/team/skill')
    renderEntry({ organization: 'acme', returnTo: '/space/team/skill' })
    await waitFor(() => expect(discoverEnterprise).toHaveBeenCalledTimes(1))

    fireEvent.change(screen.getByLabelText('login.enterpriseIdentifier'), { target: { value: 'other' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))
    expect(await screen.findByText('login.noEnterpriseMethods')).toBeTruthy()
    expect(getEnterpriseLoginRecovery()).toBeUndefined()

    await act(async () => finishOldDiscovery({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [{ displayName: 'Old account', actionUrl: '/api/v1/auth/enterprise/old/start' }],
    }] }))
    expect(screen.queryByRole('button', { name: 'Old account' })).toBeNull()
  })

  it('finds another organization from an unavailable link and asks OIDC to choose an account after logout', async () => {
    const location = { href: '' }
    vi.stubGlobal('location', location)
    discoverEnterprise.mockResolvedValueOnce({ organizations: [] }).mockResolvedValueOnce({ organizations: [{
      slug: 'active-team', displayName: 'Active Team', loginOptions: [{
        displayName: 'Work account', protocol: 'OIDC', actionUrl: '/api/v1/auth/enterprise/active/start?returnTo=%2Fskills',
      }],
    }] })
    renderEntry({ organization: 'paused-team', returnTo: '/skills', reauthenticateOidc: true })

    expect(await screen.findByText('login.organizationLinkUnavailable')).toBeTruthy()
    const input = screen.getByLabelText<HTMLInputElement>('login.enterpriseIdentifier')
    expect(input.value).toBe('paused-team')
    expect(document.activeElement).toBe(input)
    fireEvent.change(input, { target: { value: 'active-team' } })
    fireEvent.submit(input.closest('form')!)
    fireEvent.click(await screen.findByRole('button', { name: 'Work account' }))

    expect(location.href).toBe('/api/v1/auth/enterprise/active/start?returnTo=%2Fskills&reauthenticate=true')
    expect(getEnterpriseLoginRecovery()).toEqual({ organization: 'active-team', returnTo: '/skills' })
  })

  it.each(['employee', 'employee@@example.com', 'employee.@example.com', 'employee@localhost', 'one two@example.com'])('keeps invalid address %s local and focuses its explanation', (value) => {
    renderEntry()
    const input = screen.getByLabelText('login.enterpriseEmail')
    fireEvent.change(input, { target: { value } })
    fireEvent.submit(input.closest('form')!)
    expect(screen.getByRole('alert').textContent).toBe('login.enterpriseEmailInvalid')
    expect(input.getAttribute('aria-describedby')).toBe(screen.getByRole('alert').id)
    expect(document.activeElement).toBe(input)
    expect(discoverEnterprise).not.toHaveBeenCalled()
  })

  it('clears the address on a mode change and ignores a late email result while correcting the short name', async () => {
    let settle!: (value: unknown) => void
    discoverEnterprise.mockReturnValueOnce(new Promise(resolve => { settle = resolve }))
    discoverEnterprise.mockResolvedValueOnce({ organizations: [] })
    renderEntry({ returnTo: '/space/team/skill' })
    const email = screen.getByLabelText('login.enterpriseEmail')
    fireEvent.change(email, { target: { value: 'sales@example.com' } })
    fireEvent.submit(email.closest('form')!)
    await waitFor(() => expect(discoverEnterprise).toHaveBeenCalledTimes(1))
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseUseShortName' }))
    const shortName = screen.getByLabelText<HTMLInputElement>('login.enterpriseIdentifier')
    expect(shortName.value).toBe('')
    expect(document.activeElement).toBe(shortName)
    fireEvent.change(shortName, { target: { value: 'other' } })
    fireEvent.submit(shortName.closest('form')!)
    expect(await screen.findByText('login.noEnterpriseMethods')).toBeTruthy()
    expect(discoverEnterprise).toHaveBeenLastCalledWith({ identifier: 'other', returnTo: '/space/team/skill' }, expect.any(AbortSignal))
    await act(async () => settle({ organizations: [{ slug: 'acme', displayName: 'Acme', loginOptions: [
      { displayName: 'Late method', actionUrl: '/api/v1/auth/enterprise/late/start' },
    ] }] }))
    expect(screen.queryByRole('button', { name: 'Late method' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseUseEmail' }))
    expect(screen.getByLabelText<HTMLInputElement>('login.enterpriseEmail').value).toBe('')
  })

  it('keeps focus outside the form when a lookup finishes', async () => {
    let settle!: (value: unknown) => void
    discoverEnterprise.mockReturnValueOnce(new Promise(resolve => { settle = resolve }))
    renderEntry()
    const input = screen.getByLabelText('login.enterpriseEmail')
    fireEvent.change(input, { target: { value: 'sales@example.com' } })
    input.focus()
    fireEvent.submit(input.closest('form')!)
    input.blur()
    await act(async () => settle({ organizations: [{ slug: 'acme', displayName: 'Acme', loginOptions: [
      { displayName: 'Staff', actionUrl: '/api/v1/auth/enterprise/staff/start' },
    ] }] }))
    expect(await screen.findByRole('button', { name: 'Staff' })).toBeTruthy()
    expect(document.activeElement).toBe(document.body)
  })

  it('offers the short-name alternative when the server asks the user to retry later', async () => {
    discoverEnterprise.mockRejectedValueOnce(Object.assign(new ApiError('rate limit', 429), { status: 429, retryAfterSeconds: 30 }))
    renderEntry()
    const input = screen.getByLabelText('login.enterpriseEmail')
    fireEvent.change(input, { target: { value: 'employee@example.com' } })
    fireEvent.submit(input.closest('form')!)
    expect((await screen.findByRole('alert')).textContent).toBe('login.enterpriseRateLimitedSeconds')
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseUseShortName' }))
    expect(screen.queryByRole('alert')).toBeNull()
    expect(document.activeElement).toBe(screen.getByLabelText('login.enterpriseIdentifier'))
  })
})
