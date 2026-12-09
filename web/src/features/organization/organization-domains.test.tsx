// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createMemoryHistory, createRootRoute, createRoute, createRouter, RouterProvider } from '@tanstack/react-router'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, organizationApi, type OrganizationOnboardingOverviewResponse } from '@/api/client'
import { organizationDomainApi, type DomainChallenge, type DomainClaim } from '@/api/organization-domains'
import type { OrganizationDetailSearch } from '@/app/router'
import en from '@/i18n/locales/en.json'
import { OrganizationMembersPage } from '@/pages/dashboard/organizations'
import * as clipboard from '@/shared/lib/clipboard'

vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: { userId: 'viewer' } }) }))

const copy = en.organizationDomains
const path = '/dashboard/organizations/$organizationId' as const
const domainView = { section: 'identity', view: 'domains' } as const
const pending: DomainClaim = { id: 'claim-1', domain: 'xn--bcher-kva.example', version: 1, status: 'PENDING', discoveryEnabled: false, emailDiscoveryEligible: true, challengeExpiresAt: '2099-01-01T00:00:00Z' }
const verified: DomainClaim = { ...pending, version: 2, status: 'VERIFIED', verifiedAt: '2026-01-01T00:00:00Z', challengeExpiresAt: undefined }
const challenge: DomainChallenge = { claim: pending, recordName: `_skillhub-verification.${pending.domain}`, recordValue: 'synthetic-test-txt' }
const login: NonNullable<OrganizationOnboardingOverviewResponse['login']> = {
  unavailable: false, available: true, canManage: true,
  connections: [{ id: 'public', displayName: 'Employee sign-in', status: 'ACTIVE', protocol: 'OIDC', publiclyAvailable: true, activeRevisionTested: true, activeProbeStatus: 'SUCCEEDED' },
    { id: 'private', displayName: 'Staged connection', status: 'DRAFT', protocol: 'LDAP', publiclyAvailable: false, activeRevisionTested: false, activeProbeStatus: 'UNTESTED' }],
}
let client: QueryClient
let claims: DomainClaim[]
let mayManage: boolean
let publicLogin: typeof login

async function setup(overviewFirst = false) {
  const i18n = createInstance()
  await i18n.init({ lng: 'en', fallbackLng: false, resources: { en: { translation: en } } })
  const root = createRootRoute()
  const detail = createRoute({ getParentRoute: () => root, path, validateSearch: (search: OrganizationDetailSearch) => search,
    beforeLoad: () => ({ user: { userId: 'viewer' } }), component: OrganizationMembersPage })
  const employee = createRoute({ getParentRoute: () => root, path: '/login' })
  const history = createMemoryHistory({ initialEntries: [`/hub/dashboard/organizations/acme${overviewFirst ? '' : '?section=identity&view=domains'}`] })
  const router = createRouter({ history, basepath: '/hub', routeTree: root.addChildren([detail, employee]) })
  render(<I18nextProvider i18n={i18n}><QueryClientProvider client={client}><RouterProvider router={router} /></QueryClientProvider></I18nextProvider>)
  return router
}

beforeEach(() => {
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  claims = []
  mayManage = true
  publicLogin = login
  vi.spyOn(organizationApi, 'get').mockImplementation(async (id) => ({ id, displayName: `Organization ${id}`, permissions: { canManageDomains: mayManage, canViewLoginConnections: true } }))
  vi.spyOn(organizationApi, 'onboardingOverview').mockImplementation(async () => ({ login: publicLogin, domains: { unavailable: false, enabledCount: claims.filter((claim) => claim.discoveryEnabled).length } }))
  vi.spyOn(organizationDomainApi, 'list').mockImplementation(async () => [...claims])
})
afterEach(() => { cleanup(); client.clear(); vi.restoreAllMocks() })

function row(domain = pending.domain) { return within(screen.getByRole('heading', { name: domain }).closest('li')!) }
const field = () => screen.getByRole('textbox', { name: copy.domain }) as HTMLInputElement
const open = async (name: string) => fireEvent.click(await screen.findByRole('button', { name }))
const confirm = (name: string) => fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name }))

describe('organization domain management', () => {
  it('hides previously cached domain rows when the server denies access', async () => {
    client.setQueryData(['organizations', 'viewer', 'detail', 'acme', 'domains'], [verified])
    vi.mocked(organizationDomainApi.list).mockRejectedValue(new ApiError('Access denied', 403))
    await setup()
    expect(await screen.findByRole('alert')).toHaveProperty('textContent', en.organizations.noSectionAccess)
    expect(screen.queryByRole('heading', { name: verified.domain })).toBeNull()
    expect(screen.queryByRole('button', { name: copy.add })).toBeNull()
  })

  it.each(['corp', 'xn--ab-0ea.example'])('explains why the verified domain %s cannot enable discovery', async (domain) => {
    claims = [{ ...verified, domain, emailDiscoveryEligible: false }]
    await setup()
    await screen.findByRole('heading', { name: domain })
    expect(row(domain).getByText(copy.status.VERIFIED)).toBeTruthy()
    expect(row(domain).getByText(copy.discoveryUnavailable)).toBeTruthy()
    expect(row(domain).queryByRole('button', { name: copy.enable })).toBeNull()
    expect(row(domain).getByRole('button', { name: copy.disable })).toBeTruthy()
  })

  it.each([
    { domain: 'corp', emailDiscoveryEligible: false, reason: copy.proofUnavailable },
    { domain: Array(4).fill('a'.repeat(58)).join('.'), emailDiscoveryEligible: true, reason: copy.tooLongForProof },
  ])('explains unavailable DNS challenges for $domain during and after a claim', async ({ domain, emailDiscoveryEligible, reason }) => {
    const historical = { ...pending, domain, emailDiscoveryEligible, challengeExpiresAt: undefined }
    claims = [historical]
    vi.spyOn(organizationDomainApi, 'disable').mockResolvedValue({ ...historical, status: 'DISABLED', version: 2 })
    await setup()
    await screen.findByRole('heading', { name: domain })
    expect(row(domain).getByText(reason)).toBeTruthy()
    expect(row(domain).queryByText(copy.expired)).toBeNull()
    expect(row(domain).queryByRole('button', { name: copy.reissue })).toBeNull()
    await open(copy.disable)
    confirm(copy.disable)
    await screen.findByText(copy.status.DISABLED)
    expect(row(domain).getByText(reason)).toBeTruthy()
    expect(row(domain).queryByRole('button', { name: copy.reclaim })).toBeNull()
  })

  it('requires an explicit eligibility flag from the server before offering to publish', async () => {
    const oldResponse = { ...verified }
    Reflect.deleteProperty(oldResponse, 'emailDiscoveryEligible')
    claims = [oldResponse]
    await setup()
    await screen.findByRole('heading', { name: verified.domain })
    expect(row().queryByRole('button', { name: copy.enable })).toBeNull()
    expect(row().getByRole('button', { name: copy.disable })).toBeTruthy()
  })

  it('can turn off discovery and release an ineligible historical claim', async () => {
    const legacy = { ...verified, domain: 'corp', emailDiscoveryEligible: false, discoveryEnabled: true }
    claims = [legacy]
    const discovery = vi.spyOn(organizationDomainApi, 'discovery').mockResolvedValue({ ...legacy, discoveryEnabled: false, version: 3 })
    const disable = vi.spyOn(organizationDomainApi, 'disable').mockResolvedValue({ ...legacy, status: 'DISABLED', discoveryEnabled: false, version: 4 })
    await setup()
    await screen.findByRole('heading', { name: legacy.domain })
    expect(row(legacy.domain).queryByRole('link', { name: new RegExp(copy.tryDiscovery) })).toBeNull()
    await open(copy.turnOff)
    confirm(copy.turnOff)
    await screen.findByText(copy.off)
    expect(discovery).toHaveBeenCalledWith('acme', legacy.id, false)
    expect(row(legacy.domain).getByText(copy.status.VERIFIED)).toBeTruthy()
    expect(row(legacy.domain).queryByRole('button', { name: copy.enable })).toBeNull()
    await open(copy.disable)
    confirm(copy.disable)
    await screen.findByText(copy.status.DISABLED)
    expect(disable).toHaveBeenCalledWith('acme', legacy.id)
  })

  it('requires a successful visibility preview before enabling discovery', async () => {
    claims = [verified]
    vi.mocked(organizationApi.onboardingOverview).mockRejectedValueOnce(new ApiError('Unavailable', 503))
    const discovery = vi.spyOn(organizationDomainApi, 'discovery')
    await setup()
    await open(copy.enable)
    const dialog = within(screen.getByRole('dialog'))
    expect(await dialog.findByText(copy.methodsFailed)).toBeTruthy()
    expect(dialog.getByRole('button', { name: copy.enable })).toHaveProperty('disabled', true)
    fireEvent.click(dialog.getByRole('button', { name: en.organizations.retry }))
    await dialog.findByText('Employee sign-in · OIDC')
    expect(dialog.getByRole('button', { name: copy.enable })).toHaveProperty('disabled', false)
    fireEvent.click(dialog.getByRole('button', { name: en.dialog.cancel }))
    expect(discovery).not.toHaveBeenCalled()
  })

  it('keeps a published row stable during refresh and waits for fresh public methods before confirmation', async () => {
    const published = { ...verified, domain: 'published.example', id: 'published', discoveryEnabled: true }
    claims = [published, verified]
    publicLogin = { ...login, connections: [] }
    await setup()
    await screen.findByText(copy.noMethods)
    let respond!: (value: OrganizationOnboardingOverviewResponse) => void
    vi.mocked(organizationApi.onboardingOverview).mockImplementationOnce(() => new Promise((resolve) => { respond = resolve }))
    fireEvent.click(row().getByRole('button', { name: copy.enable }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByRole('button', { name: copy.enable })).toHaveProperty('disabled', true)
    expect(dialog.getByText(en.organizations.loading)).toBeTruthy()
    expect(screen.getByText(copy.noMethods).closest('li')?.textContent).toContain(published.domain)
    expect(screen.getAllByText(en.organizations.loading)).toHaveLength(1)
    await act(async () => respond({ login }))
    expect(await dialog.findByText('Employee sign-in · OIDC')).toBeTruthy()
    expect(dialog.getByRole('button', { name: copy.enable })).toHaveProperty('disabled', false)
    expect(screen.queryByText(copy.noMethods)).toBeNull()
  })

  it.each(['field', 'submit', 'verify'] as const)('preserves %s focus and blocks duplicate submissions through a failed request', async (origin) => {
    claims = origin === 'verify' ? [pending] : []
    let reject!: (error: Error) => void
    const request = new Promise<never>((_resolve, onError) => { reject = onError })
    const api = vi.spyOn(organizationDomainApi, origin === 'verify' ? 'verify' : 'create').mockReturnValue(request)
    await setup()
    if (origin !== 'verify') {
      await open(copy.add)
      fireEvent.change(field(), { target: { value: pending.domain } })
    }
    const control = origin === 'field' ? field() : await screen.findByRole('button', { name: origin === 'verify' ? copy.verify : copy.add })
    control.focus()
    const submit = () => origin === 'field' ? fireEvent.submit(field().form!) : fireEvent.click(control)
    submit()
    await waitFor(() => expect(api).toHaveBeenCalledTimes(1))
    expect(control).toHaveProperty('disabled', false)
    if (origin === 'field') expect(field().readOnly).toBe(true)
    else expect(control.getAttribute('aria-disabled')).toBe('true')
    submit()
    await act(async () => reject(new ApiError('Try again', 503)))
    expect(await screen.findByRole('alert')).toHaveProperty('textContent', 'Try again')
    expect(document.activeElement).toBe(control)
    expect(api).toHaveBeenCalledTimes(1)
  })

  it('hides the entry and refuses a deep link without the action permission, even if a stale overview offers it', async () => {
    mayManage = false
    const router = await setup(true)
    await screen.findByText('Employee sign-in')
    expect(screen.queryByRole('link', { name: copy.manage })).toBeNull()
    await act(() => router.navigate({ to: path, params: { organizationId: 'acme' }, search: domainView }))
    expect(await screen.findByText(en.organizations.noSectionAccess)).toBeTruthy()
    expect(screen.queryByRole('button', { name: copy.add })).toBeNull()
    expect(organizationDomainApi.list).not.toHaveBeenCalled()
  })

  it('opens the domain row below login, retries a failed list and gives an empty organization one add action', async () => {
    vi.mocked(organizationDomainApi.list).mockRejectedValueOnce(new ApiError('unavailable', 503))
    await setup(true)
    const manage = await screen.findByRole('link', { name: copy.manage })
    const domainRow = manage.closest('li')!
    expect(domainRow.previousElementSibling?.textContent).toContain('Employee sign-in')
    expect(domainRow.textContent).toContain('Domains with email discovery enabled: 0')
    fireEvent.click(manage)
    expect(await screen.findByText(copy.listFailed)).toBeTruthy()
    expect(screen.queryByText(copy.empty)).toBeNull()
    await open(en.organizations.retry)
    await screen.findByText(copy.empty)
    expect(screen.getAllByRole('button', { name: copy.add })).toHaveLength(1)
  })

  it('retains invalid input, previews an A-label, issues a one-time value, and hands off selectable DNS records', async () => {
    const create = vi.spyOn(organizationDomainApi, 'create').mockImplementation(async () => { claims = [pending]; return challenge })
    const clipboardWrite = vi.spyOn(clipboard, 'copyToClipboard').mockResolvedValue(undefined)
    const router = await setup()
    await open(copy.add)
    fireEvent.change(field(), { target: { value: 'employee@bücher.example' } })
    fireEvent.submit(field().form!)
    expect(await screen.findByText(copy.invalid)).toBeTruthy()
    expect(field().value).toBe('employee@bücher.example')
    expect(create).not.toHaveBeenCalled()
    fireEvent.change(field(), { target: { value: Array(4).fill('a'.repeat(58)).join('.') } })
    fireEvent.submit(field().form!)
    expect(await screen.findByText(copy.tooLongForProof)).toBeTruthy()
    expect(create).not.toHaveBeenCalled()
    fireEvent.change(field(), { target: { value: ' BÜCHER.Example. ' } })
    expect(screen.getByText(`Domain to add: ${pending.domain}`)).toBeTruthy()
    fireEvent.submit(field().form!)
    await screen.findByText(challenge.recordValue!)
    expect(create).toHaveBeenCalledWith('acme', pending.domain)
    expect(row().getByText(challenge.recordName!)).toBeTruthy()
    expect(row().getByRole('button', { name: copy.later, description: copy.oneTimeProof })).toBeTruthy()
    expect(row().getByText('TXT')).toBeTruthy()
    expect(row().getByText(copy.expires, { exact: false }).querySelector('time')?.dateTime).toBe(pending.challengeExpiresAt)
    await open(copy.copyName)
    await screen.findByText('Record name copied to clipboard.')
    expect(clipboardWrite).toHaveBeenLastCalledWith(challenge.recordName)
    clipboardWrite.mockRejectedValueOnce(new Error('clipboard unavailable'))
    await open(copy.copyValue)
    await screen.findByText('Record value could not be copied.', { exact: false })
    expect(row().getByText(challenge.recordValue!)).toBeTruthy()
    await open(copy.copyDns)
    await screen.findByText('DNS configuration copied to clipboard.')
    expect(clipboardWrite).toHaveBeenLastCalledWith(`${challenge.recordName}. IN TXT "${challenge.recordValue}" ; ${copy.expires} ${pending.challengeExpiresAt}`)
    expect(router.state.location.href).not.toContain(challenge.recordValue)
    expect(JSON.stringify(client.getQueryCache().getAll().map((q) => q.state.data))).not.toContain(challenge.recordValue)
    expect(JSON.stringify(client.getMutationCache().getAll().map((m) => m.state))).not.toContain(challenge.recordValue)
    await open(copy.later)
    expect(screen.queryByText(challenge.recordValue!)).toBeNull()
    expect(row().getByRole('button', { name: copy.verify })).toBeTruthy()
    fireEvent.click(screen.getByRole('link', { name: en.organizations.overview }))
    fireEvent.click(await screen.findByRole('link', { name: copy.manage }))
    await screen.findByRole('button', { name: copy.verify })
    expect(screen.queryByText(challenge.recordValue!)).toBeNull()
    expect(create).toHaveBeenCalledTimes(1)
  })

  it('focuses the existing claim for a duplicate and does not regenerate or reset verified ownership', async () => {
    claims = [verified]
    vi.spyOn(organizationDomainApi, 'create').mockResolvedValue({ claim: verified })
    const reissue = vi.spyOn(organizationDomainApi, 'reissue')
    await setup()
    await open(copy.add)
    fireEvent.change(field(), { target: { value: 'BÜCHER.example.' } })
    fireEvent.submit(field().form!)
    await screen.findByText(/already in this list/)
    expect(document.activeElement).toBe(row().getByRole('heading'))
    expect(row().getByText(copy.status.VERIFIED)).toBeTruthy()
    expect(row().queryByRole('button', { name: copy.verify })).toBeNull()
    expect(reissue).not.toHaveBeenCalled()
  })

  it('can check an existing challenge after returning, keeps failures retryable and enables discovery only after verification', async () => {
    claims = [pending]
    const verify = vi.spyOn(organizationDomainApi, 'verify').mockRejectedValueOnce(new ApiError('No matching TXT record', 422))
      .mockRejectedValueOnce(new ApiError('DNS temporarily unavailable', 503)).mockImplementationOnce(async () => { claims = [verified]; return verified })
    const discovery = vi.spyOn(organizationDomainApi, 'discovery').mockImplementation(async (_org, _id, enabled) => {
      claims = [{ ...verified, discoveryEnabled: enabled, version: 3 }]; return claims[0]
    })
    await setup()
    await open(copy.verify)
    expect(await screen.findByText('No matching TXT record')).toBeTruthy()
    expect(row().getByText(copy.status.PENDING)).toBeTruthy()
    expect(row().queryByRole('button', { name: copy.enable })).toBeNull()
    await open(copy.verify)
    expect(await screen.findByText('DNS temporarily unavailable')).toBeTruthy()
    await open(copy.verify)
    await screen.findByText(copy.status.VERIFIED)
    expect(verify).toHaveBeenCalledTimes(3)
    expect(row().getByText(copy.off)).toBeTruthy()
    await open(copy.enable)
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText(/Anyone who knows/).textContent).toContain(`Anyone who knows ${pending.domain} will be able to find Organization acme`)
    expect(await dialog.findByText('Employee sign-in · OIDC')).toBeTruthy()
    expect(dialog.queryByText(/Staged connection/)).toBeNull()
    expect(discovery).not.toHaveBeenCalled()
    confirm(copy.enable)
    const trial = await screen.findByRole('link', { name: new RegExp(copy.tryDiscovery) })
    expect(trial.getAttribute('href')).toBe('/hub/login?reason=enterpriseDiscovery')
    expect(trial.getAttribute('target')).toBe('_blank')
    expect(discovery).toHaveBeenCalledWith('acme', pending.id, true)
    fireEvent.click(screen.getByRole('link', { name: en.organizations.overview }))
    expect(await screen.findByText('Domains with email discovery enabled: 1')).toBeTruthy()
  })

  it('requires explicit reissue for legacy or expired challenges and keeps the old version on cancel', async () => {
    const legacy = { ...pending, challengeExpiresAt: undefined, version: 6 }
    const expired = { ...pending, id: 'expired', domain: 'branch.example', challengeExpiresAt: '2000-01-01T00:00:00Z' }
    claims = [legacy, expired]
    const reissue = vi.spyOn(organizationDomainApi, 'reissue').mockResolvedValue({ ...challenge, claim: { ...pending, version: 7 } })
    await setup()
    await screen.findByRole('heading', { name: pending.domain })
    expect(screen.queryByRole('button', { name: copy.verify })).toBeNull()
    const trigger = row().getByRole('button', { name: copy.reissue })
    fireEvent.click(trigger)
    expect(await screen.findByText(/old verification value.*will stop working/)).toBeTruthy()
    fireEvent.keyDown(document.activeElement!, { key: 'Escape' })
    await waitFor(() => expect(document.activeElement).toBe(trigger))
    expect(reissue).not.toHaveBeenCalled()
    fireEvent.click(trigger)
    confirm(copy.reissue)
    await screen.findByText(challenge.recordValue!)
    expect(reissue).toHaveBeenCalledWith('acme', pending.id, 6)
    expect(row().getByRole('button', { name: copy.verify })).toBeTruthy()
    expect(row(expired.domain).queryByRole('button', { name: copy.verify })).toBeNull()
  })

  it('allows enabling with no public methods, preserves ownership on turn-off, and confirms release separately', async () => {
    claims = [verified]
    publicLogin = { ...login, connections: [] }
    const discovery = vi.spyOn(organizationDomainApi, 'discovery').mockImplementation(async (_org, _id, enabled) => {
      claims = [{ ...claims[0], discoveryEnabled: enabled, version: claims[0].version + 1 }]; return claims[0]
    })
    const disable = vi.spyOn(organizationDomainApi, 'disable').mockRejectedValueOnce(new ApiError('Write failed', 503)).mockImplementation(async () => {
      claims = [{ ...verified, status: 'DISABLED', discoveryEnabled: false, version: 6 }]; return claims[0]
    })
    const create = vi.spyOn(organizationDomainApi, 'create').mockResolvedValue({ ...challenge, claim: { ...pending, version: 7 } })
    await setup()
    await open(copy.enable)
    await within(screen.getByRole('dialog')).findByText(copy.noMethods)
    confirm(copy.enable)
    await screen.findByRole('button', { name: copy.turnOff })
    expect((await row().findByRole('link', { name: en.organizationConnections.title })).getAttribute('href')).toContain('view=login')
    expect(row().getByText(copy.noMethods)).toBeTruthy()
    await open(copy.turnOff)
    expect(await screen.findByText(/keep verified ownership/)).toBeTruthy()
    confirm(copy.turnOff)
    await screen.findByRole('button', { name: copy.enable })
    expect(row().getByText(copy.status.VERIFIED)).toBeTruthy()
    expect(row().queryByRole('link', { name: new RegExp(copy.tryDiscovery) })).toBeNull()
    expect(discovery).toHaveBeenLastCalledWith('acme', pending.id, false)
    const trigger = row().getByRole('button', { name: copy.disable })
    fireEvent.click(trigger)
    const dialog = within(screen.getByRole('dialog'))
    expect(dialog.getByText(/releases its ownership/).textContent).toContain(pending.domain)
    expect(document.activeElement).toBe(dialog.getByRole('button', { name: en.dialog.cancel }))
    const cancel = dialog.getByRole('button', { name: en.dialog.cancel })
    const close = dialog.getByRole('button', { name: 'Close' })
    fireEvent.keyDown(cancel, { key: 'Tab', shiftKey: true })
    expect(document.activeElement).toBe(close)
    fireEvent.keyDown(close, { key: 'Tab' })
    expect(document.activeElement).toBe(cancel)
    fireEvent.keyDown(document.activeElement!, { key: 'Escape' })
    await waitFor(() => expect(document.activeElement).toBe(trigger))
    expect(disable).not.toHaveBeenCalled()
    fireEvent.click(trigger)
    confirm(copy.disable)
    expect(await within(screen.getByRole('dialog')).findByRole('alert')).toHaveProperty('textContent', 'Write failed')
    confirm(copy.disable)
    await screen.findByRole('button', { name: copy.reclaim })
    expect(row().getByText(copy.status.DISABLED)).toBeTruthy()
    await open(copy.reclaim)
    expect(await screen.findByText(challenge.recordValue!)).toBeTruthy()
    expect(row().getByText(copy.status.PENDING)).toBeTruthy()
    expect(create).toHaveBeenCalledWith('acme', pending.domain)
  })

  it('discards a late challenge from a different organization while a new organization is open', async () => {
    let finish!: (result: DomainChallenge) => void
    const create = vi.spyOn(organizationDomainApi, 'create').mockImplementation(() => new Promise((resolve) => { finish = resolve }))
    const router = await setup()
    await open(copy.add)
    fireEvent.change(field(), { target: { value: pending.domain } })
    fireEvent.submit(field().form!)
    await waitFor(() => expect(create).toHaveBeenCalledTimes(1))
    await act(() => router.navigate({ to: path, params: { organizationId: 'other' }, search: domainView }))
    await screen.findByRole('heading', { name: 'Organization other' })
    await act(async () => finish(challenge))
    await screen.findByText(copy.empty)
    expect(screen.queryByText(challenge.recordValue!)).toBeNull()
    expect(screen.queryByRole('heading', { name: pending.domain })).toBeNull()
    expect(JSON.stringify(client.getQueryData(['organizations', 'viewer', 'detail', 'other', 'domains']))).toBe('[]')
  })
})
