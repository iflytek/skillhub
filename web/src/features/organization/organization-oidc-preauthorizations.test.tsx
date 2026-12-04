// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import i18n from '@/i18n/config'
import { ApiError } from '@/shared/lib/api-error'
import { OrganizationDirectoryWorkspace } from './organization-directory-workspace'

const api = vi.hoisted(() => ({ candidates: vi.fn(), register: vi.fn(), withdraw: vi.fn() }))
const listConnections = vi.hoisted(() => vi.fn())
vi.mock('@/api/client', async (original) => ({
  ...await original<typeof import('@/api/client')>(),
  organizationOidcPreauthorizationApi: api,
  organizationConnectionApi: { list: listConnections },
  organizationDirectoryConnectionApi: { list: async () => [] },
  organizationDirectoryReconciliationApi: { list: async () => ({ enabled: false, sources: [] }) },
}))
vi.mock('./organization-namespace-entitlements', () => ({ OrganizationNamespaceEntitlements: () => null }))

const employee = { membershipId: 'membership-2', userName: 'alice', displayName: 'Alice' }
const active = { id: 'conn-1', displayName: 'Company SSO', adapterKey: 'oidc-standard', status: 'ACTIVE', activeRevisionId: 'rev-1' }
const registered = { ...employee, claimId: 'claim-2', loginConnectionId: active.id }
const availablePage = { items: [employee], total: 1, page: 0, size: 20 }
const registeredPage = { ...availablePage, items: [registered] }
let client: QueryClient

function workspace(canPreauthorize = true, organizationId = 'org-a') {
  return <QueryClientProvider client={client}>
    <OrganizationDirectoryWorkspace viewerId="admin-a" organizationId={organizationId} canManage canRotateSecret
      canPreauthorize={canPreauthorize} view="sources" historyLink={null} backToSourcesLink={null} />
  </QueryClientProvider>
}

// Radix Select scrolls and releases pointer capture through browser-only DOM methods.
const missingMethods = (['scrollIntoView', 'hasPointerCapture', 'releasePointerCapture'] as const)
  .filter((name) => typeof Element.prototype[name] !== 'function')
beforeAll(() => {
  for (const name of missingMethods) Object.defineProperty(Element.prototype, name, { configurable: true, value: () => false })
})
afterAll(() => {
  for (const name of missingMethods) Reflect.deleteProperty(Element.prototype, name)
})

beforeEach(async () => {
  vi.resetAllMocks()
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  await i18n.changeLanguage('en')
  api.candidates.mockResolvedValue(availablePage)
  listConnections.mockResolvedValue({ items: [active], total: 1, page: 0, size: 20 })
})

afterEach(() => {
  cleanup()
  client.clear()
  vi.restoreAllMocks()
})

async function openDialog(name: string) {
  fireEvent.click(await screen.findByRole('button', { name }))
  return within(await screen.findByRole('dialog', { name }))
}

async function chooseConnection() {
  const select = await screen.findByRole('combobox', { name: 'OIDC connection' })
  await waitFor(() => expect(select.hasAttribute('disabled')).toBe(false))
  fireEvent.click(select)
  fireEvent.click(await screen.findByRole('option', { name: active.displayName }))
}

describe('directory OIDC first sign-in', () => {
  it('requires identity management permission to load candidates and discards the draft when scope changes', async () => {
    const view = render(workspace(false))
    await screen.findByRole('heading', { name: 'Directory sources' })
    expect(screen.queryByRole('region', { name: 'OIDC first sign-in' })).toBeNull()
    expect(api.candidates).not.toHaveBeenCalled()

    view.rerender(workspace())
    const dialog = await openDialog('Register subject')
    fireEvent.change(dialog.getByLabelText('OIDC subject'), { target: { value: 'draft-for-a' } })
    api.candidates.mockResolvedValue({ ...availablePage, items: [] })
    view.rerender(workspace(true, 'org-b'))
    await screen.findByText('No SCIM employees are awaiting their first sign-in.')
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.queryByText('Alice (alice)')).toBeNull()
    expect(screen.queryByDisplayValue('draft-for-a')).toBeNull()
    expect(api.candidates).toHaveBeenLastCalledWith('org-b', 0, 20, expect.any(AbortSignal))
    view.rerender(workspace(false, 'org-b'))
    expect(screen.queryByRole('region', { name: 'OIDC first sign-in' })).toBeNull()
  })

  it('registers from later employee and connection pages, preserves the exact subject, and refreshes status and focus', async () => {
    api.candidates.mockImplementation(async (_org: string, page: number) => ({
      items: page === 0 ? [{ membershipId: 'member-first', userName: 'first' }] : [employee], total: 21, page, size: 20,
    }))
    listConnections.mockImplementation(async (_org: string, page: number) => ({
      items: page === 1 ? [active] : [
        { ...active, id: 'paused', displayName: 'Suspended', status: 'SUSPENDED' },
        { ...active, id: 'wrong-protocol', displayName: 'SAML', adapterKey: 'saml' },
        { ...active, id: 'unpublished', displayName: 'No active revision', activeRevisionId: null },
      ], total: 21, page, size: 20,
    }))
    api.register.mockImplementation(async () => {
      api.candidates.mockResolvedValue({ ...registeredPage, total: 21, page: 1 })
      return registered
    })
    render(workspace())
    const region = within(await screen.findByRole('region', { name: 'OIDC first sign-in' }))
    fireEvent.click(await region.findByRole('button', { name: i18n.t('pagination.next') }))
    await region.findByText('Alice (alice)')
    const dialog = await openDialog('Register subject')
    const select = dialog.getByRole('combobox', { name: 'OIDC connection' })
    expect(select.hasAttribute('disabled')).toBe(true)
    fireEvent.click(await dialog.findByRole('button', { name: 'Load more connections' }))
    await waitFor(() => expect(select.hasAttribute('disabled')).toBe(false))
    fireEvent.click(select)
    expect(screen.queryByRole('option', { name: 'SAML' })).toBeNull()
    expect(screen.queryByRole('option', { name: 'Suspended' })).toBeNull()
    expect(screen.queryByRole('option', { name: 'No active revision' })).toBeNull()
    fireEvent.click(await screen.findByRole('option', { name: active.displayName }))
    const subject = '  MiX:e\u0301/+001  '
    fireEvent.change(dialog.getByLabelText('OIDC subject'), { target: { value: subject } })
    fireEvent.click(dialog.getByRole('button', { name: 'Register subject' }))

    await region.findByText('Subject registered for Alice (alice).')
    expect(api.register).toHaveBeenCalledExactlyOnceWith('org-a', { membershipId: employee.membershipId, loginConnectionId: active.id, subject })
    expect(listConnections).toHaveBeenCalledWith('org-a', 1, 20)
    expect(region.getByText(`Registered · Connection ${active.id}`)).toBeTruthy()
    const withdraw = region.getByRole('button', { name: 'Withdraw registration' })
    await waitFor(() => expect(document.activeElement).toBe(withdraw))
    expect(screen.queryByDisplayValue(subject)).toBeNull()
    expect(document.body.textContent).not.toContain(subject)
  })

  it('confirms withdrawal, keeps the existing claim on failure and announces a successful retry', async () => {
    api.candidates.mockResolvedValue(registeredPage)
    api.withdraw.mockRejectedValueOnce(new Error('unexpected private details')).mockImplementationOnce(async () => {
      api.candidates.mockResolvedValue(availablePage)
    })
    render(workspace())
    const first = await openDialog('Withdraw registration')
    expect(first.getByText(/Withdraw the unused registration for Alice/).textContent)
      .toContain('permanently prevents registering the same subject on this connection again, even for this employee')
    fireEvent.click(first.getByRole('button', { name: i18n.t('dialog.cancel') }))
    expect(api.withdraw).not.toHaveBeenCalled()
    const dialog = await openDialog('Withdraw registration')
    const confirm = dialog.getByRole('button', { name: 'Withdraw registration' })
    fireEvent.click(confirm)
    expect((await dialog.findByRole('alert')).textContent).toContain('Could not withdraw this registration')
    expect(document.body.textContent).not.toContain('unexpected private details')
    expect(listConnections).not.toHaveBeenCalled()
    fireEvent.click(confirm)
    await screen.findByText('Registration withdrawn for Alice (alice).')
    expect(api.withdraw).toHaveBeenLastCalledWith('org-a', registered.claimId)
    expect(screen.getByText('No subject registered')).toBeTruthy()
  })

  it('prevents a multiline paste from silently producing a different subject', async () => {
    render(workspace())
    const dialog = await openDialog('Register subject')
    await chooseConnection()
    const input = dialog.getByLabelText('OIDC subject')
    fireEvent.change(input, { target: { value: 'old-value' } })
    const submit = dialog.getByRole<HTMLButtonElement>('button', { name: 'Register subject' })
    expect(fireEvent.paste(input, { clipboardData: { getData: () => 'line-1\r\nline-2' } })).toBe(false)
    expect(submit.disabled).toBe(true)
    expect(dialog.getByRole('alert').textContent).toContain('exact subject on one line')
    fireEvent.change(input, { target: { value: 'correct-value' } })
    expect(submit.disabled).toBe(false)
    expect(api.register).not.toHaveBeenCalled()
  })

  it('reports conflicts without echoing the submitted subject and preserves the editable draft', async () => {
    const subject = 'sensitive-test-marker'
    api.register.mockRejectedValue(new ApiError(subject, 409))
    render(workspace())
    const dialog = await openDialog('Register subject')
    await chooseConnection()
    const input = dialog.getByLabelText<HTMLInputElement>('OIDC subject')
    fireEvent.change(input, { target: { value: subject } })
    fireEvent.click(dialog.getByRole('button', { name: 'Register subject' }))
    expect((await dialog.findByRole('alert')).textContent).toContain('conflicts with an existing identity')
    expect(input.value).toBe(subject)
    expect(document.body.textContent).not.toContain(subject)
    expect(screen.queryByText(/Subject registered for/)).toBeNull()
  })

  it('distinguishes a failed candidate read from an empty list and allows a retry', async () => {
    api.candidates.mockRejectedValueOnce(new Error('fixture failure'))
    render(workspace())
    const region = within(await screen.findByRole('region', { name: 'OIDC first sign-in' }))
    expect((await region.findByRole('alert')).textContent).toContain('Could not load employees')
    expect(region.queryByText('No SCIM employees are awaiting their first sign-in.')).toBeNull()
    fireEvent.click(region.getByRole('button', { name: i18n.t('organizations.retry') }))
    await region.findByText('Alice (alice)')
  })
})
