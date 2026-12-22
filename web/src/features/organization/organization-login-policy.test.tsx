// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  organizationLoginPolicyApi,
  organizationSetupLinkApi,
  type OrganizationLoginPolicyResponse,
  type OrganizationSetupLinkResponse,
} from '@/api/client'
import en from '@/i18n/locales/en.json'
import { OrganizationLoginPolicyCard } from './organization-login-policy'
import { OrganizationSetupLinksPanel } from './organization-setup-links'

const i18n = createInstance()
void i18n.init({ lng: 'en', resources: { en: { translation: en } }, interpolation: { escapeValue: false } })

function renderWithClient(node: React.ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <I18nextProvider i18n={i18n}>
      <QueryClientProvider client={client}>{node}</QueryClientProvider>
    </I18nextProvider>,
  )
}

const policy: OrganizationLoginPolicyResponse = {
  organizationId: 'org-1',
  state: 'OPTIONAL',
  required: false,
  eligible: true,
  canManage: true,
  enterpriseSessionVerified: true,
  version: 0,
  activeMemberCount: 8,
  unboundMemberCount: 3,
  connections: [{ id: 'conn-1', displayName: 'Acme SSO', protocol: 'OIDC', status: 'ACTIVE' }],
}

const link: OrganizationSetupLinkResponse = {
  id: 'link-1',
  organizationId: 'org-1',
  scopes: ['DOMAINS', 'LOGIN'],
  expiresAt: '2026-12-28T12:00:00Z',
  status: 'ACTIVE',
  token: 'one-time-token',
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('OrganizationLoginPolicyCard', () => {
  it('opens impact preview and sends versioned enable request', async () => {
    vi.spyOn(organizationLoginPolicyApi, 'get').mockResolvedValue(policy)
    const update = vi.spyOn(organizationLoginPolicyApi, 'update').mockResolvedValue({
      ...policy,
      state: 'REQUIRED',
      required: true,
      version: 1,
    })
    renderWithClient(
      <OrganizationLoginPolicyCard viewerId="viewer" organizationId="org-1" organizationSlug="acme" />,
    )

    fireEvent.click(await screen.findByRole('button', { name: en.organizationLoginPolicy.enable }))
    const dialog = screen.getByRole('dialog')
    fireEvent.click(within(dialog).getByRole('button', { name: en.organizationLoginPolicy.enable }))

    await waitFor(() => expect(update).toHaveBeenCalledWith('org-1', { enabled: true, expectedVersion: 0 }))
  })
})

describe('OrganizationSetupLinksPanel', () => {
  it('reissues a redeemed link and shows the new one-time URL', async () => {
    const redeemed = { ...link, redeemedAt: '2026-12-22T10:00:00Z', token: undefined }
    vi.spyOn(organizationSetupLinkApi, 'list').mockResolvedValue([redeemed])
    const reissue = vi.spyOn(organizationSetupLinkApi, 'reissue').mockResolvedValue({
      ...link, id: 'link-2', token: 'reissued-token', recipientLabel: 'IT admin',
    })
    renderWithClient(<OrganizationSetupLinksPanel organizationId="org-1" canManage />)

    expect(await screen.findByText(en.organizationSetupLinks.status.USED)).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: en.organizationSetupLinks.reissue }))
    const confirm = screen.getByRole('dialog')
    fireEvent.click(within(confirm).getByRole('button', { name: en.organizationSetupLinks.reissue }))

    await waitFor(() => expect(reissue).toHaveBeenCalledWith('org-1', 'link-1'))
    expect(await screen.findByText(en.organizationSetupLinks.generatedTitle)).toBeTruthy()
    expect(screen.getByText(/enterprise-setup\?token=reissued-token/)).toBeTruthy()
  })

  it('creates a setup link and shows the one-time URL', async () => {
    vi.spyOn(organizationSetupLinkApi, 'list').mockResolvedValue([])
    const create = vi.spyOn(organizationSetupLinkApi, 'create').mockResolvedValue(link)
    renderWithClient(<OrganizationSetupLinksPanel organizationId="org-1" canManage />)

    fireEvent.click(await screen.findByRole('button', { name: en.organizationSetupLinks.create }))
    const dialog = screen.getByRole('dialog')
    fireEvent.click(within(dialog).getByRole('button', { name: en.organizationSetupLinks.generate }))

    await waitFor(() => expect(create).toHaveBeenCalledWith('org-1', expect.objectContaining({
      scopes: ['DOMAINS', 'LOGIN'],
      expiresInDays: 7,
    })))
    expect(await within(dialog).findByText(en.organizationSetupLinks.generatedTitle)).toBeTruthy()
    expect(within(dialog).getByText(/enterprise-setup\?token=one-time-token/)).toBeTruthy()
  })
})
