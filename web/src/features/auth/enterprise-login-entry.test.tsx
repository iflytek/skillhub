/** @vitest-environment jsdom */
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { EnterpriseLoginEntry } from './enterprise-login-entry'

const { discoverEnterprise, loginEnterpriseLdap } = vi.hoisted(() => ({ discoverEnterprise: vi.fn(), loginEnterpriseLdap: vi.fn() }))

vi.mock('@/api/client', () => ({
  authApi: { discoverEnterprise, loginEnterpriseLdap },
  ApiError: class ApiError extends Error {},
}))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

describe('EnterpriseLoginEntry', () => {
  afterEach(() => {
    cleanup()
    discoverEnterprise.mockReset()
    loginEnterpriseLdap.mockReset()
    vi.unstubAllGlobals()
  })

  it('lists opaque organization actions after discovery', async () => {
    discoverEnterprise.mockResolvedValueOnce({
      publicMethods: [],
      organizations: [{
        slug: 'acme',
        displayName: 'Acme',
        loginOptions: [{ displayName: 'Acme SSO', actionUrl: '/api/v1/auth/enterprise/opaque/start' }],
      }],
    })

    render(<EnterpriseLoginEntry returnTo="/dashboard" />)
    fireEvent.change(screen.getByLabelText('login.enterpriseIdentifier'), { target: { value: 'acme' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))

    await waitFor(() => expect(screen.getByRole('button', { name: 'Acme SSO' })).toBeTruthy())
    expect(discoverEnterprise).toHaveBeenCalledWith('acme', '/dashboard')
  })

  it('does not expose a backend error body when discovery fails', async () => {
    discoverEnterprise.mockRejectedValueOnce(new Error('internal detail'))
    render(<EnterpriseLoginEntry />)
    fireEvent.change(screen.getByLabelText('login.enterpriseIdentifier'), { target: { value: 'acme' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))

    await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('login.enterpriseDiscoveryUnavailable'))
    expect(screen.queryByText('internal detail')).toBeNull()
  })

  it('submits credentials only to the selected LDAP connection and follows the server destination', async () => {
    const assign = vi.fn()
    vi.stubGlobal('location', { assign })
    loginEnterpriseLdap.mockResolvedValue({ returnTo: '/dashboard/organizations' })
    discoverEnterprise.mockResolvedValue({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [
        { displayName: 'Acme SSO', actionUrl: '/api/v1/auth/enterprise/sso/start' },
        { displayName: 'First directory', protocol: 'LDAP', actionUrl: '/api/v1/auth/enterprise/ldap/first/login' },
        { displayName: 'Other directory', protocol: 'LDAP', actionUrl: '/api/v1/auth/enterprise/ldap/second/login' },
      ],
    }] })
    render(<EnterpriseLoginEntry returnTo="/dashboard" />)
    fireEvent.change(screen.getByLabelText('login.enterpriseIdentifier'), { target: { value: 'acme' } })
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
    await waitFor(() => expect(assign).toHaveBeenCalledExactlyOnceWith('/dashboard/organizations'))
  })

  it.each([true, false])('offers only discovered SkillHub CAS starts when CAS is enabled (%s)', async (casEnabled) => {
    const location = { href: '' }
    vi.stubGlobal('location', location)
    const actionUrl = '/api/v1/auth/enterprise/cas/opaque/start?returnTo=%2Fdashboard'
    discoverEnterprise.mockResolvedValue({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [
        { displayName: 'Acme CAS', protocol: 'CAS', actionUrl },
        { displayName: 'Unexpected redirect', protocol: 'CAS', actionUrl: 'https://external.example/start' },
      ],
    }] })
    render(<EnterpriseLoginEntry oidcEnabled={false} ldapEnabled={false} casEnabled={casEnabled} returnTo="/dashboard" />)
    fireEvent.change(screen.getByLabelText('login.enterpriseIdentifier'), { target: { value: 'acme' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))

    if (casEnabled) {
      fireEvent.click(await screen.findByRole('button', { name: /Acme CAS/ }))
      expect(screen.getByText('organizationCas.protocol')).toBeTruthy()
      expect(location.href).toBe(actionUrl)
    } else {
      expect(await screen.findByText('login.noEnterpriseMethods')).toBeTruthy()
      expect(screen.queryByRole('button', { name: /Acme CAS/ })).toBeNull()
    }
    expect(screen.queryByRole('button', { name: /Unexpected redirect/ })).toBeNull()
    expect(screen.queryByLabelText('login.ldapPassword')).toBeNull()
    expect(loginEnterpriseLdap).not.toHaveBeenCalled()
  })

  it('keeps LDAP failures generic and returns focus to the cleared password for retry', async () => {
    loginEnterpriseLdap.mockRejectedValue(new Error('private directory diagnostic'))
    discoverEnterprise.mockResolvedValue({ organizations: [{
      slug: 'acme', displayName: 'Acme', loginOptions: [
        { displayName: 'Acme LDAP', protocol: 'LDAP', actionUrl: '/api/v1/auth/enterprise/ldap/acme/login' },
      ],
    }] })
    render(<EnterpriseLoginEntry />)
    fireEvent.change(screen.getByLabelText('login.enterpriseIdentifier'), { target: { value: 'acme' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.enterpriseFind' }))
    fireEvent.click(await screen.findByRole('button', { name: 'Acme LDAP' }))
    fireEvent.change(screen.getByLabelText('login.ldapUsername'), { target: { value: 'employee' } })
    const password = screen.getByLabelText<HTMLInputElement>('login.ldapPassword')
    fireEvent.change(password, { target: { value: 'directory-password' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.ldapSignIn' }))

    expect((await screen.findByRole('alert')).textContent).toBe('login.ldapFailed')
    expect(password.value).toBe('')
    expect(document.activeElement).toBe(password)
    expect(screen.getByLabelText<HTMLInputElement>('login.ldapUsername').value).toBe('employee')
    expect(screen.queryByText('private directory diagnostic')).toBeNull()
  })
})
