/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import type { EnterpriseLoginConfirmation } from '@/api/client'
import en from '@/i18n/locales/en.json'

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
  authApi: {
    getEnterpriseLoginConfirmation: effects.load,
    completeEnterpriseLoginConfirmation: effects.submit,
  },
}))

vi.mock('@/features/auth/auth-shell', () => ({
  AuthShell: ({ children }: { children: React.ReactNode }) => children,
}))

vi.mock('@/shared/lib/base-path', () => ({
  withBasePath: (path: string) => `/skillhub${path}`,
}))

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
    ['Continue sign-in', 'continue', '/dashboard/organizations?tab=members'],
    ['Use another account', 'switch-account', '/api/v1/auth/enterprise/example/start?reauthenticate=true'],
    ['Cancel', 'cancel', '/login?returnTo=%2Fdashboard'],
  ])('sends the %s action and reloads to the server-selected application path', async (label, choice, redirectTo) => {
    effects.submit.mockResolvedValue({ redirectTo })
    renderConfirmation()

    fireEvent.click(await screen.findByRole('button', { name: label }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith(`/skillhub${redirectTo}`))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(attempt, choice)
  })

  it('confirms binding distinctly from signing in and follows the binding result', async () => {
    effects.load.mockResolvedValue({ ...confirmation, linking: true })
    effects.submit.mockResolvedValue({ redirectTo: '/dashboard/organizations?oidcLink=linked' })
    renderConfirmation()

    expect(await screen.findByRole('heading', { name: 'Link organization account' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Continue sign-in' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'Confirm link' }))
    await waitFor(() => expect(effects.replace).toHaveBeenCalledWith('/skillhub/dashboard/organizations?oidcLink=linked'))
    expect(effects.submit).toHaveBeenCalledExactlyOnceWith(attempt, 'continue')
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
    await waitFor(() => expect(effects.replace).toHaveBeenCalledExactlyOnceWith('/skillhub/login?returnTo=%2Fdashboard'))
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

  it.each(['load', 'submit'] as const)('shows only recovery instructions if %s indicates an expired attempt', async (step) => {
    effects[step].mockRejectedValue(new Error('internal assertion detail'))
    renderConfirmation()

    if (step === 'submit') fireEvent.click(await screen.findByRole('button', { name: 'Continue sign-in' }))

    expect((await screen.findByRole('alert')).textContent).toMatch(/could not finish confirming/)
    expect(screen.queryByText('internal assertion detail')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Continue sign-in' })).toBeNull()
    expect(effects.replace).not.toHaveBeenCalled()
  })

  it.each(['https://external.example/', '//external.example/', '/\\external.example/'])(
    'does not follow an unsafe redirect returned by the action',
    async (redirectTo) => {
      effects.submit.mockResolvedValue({ redirectTo })
      renderConfirmation()

      fireEvent.click(await screen.findByRole('button', { name: 'Continue sign-in' }))
      expect(await screen.findByRole('alert')).toBeTruthy()
      expect(effects.replace).not.toHaveBeenCalled()
    },
  )
})
