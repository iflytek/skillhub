// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import en from '@/i18n/locales/en.json'

const operations = vi.hoisted(() => ({
  options: vi.fn(),
  start: vi.fn(),
  assign: vi.fn(),
}))
const feishu = vi.hoisted(() => ({ options: vi.fn(), oidcStart: vi.fn(), start: vi.fn() }))
const dingtalk = vi.hoisted(() => ({ options: vi.fn(), oidcStart: vi.fn(), start: vi.fn() }))

vi.mock('@/api/client', () => ({
  organizationOidcLinkApi: { options: operations.options, start: operations.start },
  organizationFeishuLinkApi: feishu,
  organizationDingtalkLinkApi: dingtalk,
}))

import { OrganizationOidcLink } from './organization-oidc-link'

const i18n = createInstance()
const available = { connections: [{ publicHandle: 'company-oidc', displayName: 'Company SSO' }] }
let queryClient: QueryClient

beforeAll(async () => {
  await i18n.init({ lng: 'en', resources: { en: { translation: en } } })
})

beforeEach(() => {
  vi.resetAllMocks()
  operations.options.mockResolvedValue(available)
  queryClient = new QueryClient()
  vi.stubGlobal('location', { assign: operations.assign })
})

afterEach(() => {
  cleanup()
  queryClient.clear()
  vi.unstubAllGlobals()
})

function renderLink(protocol?: 'feishu' | 'dingtalk') {
  render(
    <QueryClientProvider client={queryClient}>
      <I18nextProvider i18n={i18n}>
        <OrganizationOidcLink viewerId="member-a" organizationId="org-a" organizationName="Team A" protocol={protocol} />
      </I18nextProvider>
    </QueryClientProvider>,
  )
}

function openLink() {
  fireEvent.click(screen.getByRole('button', { name: 'Link an account for Team A' }))
  return within(screen.getByRole('dialog', { name: 'Link organization account' }))
}

async function submitPassword() {
  const password = await screen.findByLabelText<HTMLInputElement>('Current SkillHub password')
  fireEvent.change(password, { target: { value: 'example-test-password' } })
  fireEvent.submit(password.closest('form')!)
  return password
}

describe('organization account linking dialog', () => {
  it('fetches a selected organization on demand and shows an empty state without a password form', async () => {
    operations.options.mockResolvedValue({ connections: [] })
    renderLink()
    expect(operations.options).not.toHaveBeenCalled()

    const dialog = openLink()
    expect(dialog.getByRole('status').textContent).toBe('Loading...')
    expect(await dialog.findByText('Account linking is currently unavailable for this organization or account.')).toBeTruthy()
    expect(dialog.queryByLabelText('Current SkillHub password')).toBeNull()
    expect(operations.options).toHaveBeenCalledExactlyOnceWith('org-a', expect.any(AbortSignal))
  })

  it('offers retry for option errors without rendering provider details', async () => {
    operations.options.mockRejectedValueOnce(new Error('internal failure'))
    renderLink()
    const dialog = openLink()

    expect(await dialog.findByRole('alert')).toBeTruthy()
    expect(dialog.queryByText('internal failure')).toBeNull()
    fireEvent.click(dialog.getByRole('button', { name: 'Retry' }))
    expect(await dialog.findByLabelText('Current SkillHub password')).toBeTruthy()
    expect(operations.options).toHaveBeenCalledTimes(2)
  })

  it('clears the password on submit, starts only one request, and follows an HTTPS provider URL', async () => {
    let resolve!: (value: { authorizationUrl: string }) => void
    operations.start.mockReturnValue(new Promise(done => { resolve = done }))
    renderLink()
    openLink()

    const password = await submitPassword()
    expect(password.value).toBe('')
    expect(password.disabled).toBe(true)
    fireEvent.submit(password.closest('form')!)
    expect(operations.start).toHaveBeenCalledExactlyOnceWith('org-a', 'company-oidc', 'example-test-password', expect.any(AbortSignal))
    expect(queryClient.getMutationCache().getAll()).toHaveLength(0)
    await act(async () => {
      resolve({ authorizationUrl: 'https://login.example.com/authorize?mock=1' })
    })
    expect(operations.assign).toHaveBeenCalledExactlyOnceWith('https://login.example.com/authorize?mock=1')
  })

  it('discards a late authorization URL if the dialog was closed while the request was pending', async () => {
    let resolve!: (value: { authorizationUrl: string }) => void
    operations.start.mockReturnValue(new Promise(done => { resolve = done }))
    renderLink()
    const dialog = openLink()

    await submitPassword()
    const signal = operations.start.mock.calls[0][3] as AbortSignal
    fireEvent.click(dialog.getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(signal.aborted).toBe(true)
    await act(async () => { resolve({ authorizationUrl: 'https://login.example.com/authorize' }) })
    expect(operations.assign).not.toHaveBeenCalled()
    expect(await openLink().findByLabelText<HTMLInputElement>('Current SkillHub password')).toHaveProperty('value', '')
  })

  it('keeps a failed password attempt out of the form and offers a fresh attempt', async () => {
    operations.start.mockRejectedValueOnce(new Error('private password validation detail'))
      .mockResolvedValueOnce({ authorizationUrl: 'https://login.example.com/authorize' })
    renderLink()
    const dialog = openLink()

    const password = await submitPassword()
    expect(await dialog.findByRole('alert')).toBeTruthy()
    expect(dialog.queryByText('private password validation detail')).toBeNull()
    expect(password.value).toBe('')
    expect(operations.assign).not.toHaveBeenCalled()

    await submitPassword()
    await waitFor(() => expect(operations.assign).toHaveBeenCalledOnce())
    expect(operations.start).toHaveBeenCalledTimes(2)
  })

  it.each([
    'http://login.example.com/authorize',
    '//login.example.com/authorize',
    'https://example.com@evil.example.com/redirect',
  ])('rejects unsafe provider destination %s and lets the employee retry', async (authorizationUrl) => {
    operations.start.mockResolvedValue({ authorizationUrl })
    renderLink()
    const dialog = openLink()

    const password = await submitPassword()
    expect(await dialog.findByRole('alert')).toBeTruthy()
    expect(password.value).toBe('')
    expect(password.disabled).toBe(false)
    expect(dialog.queryByText(authorizationUrl)).toBeNull()
    expect(operations.assign).not.toHaveBeenCalled()
  })

  it('links a DingTalk account with the DingTalk API and labels', async () => {
    dingtalk.options.mockResolvedValue(available)
    dingtalk.start.mockResolvedValue({ authorizationUrl: 'https://login.dingtalk.com/oauth2/auth' })
    renderLink('dingtalk')

    fireEvent.click(screen.getByRole('button', {
      name: en.organizationDingtalkLink.openFor.replace('{{organizationName}}', 'Team A'),
    }))
    const dialog = within(screen.getByRole('dialog', { name: en.organizationDingtalkLink.open }))
    expect(await dialog.findByText(en.organizationDingtalkLink.passwordHint)).toBeTruthy()
    expect(dialog.getByText(en.organizationDingtalkLink.oidcDivider)).toBeTruthy()
    expect(dingtalk.options).toHaveBeenCalledExactlyOnceWith('org-a', expect.any(AbortSignal))

    const password = dialog.getByLabelText<HTMLInputElement>(en.organizationDingtalkLink.password)
    fireEvent.change(password, { target: { value: 'example-test-password' } })
    fireEvent.submit(password.closest('form')!)
    await waitFor(() => expect(dingtalk.start).toHaveBeenCalledExactlyOnceWith(
      'org-a', 'company-oidc', 'example-test-password', expect.any(AbortSignal),
    ))
    expect(operations.start).not.toHaveBeenCalled()
    expect(operations.assign).toHaveBeenCalledExactlyOnceWith('https://login.dingtalk.com/oauth2/auth')
  })

  it('starts DingTalk linking through the original OIDC proof', async () => {
    dingtalk.options.mockResolvedValue(available)
    dingtalk.oidcStart.mockResolvedValue({ authorizationUrl: 'https://login.dingtalk.com/oauth2/auth?state=proof' })
    renderLink('dingtalk')

    fireEvent.click(screen.getByRole('button', {
      name: en.organizationDingtalkLink.openFor.replace('{{organizationName}}', 'Team A'),
    }))
    fireEvent.click(await screen.findByRole('button', { name: en.organizationDingtalkLink.oidcStart }))
    await waitFor(() => expect(dingtalk.oidcStart).toHaveBeenCalledExactlyOnceWith('org-a', 'company-oidc', expect.any(AbortSignal)))
    expect(operations.assign).toHaveBeenCalledExactlyOnceWith('https://login.dingtalk.com/oauth2/auth?state=proof')
  })

  it('requires a choice if more than one sign-in connection exists', async () => {
    operations.options.mockResolvedValue({ connections: [
      ...available.connections,
      { publicHandle: 'second-oidc', displayName: 'Alternate SSO' },
    ] })
    const restoreScroll = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'scrollIntoView')
    Object.defineProperty(HTMLElement.prototype, 'scrollIntoView', { configurable: true, value: vi.fn() })
    try {
      renderLink()
      const dialog = openLink()
      const password = await dialog.findByLabelText<HTMLInputElement>('Current SkillHub password')
      expect(password.disabled).toBe(true)

      const trigger = dialog.getByRole('combobox', { name: 'Organization sign-in method' })
      fireEvent.keyDown(trigger, { key: 'ArrowDown' })
      const list = within(await screen.findByRole('listbox'))
      fireEvent.click(list.getByRole('option', { name: 'Alternate SSO' }))
      await waitFor(() => expect(password.disabled).toBe(false))
      expect(operations.start).not.toHaveBeenCalled()
    } finally {
      if (restoreScroll) Object.defineProperty(HTMLElement.prototype, 'scrollIntoView', restoreScroll)
      else delete (HTMLElement.prototype as Partial<HTMLElement>).scrollIntoView
    }
  })
})
