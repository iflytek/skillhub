// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { OrganizationLdapLink } from './organization-ldap-link'

const api = vi.hoisted(() => ({ options: vi.fn(), prepare: vi.fn(), complete: vi.fn() }))
vi.mock('@/api/client', () => ({ organizationLdapLinkApi: api }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({
  t: (key: string, values?: { accountName: string; connectionName?: string }) => {
    if (key === 'organizationLdapLink.reviewAccount') return `${values?.accountName} from ${values?.connectionName}`
    if (key === 'organizationLdapLink.platformAccount') return `Current SkillHub account: ${values?.accountName}`
    return key
  },
}) }))

let client: QueryClient
beforeEach(() => {
  vi.resetAllMocks()
  client = new QueryClient()
  api.options.mockResolvedValue([{ connectionId: 'ldap-a', displayName: 'Staff directory' }])
  api.prepare.mockResolvedValue({ attempt: 'scope-a', accountName: 'Employee A' })
  api.complete.mockResolvedValue(null)
})
afterEach(() => {
  cleanup()
  client.clear()
})

function renderLink() {
  render(<QueryClientProvider client={client}>
    <OrganizationLdapLink viewer={{ userId: 'employee-a', displayName: 'SkillHub Employee', email: 'staff@example.org' }}
      organizationId="organization-a" organizationName="Team A" />
  </QueryClientProvider>)
}

it('reveals no link action when the server returns no eligible connection', async () => {
  api.options.mockResolvedValue([])
  renderLink()
  await waitFor(() => expect(client.getQueryState(['organizations', 'employee-a', 'ldapLinkOptions', 'organization-a'])?.status).toBe('success'))
  expect(screen.queryByRole('button', { name: 'organizationLdapLink.openFor' })).toBeNull()
  expect(screen.queryByLabelText('login.ldapPassword')).toBeNull()
})

it.each(['confirm', 'cancel'] as const)('uses %s for the same prepared organization account', async (action) => {
  renderLink()
  fireEvent.click(await screen.findByRole('button', { name: 'organizationLdapLink.openFor' }))
  const dialog = within(await screen.findByRole('dialog'))
  const directoryPassword = dialog.getByLabelText<HTMLInputElement>('login.ldapPassword')
  const currentPassword = dialog.getByLabelText<HTMLInputElement>('organizationLdapLink.currentPassword')
  fireEvent.change(dialog.getByLabelText('login.ldapUsername'), { target: { value: 'employee-a' } })
  fireEvent.change(directoryPassword, { target: { value: 'directory-password' } })
  fireEvent.change(currentPassword, { target: { value: 'platform-password' } })
  fireEvent.click(dialog.getByRole('button', { name: 'organizationLdapLink.prepare' }))

  expect(api.prepare).toHaveBeenCalledExactlyOnceWith('organization-a', 'ldap-a', {
    username: 'employee-a', password: 'directory-password', currentPassword: 'platform-password',
  }, expect.any(AbortSignal))
  expect(directoryPassword.value).toBe('')
  expect(currentPassword.value).toBe('')
  const review = await dialog.findByRole('heading', { name: 'organizationLdapLink.review' })
  expect(document.activeElement).toBe(review)
  expect(dialog.getByText('Employee A from Staff directory')).toBeTruthy()
  expect(dialog.getByText('Current SkillHub account: SkillHub Employee')).toBeTruthy()
  expect(dialog.queryByLabelText('login.ldapPassword')).toBeNull()
  expect(dialog.queryByLabelText('organizationLdapLink.currentPassword')).toBeNull()
  expect(api.complete).not.toHaveBeenCalled()
  fireEvent.click(dialog.getByRole('button', { name: action === 'confirm' ? 'organizationLdapLink.confirm' : 'dialog.cancel' }))

  expect(api.complete).toHaveBeenCalledExactlyOnceWith('organization-a', 'ldap-a', action, { attempt: 'scope-a' }, expect.any(AbortSignal))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(screen.queryByText('organizationLdapLink.linked') !== null).toBe(action === 'confirm')
})
