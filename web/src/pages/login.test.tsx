/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render as renderPage, screen, waitFor } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import ko from '@/i18n/locales/ko.json'
import type { User } from '@/api/types'
import { getEnterpriseLoginRecovery, rememberEnterpriseLogin } from '@/features/auth/enterprise-login-recovery'
import { afterEach } from 'vitest'
import { describe, expect, it, vi } from 'vitest'

const authMethodsFixture = vi.hoisted(() => ({
  localize: false,
  reason: undefined as string | undefined,
  enterpriseError: undefined as string | undefined,
  enterpriseRequestId: undefined as string | undefined,
  enterpriseResume: undefined as string | undefined,
  organization: undefined as string | undefined,
  getMe: vi.fn(),
  logout: vi.fn(),
  methods: [] as Array<{ id: string, methodType: string }>,
  bootstrapEnabled: false,
  enterpriseEnabled: false,
  ldapEnabled: false,
  casEnabled: false,
  samlEnabled: false,
  gatewayEnabled: false,
  directEnabled: false,
  isError: false,
  localCapabilitiesMissing: false,
  localCapabilitiesError: false,
  refetchAuthMethods: vi.fn(),
  refetchLocalCapabilities: vi.fn(),
  returnTo: '',
  navigate: vi.fn(),
  mutateAsync: vi.fn(),
  passwordEnabled: true,
  registrationAvailable: true,
}))

const koreanI18n = createInstance()

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children, to }: { children: React.ReactNode; to: string }) => <a href={to}>{children}</a>,
  useNavigate: () => authMethodsFixture.navigate,
  useSearch: () => ({
    returnTo: authMethodsFixture.returnTo,
    reason: authMethodsFixture.reason,
    enterpriseError: authMethodsFixture.enterpriseError,
    enterpriseRequestId: authMethodsFixture.enterpriseRequestId,
    enterpriseResume: authMethodsFixture.enterpriseResume,
    organization: authMethodsFixture.organization,
  }),
}))

vi.mock('react-i18next', async () => {
  const actual = await vi.importActual<typeof import('react-i18next')>('react-i18next')
  return {
    ...actual,
    useTranslation: () => {
      const t = (key: string, options?: unknown) => {
        if (!authMethodsFixture.localize) return key
        const requestId = options && typeof options === 'object' && 'requestId' in options
          && typeof options.requestId === 'string'
          ? options.requestId
          : undefined
        return requestId === undefined ? koreanI18n.t(key) : koreanI18n.t(key, { requestId })
      }
      return {
        t,
        i18n: { resolvedLanguage: 'en' },
      }
    },
  }
})

vi.mock('lucide-react', () => ({
  ArrowRight: () => null,
  Eye: () => null,
  EyeOff: () => null,
  LockKeyhole: () => null,
  UserRound: () => null,
}))

vi.mock('@/api/client', () => ({
  authApi: { getMe: authMethodsFixture.getMe, logout: authMethodsFixture.logout },
  getDirectAuthRuntimeConfig: () => ({ enabled: authMethodsFixture.directEnabled, provider: 'local' }),
  getSessionBootstrapRuntimeConfig: () => ({ enabled: authMethodsFixture.bootstrapEnabled, provider: 'proxy' }),
  getEnterpriseOidcRuntimeConfig: () => ({ enabled: authMethodsFixture.enterpriseEnabled }),
  getEnterpriseLdapRuntimeConfig: () => ({ enabled: authMethodsFixture.ldapEnabled }),
  getEnterpriseCasRuntimeConfig: () => ({ enabled: authMethodsFixture.casEnabled }),
  getEnterpriseSamlRuntimeConfig: () => ({ enabled: authMethodsFixture.samlEnabled }),
  getEnterpriseGatewayRuntimeConfig: () => ({ enabled: authMethodsFixture.gatewayEnabled }),
}))

vi.mock('@/features/auth/auth-shell', () => ({
  AuthShell: ({ children }: { children: unknown }) => children,
}))

vi.mock('@/features/auth/login-button', () => ({
  AuthMethodButtonList: () => null,
  LoginButton: () => null,
}))

vi.mock('@/features/auth/session-bootstrap-entry', () => ({
  SessionBootstrapEntry: () => <p>session bootstrap</p>,
}))

vi.mock('@/features/auth/enterprise-login-entry', () => ({
  EnterpriseLoginEntry: ({ organization, returnTo, requiresSignOut, reauthenticateOidc }: {
    organization?: string; returnTo?: string; requiresSignOut?: boolean; reauthenticateOidc?: boolean
  }) => (
    <div data-organization={organization} data-return-to={returnTo} data-reauthenticate={reauthenticateOidc}>
      organization discovery
      <button type="button" disabled={requiresSignOut}>Work account</button>
    </div>
  ),
}))

vi.mock('@/features/auth/use-auth-methods', () => ({
  useAuthMethods: () => ({
    data: authMethodsFixture.methods,
    isError: authMethodsFixture.isError,
    refetch: authMethodsFixture.refetchAuthMethods,
  }),
}))

vi.mock('@/features/auth/use-local-auth-capabilities', () => ({
  useLocalAuthCapabilities: () => ({
    data: authMethodsFixture.localCapabilitiesMissing ? undefined : {
      passwordLoginEnabled: authMethodsFixture.passwordEnabled,
      selfRegistrationEnabled: authMethodsFixture.registrationAvailable,
      registrationAvailable: authMethodsFixture.registrationAvailable,
    },
    isError: authMethodsFixture.localCapabilitiesError,
    refetch: authMethodsFixture.refetchLocalCapabilities,
  }),
}))

vi.mock('@/features/auth/use-password-login', () => ({
  usePasswordLogin: () => ({
    mutateAsync: authMethodsFixture.mutateAsync,
    isPending: false,
    error: null,
  }),
}))

vi.mock('@/shared/ui/button', () => ({
  Button: ({ children, ...props }: React.ButtonHTMLAttributes<HTMLButtonElement>) => <button {...props}>{children}</button>,
}))

vi.mock('@/shared/ui/input', () => ({
  Input: (props: React.InputHTMLAttributes<HTMLInputElement>) => <input {...props} />,
}))

import { renderToStaticMarkup as renderMarkup } from 'react-dom/server'
import { LoginPage } from './login'

function render(ui: React.ReactElement, client = new QueryClient()) {
  return renderPage(ui, {
    wrapper: ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>,
  })
}

function renderToStaticMarkup(ui: React.ReactElement) {
  return renderMarkup(<QueryClientProvider client={new QueryClient()}>{ui}</QueryClientProvider>)
}

describe('LoginPage', () => {
  afterEach(() => {
    cleanup()
    window.sessionStorage.clear()
    vi.unstubAllGlobals()
    authMethodsFixture.localize = false
    authMethodsFixture.reason = undefined
    authMethodsFixture.enterpriseError = undefined
    authMethodsFixture.enterpriseResume = undefined
    authMethodsFixture.organization = undefined
    authMethodsFixture.getMe.mockReset()
    authMethodsFixture.logout.mockReset()
    authMethodsFixture.methods = []
    authMethodsFixture.bootstrapEnabled = false
    authMethodsFixture.enterpriseEnabled = false
    authMethodsFixture.ldapEnabled = false
    authMethodsFixture.casEnabled = false
    authMethodsFixture.samlEnabled = false
    authMethodsFixture.gatewayEnabled = false
    authMethodsFixture.directEnabled = false
    authMethodsFixture.isError = false
    authMethodsFixture.localCapabilitiesMissing = false
    authMethodsFixture.localCapabilitiesError = false
    authMethodsFixture.refetchAuthMethods.mockClear()
    authMethodsFixture.refetchLocalCapabilities.mockClear()
    authMethodsFixture.passwordEnabled = true
    authMethodsFixture.registrationAvailable = true
    authMethodsFixture.returnTo = ''
    authMethodsFixture.navigate.mockClear()
    authMethodsFixture.mutateAsync.mockClear()
  })

  it('exports a named component function', () => {
    expect(typeof LoginPage).toBe('function')
  })

  it('renders the login title and form elements', () => {
    const html = renderToStaticMarkup(<LoginPage />)

    expect(html).toContain('login.title')
    expect(html).toContain('login.subtitle')
    expect(html).toContain('login.submit')
    expect(html).not.toContain('login.tabEnterprise')
    expect(html).toContain('login.register')
  })

  it('renders a complete Korean agreement with working policy links', async () => {
    await koreanI18n.init({ lng: 'ko', resources: { ko: { translation: ko } } })
    authMethodsFixture.localize = true
    render(<I18nextProvider i18n={koreanI18n}><LoginPage /></I18nextProvider>)
    const terms = screen.getByRole('link', { name: '이용약관' })
    const privacy = screen.getByRole('link', { name: '개인정보처리방침' })
    expect(terms.getAttribute('href')).toBe('/terms')
    expect(privacy.getAttribute('href')).toBe('/privacy')
    expect(terms.parentElement?.textContent).toBe('로그인하면 이용약관 및 개인정보처리방침에 동의하게 됩니다.')
  })

  it('shows a translated disabled-account reason instead of a missing key', async () => {
    await koreanI18n.init({ lng: 'ko', resources: { ko: { translation: ko } } })
    authMethodsFixture.localize = true
    authMethodsFixture.reason = 'accountDisabled'
    render(<I18nextProvider i18n={koreanI18n}><LoginPage /></I18nextProvider>)
    expect(screen.getByText('비활성화된 계정입니다')).toBeTruthy()
  })

  it('prompts the user to retry organization login after an unavailable callback', async () => {
    authMethodsFixture.enterpriseEnabled = true
    authMethodsFixture.enterpriseError = 'unavailable'
    authMethodsFixture.getMe.mockResolvedValue(null)
    render(<LoginPage />)

    expect(screen.getByRole('alert').textContent).toBe('login.enterpriseSignInUnavailable')
    expect((await screen.findByRole('button', { name: 'login.tabEnterprise' })).getAttribute('aria-pressed')).toBe('true')
    expect(screen.getByText('organization discovery').closest('[hidden]')).toBeNull()
  })

  it('shows a correlation request identifier on an unavailable enterprise callback', async () => {
    authMethodsFixture.enterpriseEnabled = true
    authMethodsFixture.enterpriseError = 'unavailable'
    authMethodsFixture.enterpriseRequestId = 'abc-123'
    authMethodsFixture.getMe.mockResolvedValue(null)
    authMethodsFixture.localize = true
    await koreanI18n.init({ lng: 'ko', resources: { ko: { translation: ko } } })
    render(<I18nextProvider i18n={koreanI18n}><LoginPage /></I18nextProvider>)

    expect(screen.getByRole('alert').textContent).toContain('조직 로그인을 완료하지 못했습니다')
    expect(screen.getByText('요청 ID: abc-123')).toBeTruthy()
  })

  it('offers organization discovery when LDAP is enabled without OIDC', () => {
    authMethodsFixture.ldapEnabled = true
    render(<LoginPage />)

    expect(screen.getByRole('button', { name: 'login.submit' })).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'login.tabEnterprise' }))
    expect(screen.getByText('organization discovery').closest('[hidden]')).toBeNull()
  })

  it('hides password and registration entry when local authentication is disabled', () => {
    authMethodsFixture.passwordEnabled = false
    authMethodsFixture.registrationAvailable = false
    const html = renderToStaticMarkup(<LoginPage />)
    expect(html).not.toContain('login.submit')
    expect(html).not.toContain('login.register')
    expect(html).toContain('systemConfig.passwordDisabled')
  })

  it('does not expose password routing details when direct login is configured', () => {
    authMethodsFixture.directEnabled = true
    const html = renderToStaticMarkup(<LoginPage />)

    expect(html).toContain('login.submit')
    expect(html).not.toContain('login.passwordCompatHint')
  })

  it('returns to the home page after direct login without an explicit destination', async () => {
    render(<LoginPage />)
    fireEvent.change(screen.getByLabelText('login.username'), { target: { value: 'user1' } })
    fireEvent.change(screen.getByLabelText('login.password'), { target: { value: 'password' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.submit' }))
    await waitFor(() => expect(authMethodsFixture.navigate).toHaveBeenCalledWith({ to: '/' }))
  })

  it('returns to the original local page after direct login', async () => {
    authMethodsFixture.returnTo = '/skills?tab=mine'
    render(<LoginPage />)
    fireEvent.change(screen.getByLabelText('login.username'), { target: { value: 'user1' } })
    fireEvent.change(screen.getByLabelText('login.password'), { target: { value: 'password' } })
    fireEvent.click(screen.getByRole('button', { name: 'login.submit' }))
    await waitFor(() => expect(authMethodsFixture.navigate).toHaveBeenCalledWith({ to: '/skills?tab=mine' }))
  })

  it('replaces the password form with configured session bootstrap and can switch back', () => {
    authMethodsFixture.bootstrapEnabled = true
    render(<LoginPage />)
    const personal = screen.getByRole('button', { name: 'login.tabPersonal' })
    const organization = screen.getByRole('button', { name: 'login.tabEnterprise' })

    expect(personal.getAttribute('aria-pressed')).toBe('true')
    expect(screen.getByLabelText('login.password').closest('[hidden]')).toBeNull()

    fireEvent.click(organization)
    expect(organization.getAttribute('aria-pressed')).toBe('true')
    expect(screen.getByLabelText('login.password').closest('[hidden]')).not.toBeNull()
    expect(screen.getByText('session bootstrap').closest('[hidden]')).toBeNull()

    fireEvent.click(personal)
    expect(screen.getByLabelText('login.password').closest('[hidden]')).toBeNull()
    expect(screen.getByText('session bootstrap').closest('[hidden]')).not.toBeNull()
  })

  it('does not show an organization entry when bootstrap is not configured', () => {
    render(<LoginPage />)

    expect(screen.queryByRole('button', { name: 'login.tabEnterprise' })).toBeNull()
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.getByLabelText('login.password').closest('[hidden]')).toBeNull()
  })

  it('keeps password login available without a warning when the method catalog fails', () => {
    authMethodsFixture.methods = []
    authMethodsFixture.isError = true
    render(<LoginPage />)

    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.queryByRole('button', { name: 'login.tabEnterprise' })).toBeNull()
    expect(screen.getByRole('button', { name: 'login.submit' })).toBeTruthy()
  })

  it('hides an unusable session bootstrap entry when the web runtime is not configured', () => {
    authMethodsFixture.methods = [{ id: 'proxy', methodType: 'SESSION_BOOTSTRAP' }]
    render(<LoginPage />)

    expect(screen.queryByRole('button', { name: 'login.tabEnterprise' })).toBeNull()
    expect(screen.queryByText('session bootstrap')).toBeNull()
  })

  it('keeps the advertised password form available when registration capabilities fail', () => {
    authMethodsFixture.localCapabilitiesMissing = true
    authMethodsFixture.localCapabilitiesError = true
    authMethodsFixture.methods = [{ id: 'local-password', methodType: 'PASSWORD' }]
    render(<LoginPage />)

    expect(screen.getByRole('button', { name: 'login.submit' })).toBeTruthy()
    expect(screen.queryByRole('link', { name: 'login.register' })).toBeNull()
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('lets the user retry unavailable sign-in configuration without showing an unconfirmed form', () => {
    authMethodsFixture.localCapabilitiesMissing = true
    authMethodsFixture.localCapabilitiesError = true
    authMethodsFixture.isError = true
    const { rerender } = render(<LoginPage />)

    expect(screen.getByRole('alert').textContent).toBe('login.configUnavailable')
    expect(screen.queryByRole('button', { name: 'login.submit' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'login.retryConfig' }))
    expect(authMethodsFixture.refetchLocalCapabilities).toHaveBeenCalledOnce()
    expect(authMethodsFixture.refetchAuthMethods).toHaveBeenCalledOnce()

    authMethodsFixture.localCapabilitiesMissing = false
    authMethodsFixture.localCapabilitiesError = false
    authMethodsFixture.isError = false
    rerender(<LoginPage />)
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.getByRole('button', { name: 'login.submit' })).toBeTruthy()
  })

  it('honors an explicitly disabled password capability even if the catalog advertises password', () => {
    authMethodsFixture.passwordEnabled = false
    authMethodsFixture.registrationAvailable = false
    authMethodsFixture.methods = [{ id: 'local-password', methodType: 'PASSWORD' }]
    render(<LoginPage />)

    expect(screen.queryByRole('button', { name: 'login.submit' })).toBeNull()
    expect(screen.getByText('systemConfig.passwordDisabled')).toBeTruthy()
  })

  it.each(['casEnabled', 'samlEnabled', 'gatewayEnabled'] as const)('offers organization discovery with only %s', (flag) => {
    authMethodsFixture[flag] = true
    render(<LoginPage />)

    fireEvent.click(screen.getByRole('button', { name: 'login.tabEnterprise' }))
    expect(screen.getByText('organization discovery').closest('[hidden]')).toBeNull()
  })

  it('preserves configured session bootstrap when the method catalog is unavailable', () => {
    authMethodsFixture.methods = []
    authMethodsFixture.bootstrapEnabled = true
    authMethodsFixture.isError = true
    render(<LoginPage />)

    fireEvent.click(screen.getByRole('button', { name: 'login.tabEnterprise' }))
    expect(screen.getByText('session bootstrap').closest('[hidden]')).toBeNull()
  })

  it.each(['unavailable', 'cancelled'])('recovers the organization and exact destination after %s', async (status) => {
    const target = '/space/team/skill?version=1.2.3#install'
    rememberEnterpriseLogin('acme', target)
    authMethodsFixture.enterpriseEnabled = true
    authMethodsFixture.getMe.mockResolvedValue(null)
    authMethodsFixture.organization = 'query-org'
    authMethodsFixture.returnTo = '/query-target'
    if (status === 'unavailable') authMethodsFixture.enterpriseError = status
    else authMethodsFixture.enterpriseResume = status
    render(<LoginPage />)

    const discovery = await screen.findByText('organization discovery')
    expect(discovery.getAttribute('data-organization')).toBe('acme')
    expect(discovery.getAttribute('data-return-to')).toBe(target)
  })

  it('returns to generic login after losing recovery context even when the URL supplies a scope', async () => {
    authMethodsFixture.enterpriseEnabled = true
    authMethodsFixture.getMe.mockResolvedValue(null)
    authMethodsFixture.enterpriseError = 'unavailable'
    authMethodsFixture.organization = 'query-org'
    authMethodsFixture.returnTo = '/query-target'
    render(<LoginPage />)

    const discovery = await screen.findByText('organization discovery')
    expect(discovery.hasAttribute('data-organization')).toBe(false)
    expect(discovery.getAttribute('data-return-to')).toBe('/')
  })

  it.each(['sharedLink', 'enterpriseDiscovery'])('lets the signed-in user continue to the exact safe destination from %s', async (entry) => {
    const account = { userId: 'user-1', displayName: 'Alice', platformRoles: [] } satisfies User
    const assign = vi.fn()
    vi.stubGlobal('location', { assign })
    authMethodsFixture.enterpriseEnabled = true
    if (entry === 'sharedLink') authMethodsFixture.organization = 'acme'
    else authMethodsFixture.reason = 'enterpriseDiscovery'
    authMethodsFixture.returnTo = '/space/team/skill?version=1#install'
    authMethodsFixture.getMe.mockResolvedValue(account)
    render(<LoginPage />)

    expect((await screen.findByRole<HTMLButtonElement>('button', { name: 'Work account' })).disabled).toBe(true)
    fireEvent.click(screen.getByRole('button', { name: 'login.organizationContinueSession' }))
    expect(assign).toHaveBeenCalledWith('/space/team/skill?version=1#install')
    expect(authMethodsFixture.logout).not.toHaveBeenCalled()
  })

  it('keeps the account until logout succeeds, then offers the same organizational sign-in', async () => {
    authMethodsFixture.enterpriseEnabled = true
    authMethodsFixture.organization = 'acme'
    authMethodsFixture.returnTo = '/space/team/skill'
    authMethodsFixture.getMe.mockResolvedValue({ userId: 'user-1', displayName: 'Alice', platformRoles: [] } satisfies User)
    authMethodsFixture.logout.mockRejectedValueOnce(new Error('logout failed')).mockResolvedValueOnce(undefined)
    rememberEnterpriseLogin('acme', '/space/team/skill')
    render(<LoginPage />)

    const switchAccount = await screen.findByRole('button', { name: 'login.organizationSignOutAndSwitch' })
    const workAccount = screen.getByRole<HTMLButtonElement>('button', { name: 'Work account' })
    fireEvent.click(switchAccount)
    expect(await screen.findByText('login.organizationSignOutFailed')).toBeTruthy()
    expect(workAccount.disabled).toBe(true)

    fireEvent.click(switchAccount)
    await waitFor(() => expect(workAccount.disabled).toBe(false))
    expect(screen.queryByRole('button', { name: 'login.organizationContinueSession' })).toBeNull()
    expect(screen.getByText('organization discovery').getAttribute('data-organization')).toBe('acme')
    expect(screen.getByText('organization discovery').getAttribute('data-return-to')).toBe('/space/team/skill')
    expect(screen.getByText('organization discovery').getAttribute('data-reauthenticate')).toBe('true')
    expect(getEnterpriseLoginRecovery()).toBeUndefined()
  })

  it('offers personal sign-in when a shared organization link has no enabled protocol', async () => {
    authMethodsFixture.organization = 'acme'
    authMethodsFixture.getMe.mockResolvedValue(null)
    render(<LoginPage />)

    expect(screen.getByText('login.organizationLinkUnavailable')).toBeTruthy()
    expect(await screen.findByRole('button', { name: 'login.submit' })).toBeTruthy()
    expect(screen.queryByText('organization discovery')).toBeNull()
  })
})
