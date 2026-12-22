/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import type { OrganizationLoginConnection } from '@/api/client'
import { OrganizationLoginConnections } from './organization-login-connections'

const { api, registrations, bindings } = vi.hoisted(() => ({
  api: { list: vi.fn(), management: vi.fn(), get: vi.fn(), createCas: vi.fn(), reviseCas: vi.fn(),
    test: vi.fn(), activate: vi.fn(), changeStatus: vi.fn(), resume: vi.fn() },
  registrations: { list: vi.fn(), candidates: vi.fn(), register: vi.fn(), revoke: vi.fn() },
  bindings: { list: vi.fn(), revoke: vi.fn() },
}))
vi.mock('@/api/client', () => ({ organizationConnectionApi: api, organizationCasRegistrationApi: registrations, organizationCasBindingApi: bindings }))
vi.mock('@/shared/lib/toast', () => ({ toast: { success: vi.fn() } }))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))

const revision = {
  id: 'cas-current', revision: 1, secretConfigured: false,
  casConfiguration: { authority: 'staff', serverUrl: 'https://cas.example.org/cas', version: 'CAS_3_0', subjectAttribute: 'employeeID' },
} satisfies NonNullable<OrganizationLoginConnection['latestRevision']>
const connection = {
  id: 'cas-a', adapterKey: 'cas', protocol: 'CAS', displayName: 'Staff CAS', status: 'DRAFT', latestRevision: revision,
  casCallbackUrl: 'https://example.org/skillhub/api/v1/auth/enterprise/cas/opaque/callback',
}
const active = { ...connection, status: 'ACTIVE', activeRevisionId: revision.id, activeRevision: revision }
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
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  api.management.mockResolvedValue({ enabled: false, casEnabled: true })
  api.list.mockResolvedValue({ items: [connection], total: 1 })
  api.get.mockResolvedValue(connection)
  registrations.list.mockResolvedValue({ items: [], total: 0 })
  registrations.candidates.mockResolvedValue({ items: [], total: 0 })
})
afterEach(() => {
  cleanup()
  queryClient.clear()
  vi.unstubAllGlobals()
})

function renderConnections(canManage = true) {
  render(
    <QueryClientProvider client={queryClient}>
      <OrganizationLoginConnections viewerId="viewer-a" organizationId="org-a" canManage={canManage} canWriteSecret />
    </QueryClientProvider>,
  )
}

async function showDetails() {
  fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))
  await screen.findByText('organizationConnections.configurationDetails')
}

async function confirmAction(label: string) {
  fireEvent.click(await screen.findByRole('button', { name: label }))
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: label }))
}

describe('CAS management', () => {
  it('creates a CAS draft and revises its endpoint without editing subject semantics', async () => {
    api.createCas.mockResolvedValue(connection)
    api.reviseCas.mockResolvedValue(connection)
    renderConnections()

    fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.wizardCas' }))
    const create = within(screen.getByRole('dialog'))
    fireEvent.change(create.getByLabelText('organizationConnections.name'), { target: { value: connection.displayName } })
    const { authority, serverUrl, subjectAttribute } = revision.casConfiguration
    fireEvent.change(create.getByLabelText('organizationCas.fields.authority'), { target: { value: authority } })
    fireEvent.change(create.getByLabelText('organizationCas.fields.serverUrl'), { target: { value: serverUrl } })
    fireEvent.change(create.getByLabelText('organizationCas.fields.subjectAttribute'), { target: { value: subjectAttribute } })
    fireEvent.click(create.getByRole('button', { name: 'organizationConnections.saveDraft' }))
    await waitFor(() => expect(api.createCas).toHaveBeenCalledExactlyOnceWith('org-a', {
      displayName: connection.displayName, configuration: revision.casConfiguration,
    }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())

    await showDetails()
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.edit' }))
    const edit = within(screen.getByRole('dialog'))
    expect(edit.getByLabelText<HTMLInputElement>('organizationCas.fields.authority').readOnly).toBe(true)
    expect(edit.getByLabelText<HTMLInputElement>('organizationCas.fields.subjectAttribute').readOnly).toBe(true)
    fireEvent.change(edit.getByLabelText('organizationCas.fields.serverUrl'), { target: { value: 'https://new.example.org/cas' } })
    fireEvent.click(edit.getByRole('button', { name: 'organizationConnections.saveDraft' }))
    await waitFor(() => expect(api.reviseCas).toHaveBeenCalledExactlyOnceWith('org-a', connection.id, {
      expectedRevisionId: revision.id, configuration: { ...revision.casConfiguration, serverUrl: 'https://new.example.org/cas' },
    }))
  })

  it('copies the public subpath callback and activates, pauses and resumes a CAS draft tested without a secret', async () => {
    const copy = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText: copy } })
    api.test.mockImplementation(async () => {
      api.get.mockResolvedValue({ ...connection, lastTestedRevisionId: revision.id })
      return { success: true, revisionId: revision.id }
    })
    api.activate.mockImplementation(async () => { api.get.mockResolvedValue(active); return active })
    api.changeStatus.mockImplementation(async () => { api.get.mockResolvedValue({ ...active, status: 'SUSPENDED' }) })
    api.resume.mockImplementation(async () => { api.get.mockResolvedValue(active); return active })
    renderConnections()
    await showDetails()

    fireEvent.click(screen.getByRole('button', { name: 'organizationCas.copyCallback' }))
    await waitFor(() => expect(copy).toHaveBeenCalledExactlyOnceWith(connection.casCallbackUrl))
    expect(screen.queryByRole('button', { name: 'organizationConnections.writeSecret' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.test' }))
    await waitFor(() => expect(api.test).toHaveBeenCalledExactlyOnceWith('org-a', connection.id, revision.id))

    await confirmAction('organizationConnections.action.activate')
    expect(await screen.findByText('organizationConnections.feedback.activate')).toBeTruthy()
    expect(api.activate).toHaveBeenCalledExactlyOnceWith('org-a', connection.id, revision.id)
    await confirmAction('organizationConnections.action.suspend')
    expect(await screen.findByText('organizationConnections.feedback.suspend')).toBeTruthy()
    expect(api.changeStatus).toHaveBeenCalledExactlyOnceWith('org-a', connection.id, 'suspend')
    expect(screen.queryByRole('button', { name: 'organizationCasRegistration.add' })).toBeNull()
    await confirmAction('organizationConnections.action.resume')
    expect(await screen.findByText('organizationConnections.feedback.resume')).toBeTruthy()
    expect(api.resume).toHaveBeenCalledExactlyOnceWith('org-a', connection.id, revision.id)
  })

  it.each([true, false])('registers the exact subject with an existing membership (%s) or new name and can revoke it', async (existing) => {
    const subject = 'MiXeD  Case+123'
    api.get.mockResolvedValue(active)
    registrations.candidates.mockResolvedValue({ items: [{ membershipId: 'pending-a', displayName: 'Pending employee' }], total: 1 })
    registrations.register.mockImplementation(async () => {
      registrations.list.mockResolvedValue({ items: [{ id: 'registration-a', subject, displayName: 'Pending employee', status: 'PENDING' }], total: 1 })
    })
    renderConnections()
    await showDetails()
    fireEvent.click(screen.getByRole('button', { name: 'organizationCasRegistration.add' }))
    const dialog = within(screen.getByRole('dialog'))
    const input = dialog.getByLabelText('organizationCasRegistration.subject')
    const confirm = dialog.getByRole('button', { name: 'organizationLdapRegistration.confirm' })
    if (existing) {
      await waitFor(() => expect(dialog.queryByRole('status')).toBeNull())
      fireEvent.keyDown(dialog.getByRole('combobox', { name: 'organizationLdapRegistration.member' }), { key: 'ArrowDown' })
      fireEvent.click(await screen.findByRole('option', { name: 'Pending employee' }))
      expect(dialog.queryByLabelText('organizationCasRegistration.displayName')).toBeNull()
    } else {
      fireEvent.change(dialog.getByLabelText('organizationCasRegistration.displayName'), { target: { value: 'New employee' } })
    }
    for (const invalidSubject of [' leading-space', 'two\nlines', 'A'.repeat(1025)]) {
      fireEvent.change(input, { target: { value: invalidSubject } })
      fireEvent.click(confirm)
      expect(dialog.getByRole('alert').textContent).toBe('organizationCasRegistration.subjectError')
    }
    expect(registrations.register).not.toHaveBeenCalled()
    fireEvent.change(input, { target: { value: subject } })
    fireEvent.click(confirm)
    await waitFor(() => expect(registrations.register).toHaveBeenCalledExactlyOnceWith('org-a', connection.id, {
      expectedRevisionId: revision.id, subject, ...(existing ? { membershipId: 'pending-a' } : { displayName: 'New employee' }),
    }))
    expect((await screen.findByText(/MiXeD\s+Case\+123/)).textContent).toBe(subject)
    await confirmAction('organizationLdapRegistration.revoke')
    await waitFor(() => expect(registrations.revoke).toHaveBeenCalledExactlyOnceWith('org-a', connection.id, 'registration-a'))
  })

  it.each([true, false])('keeps bindings visible with CAS disabled and restricts revoke to managers (%s)', async (canManage) => {
    api.management.mockResolvedValue({ enabled: false, casEnabled: false })
    bindings.list.mockResolvedValue({ items: [{ id: 'binding-a', displayName: 'CAS Employee', status: 'ACTIVE' }], total: 1 })
    renderConnections(canManage)
    fireEvent.click(await screen.findByRole('button', { name: 'organizationCasBinding.title' }))
    expect(await screen.findByText('CAS Employee')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizationConnections.wizardCas' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationConnections.details' })).toBeNull()
    if (canManage) {
      await confirmAction('organizationLdapBinding.revoke')
      await waitFor(() => expect(bindings.revoke).toHaveBeenCalledExactlyOnceWith('org-a', connection.id, 'binding-a'))
    } else {
      expect(screen.queryByRole('button', { name: 'organizationLdapBinding.revoke' })).toBeNull()
    }
  })
})