// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { createInstance } from 'i18next'
import type { ReactNode } from 'react'
import { I18nextProvider } from 'react-i18next'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { organizationLdapDirectoryApi as api } from '@/api/client'
import en from '@/i18n/locales/en.json'
import { ApiError } from '@/shared/lib/api-error'
import { LdapBatchDialog, LdapEmployees } from './organization-ldap-batch'
import { LdapDirectorySource } from './organization-ldap-directory'
import { LdapEditor, LdapFromLogin, LdapSchedule, LdapSettings } from './organization-ldap-settings'

const scope = { organizationId: 'org', viewerId: 'viewer', organizationName: 'Cloud Research' }
const template = {
  key: 'staff', type: 'CUSTOM', authority: 'main', url: 'ldaps://directory.example.org', stableAttribute: 'personId',
  baseDn: 'ou=Staff,dc=example', loginAttributes: ['uid'], profileAttributes: ['cn', 'mail'],
  groupBaseDn: 'ou=Groups,dc=example', groupIdAttribute: 'groupId', memberAttributes: ['member'], loginConnectionId: 'login',
}
const source = {
  id: 'directory', version: 3, status: 'ACTIVE', verified: true, hasSecret: true, canAutoSuspend: true, loginConnectionId: 'login',
  config: { template: 'staff', name: 'Research', bindDn: 'cn=sync,dc=example', baseDn: template.baseDn, loginAttribute: 'uid', displayAttribute: 'cn' },
}
const index = { enabled: true, canManage: true, canRotate: false, canSuspendMembers: false, canRegister: true, templates: [template], minIntervalMinutes: 30 }
const preview = {
  id: 'r1', version: 3, status: 'READY', changes: [
    { id: 'a', action: 'ADD_USER', label: 'Alice', selectable: true },
    { id: 'g', action: 'ADD_GROUP', label: 'Engineering', groupId: 'team', selectable: true },
    { id: 'j', action: 'JOIN', label: 'Alice membership', detail: 'Engineering', groupId: 'team', requires: ['a', 'g'], selectable: true },
    { id: 'm', action: 'MISSING', label: 'Morgan', detail: 'MISSING', selectable: true },
    { id: 'c', action: 'CONFLICT', label: 'Casey', detail: 'WEAK_MATCH', selectable: false },
  ],
}
const t = en.ldapSync
const labels = en.organizationDirectoryReconciliation
const onMappings = vi.fn()
const i18n = createInstance()
let client: QueryClient
const future = () => new Date(Date.now() + 900_000).toISOString()
const button = (name: string | RegExp) => screen.getByRole<HTMLButtonElement>('button', { name })
const checkbox = (name: string) => screen.getByRole<HTMLInputElement>('checkbox', { name })

beforeAll(async () => {
  await i18n.init({ lng: 'en', fallbackLng: false, interpolation: { escapeValue: false }, resources: { en: { translation: en } } })
})
beforeEach(() => {
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  onMappings.mockClear()
})
afterEach(() => {
  cleanup()
  client.clear()
  vi.restoreAllMocks()
})

function show(children: ReactNode) {
  return render(children, { wrapper: ({ children }) => <QueryClientProvider client={client}>
    <I18nextProvider i18n={i18n}>{children}</I18nextProvider>
  </QueryClientProvider> })
}

const panel = (permissions = index) => <LdapDirectorySource scope={scope} index={permissions} source={source} targeted onMappings={onMappings} />

describe('LDAP directory setup', () => {
  it('keeps login-only connections separate and offers only explicitly paired directory profiles', async () => {
    const other = { ...template, loginConnectionId: 'other' }
    const list = vi.spyOn(api, 'list').mockResolvedValueOnce({ enabled: false, canManage: true, templates: [] })
      .mockResolvedValueOnce({ ...index, templates: [other] }).mockResolvedValue(index)
    show(<LdapFromLogin {...scope} connectionId="login" name="Staff" />)
    await waitFor(() => expect(client.isFetching()).toBe(0))
    expect(screen.queryByRole('button')).toBeNull()
    await client.invalidateQueries()
    expect(screen.queryByRole('button')).toBeNull()
    await client.invalidateQueries()
    fireEvent.click(await screen.findByRole('button', { name: t.configure }))
    expect(screen.getByLabelText<HTMLInputElement>(en.organizationConnections.name).value).toBe('Staff')
    expect(screen.getByLabelText<HTMLInputElement>(en.organizationLdapConnection.fields.bindDn).value).toBe('')
    expect(screen.queryByLabelText(t.readPassword)).toBeNull()
    expect(list).toHaveBeenCalledWith('org', expect.any(AbortSignal))
  })

  it.each([false, true])('creates an independent profile with direct group sync set to %s', async (groups) => {
    const create = vi.spyOn(api, 'create').mockResolvedValue(source)
    const saved = vi.fn()
    show(<LdapEditor scope={scope} templates={[template]} onSaved={saved} onCancel={vi.fn()} />)
    fireEvent.change(screen.getByLabelText(en.organizationConnections.name), { target: { value: 'Research' } })
    fireEvent.change(screen.getByLabelText(en.organizationLdapConnection.fields.bindDn), { target: { value: source.config.bindDn } })
    expect(checkbox(t.withGroups).checked).toBe(false)
    if (groups) fireEvent.click(checkbox(t.withGroups))
    expect(!!screen.queryByLabelText(t.groupBase)).toBe(groups)
    fireEvent.click(button(labels.save))
    await waitFor(() => expect(saved).toHaveBeenCalledWith('directory'))
    expect(create).toHaveBeenCalledExactlyOnceWith('org', { ...source.config, groupBaseDn: groups ? template.groupBaseDn : undefined,
      memberAttribute: groups ? 'member' : undefined })
  })

  it('separates password rotation from approval and shows safe lookup diagnostics for the current revision', async () => {
    const draft = { ...source, status: 'DRAFT', verified: false, diagnostic: 'LDAP_NOT_FOUND', traceId: 'trace-7', checks: { CONNECTION: 'PASSED', IDENTITY: 'FAILED' } }
    const update = vi.spyOn(api, 'update').mockResolvedValue({ ...draft, version: 4, sample: 'Alice' })
    const view = show(<LdapSettings {...{ scope, template, index }} source={draft} />)
    expect(screen.getByRole('alert').textContent).toContain(en.organizationLdapConnection.failure.LDAP_NOT_FOUND)
    expect(screen.getByRole('alert').textContent).toContain('trace-7')
    expect(screen.queryByLabelText(t.readPassword)).toBeNull()
    expect(screen.queryByRole('button', { name: en.organizationConnections.action.activate })).toBeNull()
    fireEvent.change(screen.getByRole('textbox'), { target: { value: ' alice ' } })
    fireEvent.click(button(t.checkNow))
    await waitFor(() => expect(update).toHaveBeenCalledExactlyOnceWith('org', 'directory', 3, { action: 'check', body: { loginName: 'alice' } }))
    view.rerender(<LdapSettings scope={scope} index={{ ...index, canManage: false, canRotate: true }} source={{ ...draft, version: 5 }} />)
    expect(screen.queryByText(/Alice/)).toBeNull()
    expect(screen.queryByText(source.config.bindDn)).toBeNull()
    expect(screen.queryByRole('button', { name: t.checkNow })).toBeNull()
    expect(screen.getByLabelText<HTMLInputElement>(t.readPassword).type).toBe('password')
  })

  it('checks an empty scope without a login and offers scope review instead of activation', async () => {
    const draft = { ...source, status: 'DRAFT', verified: false }
    const empty = { ...draft, version: 4, diagnostic: 'EMPTY_SCOPE', checks: { CONNECTION: 'PASSED', PEOPLE: 'PASSED', IDENTITY: 'UNVERIFIED' } }
    const update = vi.spyOn(api, 'update').mockResolvedValue(empty)
    const view = show(<LdapSettings {...{ scope, template, index }} source={draft} />)
    fireEvent.click(button(t.checkNow))
    await waitFor(() => expect(update).toHaveBeenCalledExactlyOnceWith('org', 'directory', 3, { action: 'check', body: { loginName: '' } }))
    view.rerender(<LdapSettings {...{ scope, template, index }} source={empty} />)
    expect(screen.getByText(t.noPeople)).toBeTruthy()
    expect(screen.getByText(t.check.UNVERIFIED)).toBeTruthy()
    expect(screen.queryByRole('button', { name: en.organizationConnections.action.activate })).toBeNull()
    await waitFor(() => expect(button(t.reviewScope).disabled).toBe(false))
    fireEvent.click(button(t.reviewScope))
    expect(screen.getByLabelText<HTMLInputElement>(t.peopleBase).value).toBe(template.baseDn)
  })

  it('requests an employee login when a blank check finds people and only offers resume after verification', async () => {
    const paused = { ...source, status: 'SUSPENDED', verified: false }
    const found = { ...paused, version: 4, diagnostic: 'LOGIN_REQUIRED', checks: { PEOPLE: 'PASSED', IDENTITY: 'UNVERIFIED' } }
    const verified = { ...paused, version: 5, verified: true, checks: { PEOPLE: 'PASSED', IDENTITY: 'PASSED' } }
    const update = vi.spyOn(api, 'update').mockResolvedValueOnce(found).mockResolvedValueOnce(verified)
    const view = show(<LdapSettings {...{ scope, template, index }} source={paused} />)
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '   ' } })
    fireEvent.click(button(t.checkNow))
    await waitFor(() => expect(update).toHaveBeenCalledExactlyOnceWith('org', 'directory', 3, { action: 'check', body: { loginName: '' } }))
    view.rerender(<LdapSettings {...{ scope, template, index }} source={found} />)
    expect(screen.getByRole('alert').textContent).toContain(t.reason.LOGIN_REQUIRED)
    expect(screen.queryByText(t.noPeople)).toBeNull()
    expect(screen.queryByRole('button', { name: en.organizationConnections.action.resume })).toBeNull()
    await waitFor(() => expect(button(t.checkNow).disabled).toBe(false))
    fireEvent.change(screen.getByRole('textbox'), { target: { value: ' alice ' } })
    fireEvent.click(button(t.checkNow))
    await waitFor(() => expect(update).toHaveBeenNthCalledWith(2, 'org', 'directory', 4, { action: 'check', body: { loginName: 'alice' } }))
    view.rerender(<LdapSettings {...{ scope, template, index }} source={verified} />)
    await waitFor(() => expect(button(en.organizationConnections.action.resume).disabled).toBe(false))
  })

  it('lets a directory manager explicitly turn off automatic suspension without changing the schedule', async () => {
    const scheduled = { ...source, intervalMinutes: 45, autoSuspend: true }
    const update = vi.spyOn(api, 'update').mockResolvedValue({ ...scheduled, version: 4, autoSuspend: false })
    show(<LdapSchedule {...{ scope, template, index }} source={scheduled} />)
    const automatic = checkbox(t.automatic)
    expect(automatic.checked).toBe(true)
    expect(screen.getByText(t.disableOnly)).toBeTruthy()
    expect(button(en.namespaceEntitlements.save).disabled).toBe(true)
    fireEvent.click(automatic)
    expect(automatic.checked).toBe(false)
    expect(automatic.disabled).toBe(true)
    expect(update).not.toHaveBeenCalled()
    fireEvent.click(button(en.namespaceEntitlements.save))
    await waitFor(() => expect(update).toHaveBeenCalledExactlyOnceWith('org', 'directory', 3,
      { action: 'schedule', body: { intervalMinutes: 45, autoSuspend: false } }))
  })

  it('requires the minimum interval, a verified signal, both permissions and explicit confirmation for auto suspension', async () => {
    const update = vi.spyOn(api, 'update').mockResolvedValue(source)
    const view = show(<LdapSchedule {...{ source, scope, index, template }} />)
    expect(checkbox(t.automatic).disabled).toBe(true)
    expect(screen.getByText(t.handoff)).toBeTruthy()
    const manager = { ...index, canSuspendMembers: true }
    view.rerender(<LdapSchedule source={{ ...source, canAutoSuspend: false }} scope={scope} index={manager} />)
    expect(checkbox(t.automatic).disabled).toBe(true)
    view.rerender(<LdapSchedule source={source} scope={scope} index={manager} />)
    fireEvent.click(checkbox(t.scheduled))
    const minutes = screen.getByRole<HTMLInputElement>('spinbutton')
    fireEvent.change(minutes, { target: { value: '29' } })
    expect(minutes.validity.rangeUnderflow).toBe(true)
    fireEvent.change(minutes, { target: { value: '35' } })
    fireEvent.click(checkbox(t.automatic))
    fireEvent.click(button(en.namespaceEntitlements.save))
    expect(update).not.toHaveBeenCalled()
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: en.dialog.confirm }))
    await waitFor(() => expect(update).toHaveBeenCalledExactlyOnceWith('org', 'directory', 3,
      { action: 'schedule', body: { intervalMinutes: 35, autoSuspend: true } }))
  })
})

describe('LDAP directory reconciliation', () => {
  it('keeps dependencies explicit, excludes conflicts and protected rows, and separates the applied result from next steps', async () => {
    const run = { ...preview, expiresAt: future() }
    const applied = { ...run, status: 'APPLIED', selected: ['j', 'a', 'g'] }
    vi.spyOn(api, 'runs').mockResolvedValueOnce([run]).mockResolvedValue([applied])
    const apply = vi.spyOn(api, 'apply').mockResolvedValue(applied)
    show(panel())
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Alice membership' }))
    expect(button(labels.reviewApply).disabled).toBe(true)
    expect(screen.getByRole('alert').textContent).toContain('Alice, Engineering')
    expect(checkbox('Morgan').disabled).toBe(true)
    expect(checkbox('Casey').disabled).toBe(true)
    expect(screen.getByText(t.handoff)).toBeTruthy()
    fireEvent.click(button('Select all eligible matches (3)'))
    fireEvent.click(button(labels.reviewApply))
    expect(apply).not.toHaveBeenCalled()
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: labels.apply }))
    expect(await screen.findByText('Applied to directory 3 · Still pending 2')).toBeTruthy()
    expect(apply).toHaveBeenCalledExactlyOnceWith('org', 'directory', 'r1', ['j', 'a', 'g'])
    expect(screen.getByText(t.independent)).toBeTruthy()
    expect(button(t.register)).toBeTruthy()
    fireEvent.click(button(en.organizationOnboardingOverview.viewMappings))
    expect(onMappings).toHaveBeenCalledOnce()
  })

  it('offers separate scope approval without applying removals', async () => {
    vi.spyOn(api, 'runs').mockResolvedValue([{ id: 'scope', status: 'SCOPE_CHANGED', version: 3, diagnostic: 'SCOPE_CHANGED',
      scopeSummary: 'Staff · 300/3 → 0/0', expiresAt: future() }])
    const update = vi.spyOn(api, 'update').mockResolvedValue(source)
    show(panel())
    fireEvent.click(await screen.findByRole('button', { name: t.approve }))
    const dialog = within(screen.getByRole('dialog'))
    expect(dialog.getByText(/300\/3 → 0\/0/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: labels.reviewApply })).toBeNull()
    fireEvent.click(dialog.getByRole('button', { name: t.approve }))
    await waitFor(() => expect(update).toHaveBeenCalledExactlyOnceWith('org', 'directory', 3, { action: 'approve-scope', body: { runId: 'scope' } }))
  })

  it('redacts raw errors, retries and distinguishes a successful empty read from a suspension', async () => {
    vi.spyOn(api, 'runs').mockRejectedValueOnce(new Error('private diagnostic')).mockResolvedValue([{ id: 'empty', status: 'NO_CHANGES', peopleCount: 0 }])
    show(panel())
    expect(screen.getByText(en.organizations.loading)).toBeTruthy()
    expect((await screen.findByRole('alert')).textContent).toContain(t.failed)
    expect(screen.queryByText('private diagnostic')).toBeNull()
    fireEvent.click(button(en.organizations.retry))
    expect(await screen.findByText(t.noPeople)).toBeTruthy()
    expect(screen.queryByRole('button', { name: labels.reviewApply })).toBeNull()
    fireEvent.click(button(t.reviewScope))
    expect(document.activeElement?.textContent).toContain('Research')
    const settings = screen.getByRole('tab', { name: en.organizationDirectoryWorkspace.sourceSettings })
    fireEvent.keyDown(settings, { key: 'ArrowRight' })
    expect(document.activeElement).toBe(screen.getByRole('tab', { name: t.runs }))
  })

  it('hides expired rows and prevents viewers from initiating writes', async () => {
    vi.spyOn(api, 'runs').mockResolvedValue([{ ...preview, expiresAt: '2020-01-01T00:00:00Z' }])
    show(panel({ ...index, canRegister: false, canManage: false }))
    expect(await screen.findByText(t.reason.STALE)).toBeTruthy()
    expect(screen.queryByText('Alice')).toBeNull()
    expect(screen.queryByRole('button', { name: t.preview })).toBeNull()
    expect(screen.queryByRole('tab', { name: en.organizationDirectoryEmployees.title })).toBeNull()
  })

  it('permits unlinking a versioned reference only after confirmation', async () => {
    vi.spyOn(api, 'employees').mockResolvedValueOnce([{ membershipId: 'a', managed: true, label: 'Alice', status: 'REGISTERED' },
      { membershipId: 'b', managed: false, label: 'Bea', status: 'LINKED', referenceVersion: 'ref-1' }]).mockResolvedValue([])
    const unlink = vi.spyOn(api, 'unlink').mockResolvedValue([])
    show(<LdapEmployees scope={scope} source={source} />)
    expect(await screen.findByText(t.person.REGISTERED)).toBeTruthy()
    expect(screen.getByText(t.referenced)).toBeTruthy()
    fireEvent.click(button(t.action.UNLINK))
    expect(unlink).not.toHaveBeenCalled()
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: en.dialog.confirm }))
    expect(await screen.findByText(t.unlinked)).toBeTruthy()
    expect(unlink).toHaveBeenCalledExactlyOnceWith('org', 'directory', 3, 'b', 'ref-1')
  })
})

describe('LDAP batch registration', () => {
  it('selects across pages, excludes later additions and submits only the reviewed batch ID', async () => {
    const people = Array.from({ length: 300 }, (_, id) => ({ membershipId: String(id), label: `Staff ${id}`, groups: ['Engineering'] }))
    const candidates = vi.spyOn(api, 'candidates').mockResolvedValueOnce(people).mockResolvedValue([...people, { membershipId: 'extra', label: 'Staff extra' }])
    const batch = { id: 'reviewed', expiresAt: future(), rows: people.map(({ membershipId, label }, id) => ({ membershipId, label,
      status: ['REGISTERED', 'NO_MATCH', 'AMBIGUOUS'][id] ?? 'READY' })) }
    const check = vi.spyOn(api, 'checkBatch').mockResolvedValue(batch)
    const confirm = vi.spyOn(api, 'confirmBatch').mockResolvedValue({ ...batch, applied: true })
    show(<LdapBatchDialog scope={scope} sources={[source]} />)
    fireEvent.click(button(t.register))
    fireEvent.click(await screen.findByRole('button', { name: 'Select page (20)' }))
    fireEvent.click(button(en.pagination.next))
    expect(checkbox('Staff 20').checked).toBe(false)
    fireEvent.click(button('Select all eligible matches (300)'))
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'Staff 299' } })
    expect(checkbox('Staff 299').checked).toBe(true)
    await client.invalidateQueries()
    await waitFor(() => expect(candidates).toHaveBeenCalledTimes(2))
    fireEvent.click(button(t.reset))
    await screen.findByRole('button', { name: 'Select all eligible matches (301)' })
    fireEvent.click(button('Check selection (300)'))
    expect(await screen.findByText('Eligible 297 · Already registered 1 · Skipped 1 · Conflicts 1')).toBeTruthy()
    expect(check).toHaveBeenCalledExactlyOnceWith('org', 'directory', people.map((p) => p.membershipId))
    expect(document.activeElement?.textContent).toBe(t.review)
    expect(screen.getByText(t.batch.NO_MATCH)).toBeTruthy()
    expect(screen.getByText(t.batch.AMBIGUOUS)).toBeTruthy()
    expect(confirm).not.toHaveBeenCalled()
    fireEvent.click(button('Register eligible employees (297)'))
    expect(await screen.findByText(t.afterBatch)).toBeTruthy()
    expect(confirm).toHaveBeenCalledExactlyOnceWith('org', 'directory', 'reviewed')
    expect(screen.queryByText(t.batch.READY)).toBeNull()
  })

  it('requires fresh review after a stale confirmation, and cancel restores focus', async () => {
    const employee = { membershipId: 'a', label: 'Alice' }
    vi.spyOn(api, 'candidates').mockResolvedValue([employee])
    vi.spyOn(api, 'checkBatch').mockResolvedValue({ id: 'old', expiresAt: future(), rows: [{ ...employee, status: 'READY' }] })
    const confirm = vi.spyOn(api, 'confirmBatch').mockRejectedValue(new ApiError('private diagnostic', 409))
    show(<LdapBatchDialog scope={scope} sources={[source]} />)
    const trigger = button(t.register)
    trigger.focus()
    fireEvent.click(trigger)
    fireEvent.click(await screen.findByRole('checkbox', { name: 'Alice' }))
    fireEvent.click(button('Check selection (1)'))
    fireEvent.click(await screen.findByRole('button', { name: 'Register eligible employees (1)' }))
    expect(await screen.findByText(t.batchExpired)).toBeTruthy()
    expect(button('Register eligible employees (1)').disabled).toBe(true)
    fireEvent.click(button(t.reselect))
    expect(button('Check selection (0)').disabled).toBe(true)
    fireEvent.click(button(en.dialog.cancel))
    await waitFor(() => expect(document.activeElement).toBe(trigger))
    expect(confirm).toHaveBeenCalledOnce()
  })
})
