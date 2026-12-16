/** @vitest-environment jsdom */
import type { OrganizationDetailSearch } from '@/app/router'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { OrganizationLoginConnections } from './organization-login-connections'

const { connections, admin, registrations } = vi.hoisted(() => ({
  connections: { list: vi.fn(), management: vi.fn(), get: vi.fn(), activate: vi.fn() },
  admin: { metadataUrl: () => '/skillhub/sp.xml', create: vi.fn(), preview: vi.fn(), revise: vi.fn(), trial: vi.fn(), rotate: vi.fn(), revoke: vi.fn(), history: vi.fn(), rollback: vi.fn(), audit: vi.fn() },
  registrations: { list: vi.fn(), candidates: vi.fn(), register: vi.fn(), revoke: vi.fn() },
}))
vi.mock('@/api/client', () => ({ organizationConnectionApi: connections }))
vi.mock('@/api/organization-saml', () => ({ samlAdminApi: admin, samlRegistrationApi: registrations }))
vi.mock('react-i18next', async () => ({ ...await vi.importActual('react-i18next'),
  useTranslation: () => ({ i18n: { language: 'en' }, t: (key: string, vars?: Record<string, unknown>) => {
  if (vars?.revision) return `${key} ${vars.revision}`
  if (vars?.subject) return `${key} ${vars.subject}`
  return key
} }) }))

const issuer = 'https://idp.example.org'
const config = { issuer, ssoUrl: issuer + '/sso', idpCertificates: [{ fingerprint: 'old' }], spCertificate: { fingerprint: 'sp-old' } }
const live = { id: 'live', revision: 1, samlConfiguration: config }
const draft = { id: 'draft', revision: 2, samlConfiguration: config }
const connection = { id: 'saml-1', adapterKey: 'saml', displayName: 'Employee IdP', status: 'ACTIVE', protocol: 'SAML',
  activeRevisionId: live.id, activeRevision: live, latestRevision: draft, samlSpEntityId: 'https://app.example.org/sp', samlAcsUrl: 'https://app.example.org/skillhub/acs' }
let client: QueryClient
beforeEach(() => {
  vi.clearAllMocks()
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  connections.management.mockResolvedValue({ enabled: true, samlEnabled: true })
  connections.list.mockResolvedValue({ items: [connection], total: 1 })
  connections.get.mockResolvedValue(connection)
  registrations.list.mockResolvedValue({ items: [], total: 0 })
  registrations.candidates.mockResolvedValue({ items: [], total: 0 })
  admin.audit.mockResolvedValue({ items: [], total: 0, page: 0, size: 10 })
})
afterEach(() => { cleanup(); client.clear(); window.history.replaceState({}, '', '/') })
function mount(canManage = true, canWriteSecret = true, search: Pick<OrganizationDetailSearch, 'samlConnection' | 'samlPage' | 'samlTrial'> = {}) {
  render(<QueryClientProvider client={client}><OrganizationLoginConnections viewerId="admin" organizationId="org"
    canManage={canManage} canWriteSecret={canWriteSecret} {...search} /></QueryClientProvider>)
}
async function open() {
  fireEvent.click(await screen.findByRole('button', { name: 'organizationConnections.details' }))
  await screen.findByText('organizationSamlAdmin.employeeAccess')
}
async function confirm(name: string) {
  fireEvent.click(screen.getByRole('button', { name }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'dialog.confirm' }))
}

describe('SAML connection administration', () => {
  it('opens the selected connection on the validated return page and shows the trial outcome', async () => {
    mount(true, true, { samlConnection: connection.id, samlPage: 2, samlTrial: 'cancelled' })
    expect(await screen.findByText('organizationSamlAdmin.cancelled')).toBeTruthy()
    expect(connections.list).toHaveBeenCalledWith('org', 2, 20)
    expect(connections.get).toHaveBeenCalledWith('org', connection.id)
  })
  it('keeps the default page when the route discards an unscoped trial return', async () => {
    window.history.replaceState({}, '', '/?samlPage=999&samlTrial=failed')
    mount()
    await screen.findByText('Employee IdP')
    expect(connections.list).toHaveBeenCalledWith('org', 0, 20)
    expect(connections.get).not.toHaveBeenCalled()
  })
  it.each([[false, true], [true, false]])('protects private SAML configuration for manager=%s and enabled=%s', async (manager, enabled) => {
    connections.management.mockResolvedValue({ enabled: true, samlEnabled: enabled })
    mount(manager, false)
    await screen.findByText('Employee IdP')
    expect(screen.queryByRole('button', { name: 'organizationConnections.details' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationSamlAdmin.create' })).toBeNull()
    expect(connections.get).not.toHaveBeenCalled()
    expect(registrations.list).not.toHaveBeenCalled()
  })
  it('keeps audit events private when a connection manager has no audit permission', async () => {
    mount(); await open()
    expect(screen.queryByRole('button', { name: 'organizationSamlAdmin.auditShow' })).toBeNull()
    expect(admin.audit).not.toHaveBeenCalled()
  })
  it('loads compact connection audit diagnostics on demand without raw detail', async () => {
    admin.audit.mockResolvedValue({ items: [{ id: 7, action: 'SAML_TRIAL_COMPLETED', category: 'TRIAL', result: 'SUCCESS', revisionId: 'draft', requestId: 'req-7', timestamp: '2026-12-09T10:00:00Z', detailJson: '{"secret":"no"}' }], total: 1, page: 0, size: 10 })
    render(<QueryClientProvider client={client}><OrganizationLoginConnections viewerId="auditor" organizationId="org"
      canManage={false} canWriteSecret={false} canViewAudit /></QueryClientProvider>)
    await screen.findByRole('button', { name: 'organizationSamlAdmin.auditShow' })
    expect(screen.queryByRole('button', { name: 'organizationConnections.details' })).toBeNull()
    expect(connections.get).not.toHaveBeenCalled()
    expect(admin.audit).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: 'organizationSamlAdmin.auditShow' }))
    expect(await screen.findByText('SAML_TRIAL_COMPLETED')).toBeTruthy()
    expect(screen.getByText('organizationSamlAdmin.auditRevision draft')).toBeTruthy()
    expect(screen.getByText('organizationSamlAdmin.auditResult.SUCCESS · organizationSamlAdmin.auditCategory.TRIAL')).toBeTruthy()
    expect(screen.queryByText(/secret/)).toBeNull()
    expect(admin.audit).toHaveBeenCalledWith('org', 'saml-1', 0, 10, expect.any(AbortSignal))
  })
  it('creates a draft, opens the SP registration information, and keeps activation unavailable', async () => {
    connections.list.mockResolvedValueOnce({ items: [], total: 0 })
    admin.create.mockResolvedValue(connection)
    connections.get.mockResolvedValue({ ...connection, status: 'DRAFT', activeRevisionId: undefined, activeRevision: undefined,
      latestRevision: { id: 'skeleton', revision: 1, samlConfiguration: { spCertificate: { fingerprint: 'new-sp' } } } })
    mount()
    fireEvent.click(await screen.findByRole('button', { name: 'organizationSamlAdmin.create' }))
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.change(dialog.getByLabelText('organizationConnections.name'), { target: { value: 'Employee IdP' } })
    fireEvent.click(dialog.getByRole('button', { name: 'organizationConnections.saveDraft' }))
    expect(await screen.findByText(connection.samlAcsUrl)).toBeTruthy()
    expect(admin.create).toHaveBeenCalledWith('org', 'Employee IdP')
    expect(screen.getByText('organizationSamlAdmin.noActive')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
  })
  it('lets a secret administrator rotate keys without exposing registration or publishing controls', async () => {
    mount(false, true); await open()
    expect(screen.getByRole('button', { name: 'organizationSamlAdmin.rotate' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizationSamlAdmin.trial' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationSamlAdmin.preview' })).toBeNull()
    expect(registrations.list).not.toHaveBeenCalled()
  })
  it('binds approval to the previewed XML and exact selected certificates', async () => {
    admin.preview.mockResolvedValue({ ...config, idpCertificates: [{ fingerprint: 'new' }, { fingerprint: 'retired', revoked: true }] })
    mount(); await open()
    expect(screen.getByRole('link', { name: 'organizationSamlAdmin.download' }).getAttribute('href')).toBe('/skillhub/sp.xml')
    const input = screen.getByLabelText('organizationSamlAdmin.xml')
    const preview = screen.getByRole('button', { name: 'organizationSamlAdmin.preview' })
    fireEvent.change(input, { target: { value: '<metadata />' } }); fireEvent.click(preview)
    fireEvent.click(await screen.findByRole('checkbox', { name: /organizationSamlAdmin.addCert new/ }))
    expect(screen.getByRole<HTMLInputElement>('checkbox', { name: /organizationSamlAdmin.addCert retired/ }).disabled).toBe(true)
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'organizationConnections.saveDraft' }).disabled).toBe(true)
    fireEvent.change(input, { target: { value: '<updated />' } })
    expect(screen.queryByRole('button', { name: 'organizationConnections.saveDraft' })).toBeNull()
    fireEvent.click(preview)
    fireEvent.click(await screen.findByRole('checkbox', { name: /organizationSamlAdmin.addCert new/ }))
    fireEvent.click(screen.getByRole('checkbox', { name: /organizationSamlAdmin.retainCert old/ }))
    fireEvent.click(screen.getByRole('checkbox', { name: 'organizationSamlAdmin.stable' }))
    fireEvent.click(screen.getByRole('button', { name: 'organizationConnections.saveDraft' }))
    await waitFor(() => expect(admin.revise).toHaveBeenCalledWith('org', 'saml-1', {
      metadataXml: '<updated />', approvedFingerprints: ['new', 'old'], expectedRevisionId: 'draft', stableSubjectConfirmed: true,
    }))
    expect(connections.activate).not.toHaveBeenCalled()
  })
  it('keeps the previous revision active when a trial fails and launches a new real trial for the exact draft', async () => {
    connections.get.mockResolvedValue({ ...connection, lastTestedRevisionId: live.id, health: { status: 'FAILED', requestId: 'req-42' } })
    window.history.replaceState({}, '', '/dashboard/organizations/org?section=identity&view=login')
    admin.trial.mockRejectedValue(new Error('Unavailable'))
    mount(true, false); await open()
    expect(screen.getByText('organizationConnections.activeRevision 1')).toBeTruthy()
    expect(screen.getByText('organizationSamlAdmin.failed')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'organizationConnections.action.activate' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'organizationSamlAdmin.rotate' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'organizationSamlAdmin.trial' }))
    await waitFor(() => expect(admin.trial).toHaveBeenCalledWith('org', 'saml-1', 'draft', '/dashboard/organizations/org?section=identity&view=login&samlConnection=saml-1&samlPage=0'))
    expect(await screen.findByRole('alert')).toBeTruthy()
  })
  it('requires explicit activation after real trial and preserves the exact first-sign-in subject', async () => {
    connections.get.mockResolvedValue({ ...connection, lastTestedRevisionId: draft.id, health: { status: 'SUCCEEDED', maskedSubject: 'em…42' } })
    mount(); await open()
    expect(screen.getByText('organizationSamlAdmin.maskedSubject em…42')).toBeTruthy()
    expect(connections.activate).not.toHaveBeenCalled()
    await confirm('organizationConnections.action.activate')
    await waitFor(() => expect(connections.activate).toHaveBeenCalledWith('org', 'saml-1', 'draft'))
    await screen.findByText('organizationSamlAdmin.done.activate')
    fireEvent.click(screen.getByRole('button', { name: 'organizationSamlAdmin.registration.add' }))
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.change(dialog.getByLabelText('organizationSamlAdmin.registration.subject'), { target: { value: 'Dept  Emp+042' } })
    fireEvent.change(dialog.getByLabelText('organizationSamlAdmin.registration.displayName'), { target: { value: 'Employee' } })
    fireEvent.click(dialog.getByRole('button', { name: 'organizationLdapRegistration.confirm' }))
    await waitFor(() => expect(registrations.register).toHaveBeenCalledWith('org', 'saml-1', {
      expectedRevisionId: 'live', subject: 'Dept  Emp+042', displayName: 'Employee',
    }))
  })
  it('identifies the certificate before permanently revoking it', async () => {
    mount(false, true); await open()
    const review = screen.getByText('organizationSamlAdmin.reviewRevision 2')
    fireEvent.click(review)
    const details = review.closest('details')
    if (!details) throw new Error('Revision details missing')
    const cert = within(details).getByText('sp-old').closest('li')
    if (!cert) throw new Error('SP certificate missing')
    fireEvent.click(within(cert).getByRole('button', { name: 'organizationSamlAdmin.revoke' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText('sp-old')).toBeTruthy()
    expect(admin.revoke).not.toHaveBeenCalled()
    fireEvent.click(dialog.getByRole('button', { name: 'dialog.confirm' }))
    await waitFor(() => expect(admin.revoke).toHaveBeenCalledWith('org', 'saml-1', 'sp-old'))
  })
  it('stages keys and restores an older revision only as a new draft', async () => {
    admin.history.mockResolvedValue({ items: [live], total: 1 })
    mount(); await open()
    await confirm('organizationSamlAdmin.rotate')
    await screen.findByText('organizationSamlAdmin.done.rotate')
    expect(admin.rotate).toHaveBeenCalledWith('org', 'saml-1', 'draft')
    fireEvent.click(screen.getByRole('button', { name: 'organizationSamlAdmin.history' }))
    await screen.findByRole('button', { name: 'organizationSamlAdmin.rollback' })
    await confirm('organizationSamlAdmin.rollback')
    await waitFor(() => expect(admin.rollback).toHaveBeenCalledWith('org', 'saml-1', 'draft', 'live'))
    expect(connections.activate).not.toHaveBeenCalled()
  })
})
