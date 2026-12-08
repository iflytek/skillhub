/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { OrganizationCasLink } from './organization-cas-link'

const api = vi.hoisted(() => ({ options: vi.fn(), prepare: vi.fn() }))
vi.mock('@/api/client', () => ({ organizationCasLinkApi: api }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

const missingSelectMethods = (['scrollIntoView', 'hasPointerCapture', 'releasePointerCapture'] as const)
  .filter((method) => typeof Element.prototype[method] !== 'function')
let queryClient: QueryClient

beforeAll(() => {
  for (const method of missingSelectMethods) Object.defineProperty(Element.prototype, method, { configurable: true, value: () => false })
})
afterAll(() => {
  for (const method of missingSelectMethods) Reflect.deleteProperty(Element.prototype, method)
})
beforeEach(() => {
  vi.resetAllMocks()
  queryClient = new QueryClient()
})
afterEach(() => {
  cleanup()
  queryClient.clear()
  vi.unstubAllGlobals()
})

function renderLink() {
  render(
    <QueryClientProvider client={queryClient}>
      <OrganizationCasLink viewerId="viewer-a" organizationId="org-a" organizationName="Nebula" />
    </QueryClientProvider>,
  )
}

describe('CAS self-link', () => {
  it('does not offer a link for an organization with no eligible connections', async () => {
    api.options.mockResolvedValue([])
    renderLink()
    await waitFor(() => expect(queryClient.getQueryState(['organizations', 'viewer-a', 'casLinkOptions', 'org-a'])?.status).toBe('success'))
    expect(screen.queryByRole('button', { name: 'organizationCas.openFor' })).toBeNull()
  })

  it('sends only the local password for the chosen connection and continues to its CAS provider', async () => {
    const assign = vi.fn()
    vi.stubGlobal('location', { assign })
    api.options.mockResolvedValue([{ connectionId: 'first', displayName: 'First CAS' }, { connectionId: 'second', displayName: 'Second CAS' }])
    const authorizationUrl = 'https://cas.example.org/cas/login?service=https%3A%2F%2Fapp.example.org%2Fskillhub%2Fcallback'
    api.prepare.mockResolvedValue({ authorizationUrl })
    renderLink()

    fireEvent.click(await screen.findByRole('button', { name: 'organizationCas.openFor' }))
    const submit = screen.getByRole<HTMLButtonElement>('button', { name: 'organizationCas.prepare' })
    expect(submit.disabled).toBe(true)
    fireEvent.keyDown(screen.getByRole('combobox', { name: 'organizationCas.connection' }), { key: 'ArrowDown' })
    fireEvent.click(await screen.findByRole('option', { name: 'Second CAS' }))
    const password = screen.getByLabelText<HTMLInputElement>('organizationLdapLink.currentPassword')
    fireEvent.change(password, { target: { value: 'local-test-password' } })
    fireEvent.click(submit)

    expect(password.value).toBe('')
    expect(api.prepare).toHaveBeenCalledExactlyOnceWith('org-a', 'second', { currentPassword: 'local-test-password' }, expect.any(AbortSignal))
    await waitFor(() => expect(assign).toHaveBeenCalledExactlyOnceWith(authorizationUrl))
  })

  it('does not silently repoint an open password dialog if the selected CAS connection disappears', async () => {
    api.options.mockResolvedValue([{ connectionId: 'staff', displayName: 'Staff CAS' }])
    renderLink()
    fireEvent.click(await screen.findByRole('button', { name: 'organizationCas.openFor' }))
    const submit = screen.getByRole<HTMLButtonElement>('button', { name: 'organizationCas.prepare' })
    expect(submit.disabled).toBe(false)

    act(() => {
      queryClient.setQueryData(['organizations', 'viewer-a', 'casLinkOptions', 'org-a'], [{ connectionId: 'partner', displayName: 'Partner CAS' }])
    })
    await waitFor(() => expect(submit.disabled).toBe(true))
    fireEvent.click(submit)
    expect(api.prepare).not.toHaveBeenCalled()
  })

  it('clears the password and gives a retryable error if the authorization URL is unsafe', async () => {
    const assign = vi.fn()
    vi.stubGlobal('location', { assign })
    api.options.mockResolvedValue([{ connectionId: 'staff', displayName: 'Staff CAS' }])
    const unsafe = 'http://non-loopback.example.org/private'
    api.prepare.mockResolvedValue({ authorizationUrl: unsafe })
    renderLink()

    fireEvent.click(await screen.findByRole('button', { name: 'organizationCas.openFor' }))
    const password = screen.getByLabelText<HTMLInputElement>('organizationLdapLink.currentPassword')
    fireEvent.change(password, { target: { value: 'local-test-password' } })
    fireEvent.click(screen.getByRole('button', { name: 'organizationCas.prepare' }))

    expect((await screen.findByRole('alert')).textContent).toBe('organizationCas.prepareError')
    expect(password.value).toBe('')
    expect(document.activeElement).toBe(password)
    expect(screen.queryByText(unsafe)).toBeNull()
    expect(assign).not.toHaveBeenCalled()
  })
})