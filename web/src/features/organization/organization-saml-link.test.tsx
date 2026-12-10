/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { OrganizationSamlLink } from './organization-saml-link'

const api = vi.hoisted(() => ({ options: vi.fn(), prepare: vi.fn() }))
vi.mock('@/api/client', () => ({ employeeSamlApi: api }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
let client: QueryClient
beforeEach(() => {
  vi.resetAllMocks()
  client = new QueryClient()
  vi.stubGlobal('location', { assign: vi.fn() })
})
afterEach(() => {
  cleanup()
  client.clear()
  vi.unstubAllGlobals()
})
async function open(passwordAvailable: boolean, oidcAvailable: boolean) {
  api.options.mockResolvedValue([{ connectionId: 'staff', displayName: 'Staff SAML', passwordAvailable, oidcAvailable }])
  render(<QueryClientProvider client={client}><OrganizationSamlLink viewerId="employee" organizationId="org" organizationName="Acme" /></QueryClientProvider>)
  fireEvent.click(await screen.findByRole('button', { name: 'employeeSaml.openFor' }))
}

it('shows a recovery step when an available SAML connection has no current proof method', async () => {
  api.options.mockResolvedValue([{ connectionId: 'staff', displayName: 'Staff SAML', passwordAvailable: false, oidcAvailable: false }])
  render(<QueryClientProvider client={client}><OrganizationSamlLink viewerId="employee" organizationId="org" organizationName="Acme" /></QueryClientProvider>)
  expect(await screen.findByText('employeeSaml.noProof')).toBeTruthy()
  expect(screen.queryByRole('button')).toBeNull()
  expect(api.prepare).not.toHaveBeenCalled()
})

it('asks the employee to choose a SAML connection when several are available', async () => {
  api.options.mockResolvedValue(['First', 'Second'].map(name => ({ connectionId: name, displayName: name, oidcAvailable: true })))
  render(<QueryClientProvider client={client}><OrganizationSamlLink viewerId="employee" organizationId="org" organizationName="Acme" /></QueryClientProvider>)
  fireEvent.click(await screen.findByRole('button', { name: 'employeeSaml.openFor' }))
  expect(screen.getByRole('combobox').textContent).toContain('employeeSaml.chooseConnection')
  expect(screen.getByRole<HTMLButtonElement>('button', { name: 'employeeSaml.continue' }).disabled).toBe(true)
})

it('lets an OIDC-only employee prove the original account without a password', async () => {
  const authorizationUrl = 'https://idp.example.org/oidc/auth'
  api.prepare.mockResolvedValue({ authorizationUrl })
  await open(false, true)
  expect(screen.queryByLabelText('organizationLdapLink.currentPassword')).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: 'employeeSaml.continue' }))
  await waitFor(() => expect(window.location.assign).toHaveBeenCalledWith(authorizationUrl))
  expect(api.prepare).toHaveBeenCalledExactlyOnceWith('org', 'staff', { method: 'OIDC' }, expect.any(AbortSignal))
})

it('discards the password when the employee switches proof methods', async () => {
  await open(true, true)
  const label = 'organizationLdapLink.currentPassword'
  fireEvent.change(screen.getByLabelText(label), { target: { value: 'discard this test value' } })
  fireEvent.click(screen.getByRole('radio', { name: 'employeeSaml.method.OIDC' }))
  expect(screen.queryByLabelText(label)).toBeNull()
  fireEvent.click(screen.getByRole('radio', { name: 'employeeSaml.method.PASSWORD' }))
  expect(screen.getByLabelText<HTMLInputElement>(label).value).toBe('')
  expect(api.prepare).not.toHaveBeenCalled()
})

it('keeps the employee in the dialog and clears the password after a failed verification', async () => {
  api.prepare.mockRejectedValue(new Error('Verification failed'))
  await open(true, false)
  const password = screen.getByLabelText<HTMLInputElement>('organizationLdapLink.currentPassword')
  fireEvent.change(password, { target: { value: 'example proof' } })
  fireEvent.click(screen.getByRole('button', { name: 'employeeSaml.continue' }))
  expect(await screen.findByRole('alert')).toBeTruthy()
  expect(password.value).toBe('')
  expect(api.prepare).toHaveBeenCalledExactlyOnceWith('org', 'staff', { method: 'PASSWORD', currentPassword: 'example proof' }, expect.any(AbortSignal))
  expect(window.location.assign).not.toHaveBeenCalled()
})
