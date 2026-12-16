/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, type EnterpriseLoginConfirmation } from '@/api/client'
import en from '@/i18n/locales/en.json'
import { getEnterpriseLoginRecovery, rememberEnterpriseLogin } from '@/features/auth/enterprise-login-recovery'

const effects = vi.hoisted(() => ({
  attempt: undefined as string | undefined,
  load: vi.fn(),
  submit: vi.fn(),
  replace: vi.fn(),
}))

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children, to, search }: { children: React.ReactNode; to: string; search?: Record<string, string> }) => (
    <a href={search ? `${to}?${new URLSearchParams(search)}` : to}>{children}</a>
  ),
  useSearch: () => ({ attempt: effects.attempt }),
}))

vi.mock('@/api/client', () => ({
  ApiError: class ApiError extends Error {
    constructor(message: string, public status: number) { super(message) }
  },
  employeeSamlApi: { confirmation: effects.load, complete: effects.submit },
  employeeGatewayApi: { confirmation: effects.load, complete: effects.submit },
  authApi: {
    getEnterpriseLoginConfirmation: effects.load,
    completeEnterpriseLoginConfirmation: effects.submit,
  },
}))

vi.mock('@/features/auth/auth-shell', () => ({
  AuthShell: ({ children }: { children: React.ReactNode }) => children,
}))

vi.mock(import('@/shared/lib/base-path'), async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    withBasePath: (path: string) => `/skillhub${path}`,
    toRouterPath: (path: string) => actual.toRouterPath(path, '', '', '/skillhub/'),
  }
})

import { OrganizationLoginConfirmationPage } from './organization-login-confirmation'
const i18n = createInstance()
const confirmation = { organizationName: 'Nebula', accountName: 'Alice Example', linking: false, protocol: 'OIDC' } satisfies EnterpriseLoginConfirmation
const attempt = `a${'a'.repeat(43)}`
let client: QueryClient

beforeAll(async () => {
  await i18n.init({ lng: 'en', resources: { en: { translation: en } } })
})

beforeEach(() => {
  vi.resetAllMocks()
  client = new QueryClient()
  effects.attempt = attempt
  effects.load.mockResolvedValue(confirmation)
  vi.stubGlobal('location', { replace: effects.replace })
})

afterEach(() => {
  cleanup()
  window.sessionStorage.clear()
  client.clear()
  vi.unstubAllGlobals()
})

function renderConfirmation() {
  render(
    <QueryClientProvider client={client}>
      <I18nextProvider i18n={i18n}>
        <OrganizationLoginConfirmationPage />
      </I18nextProvider>
    </QueryClientProvider>,
  )
}

describe('organization login confirmation', () => {
  it.each([['WECOM', 'WeCom']])('confirms the %s identity and protected destination before sign-in', async (protocol, name) => {
    const destination = '/space/team/private-skill'
    effects.load.mockResolvedValue({ ...confirmation, protocol, destination, accountName: 'a***9' })
    effects.submit.mockResolvedValue({ redirectTo: destination })
    renderConfirmation()
    expect(await screen.findByText(destination)).toBeTruthy()
    expect(screen.getByRole('heading', { name: `Sign in with ${name}` })).toBeTruthy()
    expect(screen.getByText('a***9')).toBeTruthy()
    expect(effects.submit).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith(`/skillhub${destination}`))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(attempt, 'continue')
  })

  it.each([
    ['LOGIN', 'Sign in', '/space/team/private-skill'],
    ['TRIAL', 'Confirm trial', '/dashboard/organizations/org?section=identity&view=login&samlTrial=passed'],
    ['SELF_LINK', 'Link to my account', '/dashboard/organizations?samlLink=linked'],
  ])('confirms a SAML %s only after the employee chooses the action', async (purpose, label, returnTo) => {
    effects.attempt = `saml_${'a'.repeat(43)}`
    effects.load.mockResolvedValue({ purpose, organizationName: 'Nebula', connectionName: 'Staff IdP',
      subjectSummary: 'a***9', currentUserId: 'user-a', currentAccountName: 'Alice' })
    effects.submit.mockResolvedValue({ returnTo })
    renderConfirmation()
    const button = await screen.findByRole('button', { name: label })
    expect(screen.getByText('a***9')).toBeTruthy()
    if (purpose === 'SELF_LINK') expect(screen.getByText('Alice')).toBeTruthy()
    expect(effects.submit).not.toHaveBeenCalled()
    fireEvent.click(button)
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith(`/skillhub${returnTo}`))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(effects.attempt, 'accept')
  })

  it.each([
    ['LOGIN', 'Sign in', '/space/team/private-skill'],
    ['TRIAL', 'Confirm trial', '/dashboard/organizations/org?section=identity&view=login&gatewayTrial=passed'],
    ['SELF_LINK', 'Link to my account', '/dashboard/organizations?gatewayLink=linked'],
  ])('confirms a gateway %s only after the employee chooses the action', async (purpose, label, returnTo) => {
    effects.attempt = `gateway_${'a'.repeat(43)}`
    effects.load.mockResolvedValue({ purpose, organizationName: 'Nebula', connectionName: 'Staff IdP',
      subjectSummary: 'a***9', currentUserId: 'user-a', currentAccountName: 'Alice' })
    effects.submit.mockResolvedValue({ returnTo })
    renderConfirmation()
    const button = await screen.findByRole('button', { name: label })
    expect(screen.getByText('a***9')).toBeTruthy()
    if (purpose === 'SELF_LINK') expect(screen.getByText('Alice')).toBeTruthy()
    expect(effects.submit).not.toHaveBeenCalled()
    fireEvent.click(button)
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith(`/skillhub${returnTo}`))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(effects.attempt, 'accept')
  })

  it.each([
    ['continue', en.login.organizationConfirmation.continue, '/dashboard', '/dashboard'],
    ['cancel', en.login.organizationConfirmation.cancel, '/login', '/login?enterpriseResume=cancelled'],
    ['switch-account', en.login.organizationConfirmation.switchAccount, '/login', '/login?enterpriseResume=cancelled'],
  ])('waits for an explicit LDAP %s and returns to the checked destination', async (action, label, redirectTo, destination) => {
    effects.attempt = `d${'a'.repeat(43)}`
    effects.load.mockResolvedValue({ ...confirmation, protocol: 'LDAP' })
    effects.submit.mockResolvedValue({ redirectTo })
    renderConfirmation()
    expect(await screen.findByText(en.ldapSync.confirmLoginHint)).toBeTruthy()
    expect(effects.submit).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: label }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith(`/skillhub${destination}`))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(effects.attempt, action)
  })

  it('shows the verified identity as text and waits for a choice', async () => {
    const accountName = '<Alice>'
    effects.load.mockResolvedValue({ ...confirmation, accountName })
    renderConfirmation()

    await screen.findByText(accountName)
    expect(screen.getByRole('heading', { name: 'Confirm your organization account' })).toBeTruthy()
    expect(screen.getByText('Nebula')).toBeTruthy()
    expect(effects.load).toHaveBeenCalledWith(attempt, expect.any(AbortSignal))
    expect(effects.submit).not.toHaveBeenCalled()
    expect(effects.replace).not.toHaveBeenCalled()
  })

  it('announces loading while the account is being checked and supports a missing friendly name', async () => {
    let resolve!: (value: EnterpriseLoginConfirmation) => void
    effects.load.mockReturnValue(new Promise<EnterpriseLoginConfirmation>((done) => { resolve = done }))
    renderConfirmation()

    expect(screen.getByRole('status').textContent).toBe('Loading...')
    expect(screen.queryByRole('button', { name: 'Continue sign-in' })).toBeNull()

    await act(async () => { resolve({ ...confirmation, accountName: null }) })
    expect(await screen.findByText('Account name unavailable')).toBeTruthy()
  })

  it.each([
    ['Continue sign-in', 'continue', '/dashboard/organizations?tab=members#team', '/dashboard/organizations?tab=members#team'],
    ['Use another account', 'switch-account', '/api/v1/auth/enterprise/example/start?reauthenticate=true', '/api/v1/auth/enterprise/example/start?reauthenticate=true'],
    ['Cancel', 'cancel', '/login?returnTo=%2Fdashboard', '/login?enterpriseResume=cancelled'],
  ])('sends the %s action and handles its redirect under the web base path', async (label, choice, redirectTo, destination) => {
    effects.submit.mockResolvedValue({ redirectTo })
    rememberEnterpriseLogin('nebula', '/space/team/skill?version=2#install')
    renderConfirmation()

    fireEvent.click(await screen.findByRole('button', { name: label }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith(`/skillhub${destination}`))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(attempt, choice)
    expect(getEnterpriseLoginRecovery()).toEqual(choice === 'continue' ? undefined : {
      organization: 'nebula', returnTo: '/space/team/skill?version=2#install',
    })
  })

  it('confirms binding distinctly from signing in and follows the binding result', async () => {
    effects.load.mockResolvedValue({ ...confirmation, linking: true })
    effects.submit.mockResolvedValue({ redirectTo: '/dashboard/organizations?oidcLink=linked' })
    rememberEnterpriseLogin('ordinary', '/space/other/skill')
    renderConfirmation()

    expect(await screen.findByRole('heading', { name: 'Link organization account' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Continue sign-in' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'Confirm link' }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith('/skillhub/dashboard/organizations?oidcLink=linked'))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(attempt, 'continue')
    expect(getEnterpriseLoginRecovery()).toEqual({ organization: 'ordinary', returnTo: '/space/other/skill' })
  })

  it('returns an expired binding attempt to My organizations before receiving confirmation data', async () => {
    effects.attempt = `b${'a'.repeat(43)}`
    effects.load.mockRejectedValue(new Error('expired attempt'))
    renderConfirmation()

    expect((await screen.findByRole('alert')).textContent).toMatch(/Could not link this account/)
    expect(screen.getByRole('heading', { name: 'Link organization account' })).toBeTruthy()
    expect(screen.getByRole('link', { name: 'Back to My organizations' }).getAttribute('href')).toBe('/dashboard/organizations')
    expect(effects.submit).not.toHaveBeenCalled()
  })

  it('uses the server-provided mode for a successful confirmation response', async () => {
    effects.attempt = `b${'a'.repeat(43)}`
    renderConfirmation()

    expect(await screen.findByRole('button', { name: 'Continue sign-in' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Confirm link' })).toBeNull()
  })

  it('returns to My organizations after a binding error', async () => {
    effects.load.mockResolvedValue({ ...confirmation, linking: true })
    effects.submit.mockRejectedValue(new Error('sensitive provider error'))
    renderConfirmation()

    fireEvent.click(await screen.findByRole('button', { name: 'Confirm link' }))
    expect(await screen.findByRole('alert')).toBeTruthy()
    expect(screen.queryByText('sensitive provider error')).toBeNull()
    expect(screen.getByRole('link', { name: 'Back to My organizations' }).getAttribute('href')).toBe('/dashboard/organizations')
  })

  it('disables competing actions and submits once while continuation is pending', async () => {
    let resolve!: (value: { redirectTo: string }) => void
    effects.submit.mockReturnValue(new Promise<{ redirectTo: string }>((done) => { resolve = done }))
    renderConfirmation()

    const continueButton = await screen.findByRole<HTMLButtonElement>('button', { name: 'Continue sign-in' })
    const switchButton = screen.getByRole<HTMLButtonElement>('button', { name: 'Use another account' })
    const cancelButton = screen.getByRole<HTMLButtonElement>('button', { name: 'Cancel' })
    act(() => {
      fireEvent.click(continueButton)
      fireEvent.click(switchButton)
      fireEvent.click(cancelButton)
    })
    await waitFor(() => expect(screen.getByRole('status').textContent).toBe('Processing your choice…'))
    expect([continueButton, switchButton, cancelButton].every((button) => button.disabled)).toBe(true)
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(attempt, 'continue')

    await act(async () => { resolve({ redirectTo: '/' }) })
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith('/skillhub/'))
  })

  it('confirms a DingTalk sign-in with DingTalk-specific text', async () => {
    const dingtalkAttempt = `a${'a'.repeat(43)}`
    effects.attempt = dingtalkAttempt
    effects.load.mockResolvedValue({ ...confirmation, protocol: 'DINGTALK' })
    effects.submit.mockResolvedValue({ redirectTo: '/dashboard' })
    renderConfirmation()

    expect(await screen.findByRole('heading', { name: en.organizationDingtalk.signInTitle })).toBeTruthy()
    expect(screen.getByText(en.organizationDingtalk.signInDescription)).toBeTruthy()
    expect(screen.getByText(en.organizationDingtalk.account)).toBeTruthy()
    expect(screen.getByText(en.organizationDingtalk.changeAccountHint)).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Use another account' })).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: en.organizationDingtalk.signInAction }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledExactlyOnceWith('/skillhub/dashboard'))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(dingtalkAttempt, 'continue')
  })

  it('confirms a DingTalk account link distinctly from sign-in', async () => {
    const dingtalkLinkAttempt = `b${'a'.repeat(43)}`
    effects.attempt = dingtalkLinkAttempt
    effects.load.mockResolvedValue({ ...confirmation, protocol: 'DINGTALK', linking: true })
    effects.submit.mockResolvedValue({ redirectTo: '/dashboard/organizations?dingtalkLink=linked' })
    renderConfirmation()

    expect(await screen.findByRole('heading', { name: en.organizationDingtalk.linkTitle })).toBeTruthy()
    expect(screen.getByText(en.organizationDingtalk.linkDescription)).toBeTruthy()
    expect(screen.queryByRole('button', { name: en.organizationDingtalk.signInAction })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: en.organizationDingtalk.linkAction }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledExactlyOnceWith('/skillhub/dashboard/organizations?dingtalkLink=linked'))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(dingtalkLinkAttempt, 'continue')
  })

  it('waits for CAS sign-in confirmation and lets users cancel without switching upstream accounts', async () => {
    const casAttempt = `c${'a'.repeat(43)}`
    effects.attempt = casAttempt
    effects.load.mockResolvedValue({ ...confirmation, protocol: 'CAS' })
    effects.submit.mockResolvedValue({ redirectTo: '/login?returnTo=%2Fdashboard' })
    renderConfirmation()

    await screen.findByRole('heading', { name: 'Confirm your CAS sign-in' })
    expect(screen.getByRole('button', { name: 'Continue CAS sign-in' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Use another account' })).toBeNull()
    expect(screen.getByText(/Cancelling keeps any current SkillHub session/)).toBeTruthy()
    expect(effects.submit).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledExactlyOnceWith('/skillhub/login?enterpriseResume=cancelled'))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(casAttempt, 'cancel')
  })

  it('identifies both accounts for a CAS link and follows the link result under the web base path', async () => {
    const casAttempt = `l${'a'.repeat(43)}`
    effects.attempt = casAttempt
    effects.load.mockResolvedValue({ ...confirmation, protocol: 'CAS', linking: true, platformAccountName: 'SkillHub Alice' })
    effects.submit.mockResolvedValue({ redirectTo: '/dashboard/organizations?casLink=linked' })
    renderConfirmation()

    expect(await screen.findByText('SkillHub Alice')).toBeTruthy()
    expect(screen.getByText('Alice Example')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Use another account' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'Link this CAS account' }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledExactlyOnceWith('/skillhub/dashboard/organizations?casLink=linked'))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(casAttempt, 'continue')
  })

  it('sends an expired CAS link attempt back to My organizations', async () => {
    effects.attempt = `l${'a'.repeat(43)}`
    effects.load.mockRejectedValue(new Error('internal assertion detail'))
    renderConfirmation()

    expect((await screen.findByRole('alert')).textContent).toMatch(/Could not finish linking this CAS account/)
    expect(screen.getByRole('link', { name: 'Back to My organizations' }).getAttribute('href')).toBe('/dashboard/organizations')
    expect(effects.submit).not.toHaveBeenCalled()
  })

  it('lets the user return to sign-in when no attempt is present without making a request', () => {
    effects.attempt = undefined
    renderConfirmation()

    expect(screen.getByRole('alert').textContent).toMatch(/could not finish confirming/)
    expect(screen.getByRole('link', { name: 'Back to sign-in' }).getAttribute('href')).toBe('/login?enterpriseError=unavailable')
    expect(effects.load).not.toHaveBeenCalled()
  })

  it.each(['load', 'submit'] as const)('cancels the exact attempt before restarting after a %s failure', async (step) => {
    effects[step].mockRejectedValueOnce(new Error('internal assertion detail'))
    effects.submit.mockRejectedValueOnce(new ApiError('cancel network detail', 0))
      .mockRejectedValueOnce(new ApiError('attempt unavailable', 400))
    rememberEnterpriseLogin('nebula', '/space/team/skill?version=2#install')
    renderConfirmation()

    if (step === 'submit') fireEvent.click(await screen.findByRole('button', { name: 'Continue sign-in' }))

    expect((await screen.findByRole('alert')).textContent).toMatch(/could not finish confirming/)
    expect(screen.queryByText('internal assertion detail')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Continue sign-in' })).toBeNull()
    expect(getEnterpriseLoginRecovery()).toEqual({ organization: 'nebula', returnTo: '/space/team/skill?version=2#install' })
    expect(effects.replace).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: 'Back to sign-in' }))
    expect(await screen.findByText(/Could not close the previous sign-in attempt/)).toBeTruthy()
    expect(screen.queryByText('cancel network detail')).toBeNull()
    expect(effects.replace).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: 'Back to sign-in' }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith('/skillhub/login?enterpriseError=unavailable'))
    expect(effects.submit.mock.calls).toEqual(step === 'submit'
      ? [[attempt, 'continue'], [attempt, 'cancel'], [attempt, 'cancel']]
      : [[attempt, 'cancel'], [attempt, 'cancel']])
    expect(getEnterpriseLoginRecovery()).toEqual({ organization: 'nebula', returnTo: '/space/team/skill?version=2#install' })
  })

  it('returns to fresh sign-in after the previous attempt is successfully canceled', async () => {
    effects.load.mockRejectedValue(new ApiError('network error', 0))
    effects.submit.mockResolvedValue({ redirectTo: '/login?returnTo=%2Fold-target' })
    renderConfirmation()

    fireEvent.click(await screen.findByRole('button', { name: 'Back to sign-in' }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith('/skillhub/login?enterpriseError=unavailable'))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(attempt, 'cancel')
  })
  it.each(['https://external.example/', '//external.example/', '/\\external.example/', '/login', '/skillhub/login/organization-confirmation'])(
    'does not follow an unsafe redirect returned by the action',
    async (redirectTo) => {
      effects.submit.mockResolvedValue({ redirectTo })
      rememberEnterpriseLogin('nebula', '/space/team/skill')
      renderConfirmation()

      fireEvent.click(await screen.findByRole('button', { name: 'Continue sign-in' }))
      expect(await screen.findByRole('alert')).toBeTruthy()
      expect(getEnterpriseLoginRecovery()).toBeUndefined()
      expect(effects.replace).not.toHaveBeenCalled()
    },
  )
})
