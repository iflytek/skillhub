// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { enterpriseSetupApi, type EnterpriseSetupContextResponse } from '@/api/client'
import en from '@/i18n/locales/en.json'
import { EnterpriseSetupPage } from './enterprise-setup'

const searchState = { token: 'setup-token' }
vi.mock('@tanstack/react-router', () => ({ useSearch: () => searchState }))

const i18n = createInstance()
void i18n.init({ lng: 'en', resources: { en: { translation: en } }, interpolation: { escapeValue: false } })

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <I18nextProvider i18n={i18n}>
      <QueryClientProvider client={client}>
        <EnterpriseSetupPage />
      </QueryClientProvider>
    </I18nextProvider>,
  )
}

const context: EnterpriseSetupContextResponse = {
  organizationId: 'org-1',
  organizationSlug: 'acme',
  organizationName: 'Acme Corp',
  scopes: ['DOMAINS', 'LOGIN', 'DIRECTORY'],
  expiresAt: '2026-12-31T00:00:00Z',
  overview: {
    login: { unavailable: false, available: true, canManage: true, connections: [] },
    directory: { unavailable: false, sources: [] },
  },
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  searchState.token = 'setup-token'
})

describe('EnterpriseSetupPage', () => {
  it('redeems the token, replaces the URL and renders the scoped workspace', async () => {
    const redeem = vi.spyOn(enterpriseSetupApi, 'redeem').mockResolvedValue(context)
    const replaceState = vi.spyOn(window.history, 'replaceState')
    vi.spyOn(enterpriseSetupApi, 'listDomains').mockResolvedValue([])

    renderPage()

    expect(await screen.findByText('Acme Corp')).toBeTruthy()
    expect(redeem).toHaveBeenCalledWith('setup-token')
    expect(replaceState).toHaveBeenCalled()
    expect(screen.getByText(en.enterpriseSetup.badge)).toBeTruthy()
    expect(screen.getByText(en.enterpriseSetup.oidcTitle)).toBeTruthy()
    expect(screen.getByText(en.enterpriseSetup.domainsTitle)).toBeTruthy()
  })

  it('shows the invalid-link state when redemption fails', async () => {
    vi.spyOn(enterpriseSetupApi, 'redeem').mockRejectedValue(new Error('expired'))
    renderPage()

    expect(await screen.findByText(en.enterpriseSetup.invalidTitle)).toBeTruthy()
    expect(screen.getByText(en.enterpriseSetup.backToLogin).closest('a')?.getAttribute('href')).toContain('/login')
  })

  it('imports OIDC metadata into the issuer field', async () => {
    vi.spyOn(enterpriseSetupApi, 'redeem').mockResolvedValue({ ...context, scopes: ['LOGIN'] })
    const discover = vi.spyOn(enterpriseSetupApi, 'discoverOidcMetadata').mockResolvedValue({
      issuer: 'https://idp.example.com/realms/main',
      authorizationEndpoint: 'https://idp.example.com/realms/main/auth',
      tokenEndpoint: 'https://idp.example.com/realms/main/token',
      jwksUri: 'https://idp.example.com/realms/main/jwks',
    })
    renderPage()

    fireEvent.change(await screen.findByLabelText(en.enterpriseSetup.metadataUrl), {
      target: { value: 'https://idp.example.com/.well-known/openid-configuration' },
    })
    fireEvent.click(screen.getByRole('button', { name: en.enterpriseSetup.importMetadata }))

    await vi.waitFor(() => {
      expect((screen.getByLabelText(en.enterpriseSetup.issuer) as HTMLInputElement).value)
        .toBe('https://idp.example.com/realms/main')
    })
    expect(discover).toHaveBeenCalledWith('https://idp.example.com/.well-known/openid-configuration')
  })

  it('shows the callback URL and handoff summary after creating a draft', async () => {
    vi.spyOn(enterpriseSetupApi, 'redeem').mockResolvedValue({ ...context, scopes: ['LOGIN', 'LOGIN_SECRETS'] })
    const createDraft = vi.spyOn(enterpriseSetupApi, 'createOidcConnection').mockResolvedValue({
      id: 'conn-1', displayName: 'Acme SSO', status: 'DRAFT',
      latestRevision: { id: 'rev-1', revision: 1 },
      oidcCallbackUrl: 'https://skillhub.example/api/v1/auth/enterprise/abc/callback',
    })
    renderPage()

    fireEvent.change(await screen.findByLabelText(en.enterpriseSetup.displayName), { target: { value: 'Acme SSO' } })
    fireEvent.change(screen.getByLabelText(en.enterpriseSetup.issuer), { target: { value: 'https://idp.example.com/realms/main' } })
    fireEvent.change(screen.getByLabelText(en.enterpriseSetup.clientId), { target: { value: 'skillhub-client' } })
    fireEvent.click(screen.getByRole('button', { name: en.enterpriseSetup.createDraft }))

    expect(await screen.findByText('https://skillhub.example/api/v1/auth/enterprise/abc/callback')).toBeTruthy()
    expect(createDraft).toHaveBeenCalledWith('Acme SSO', 'https://idp.example.com/realms/main', 'skillhub-client')
    expect(screen.getByText(en.enterpriseSetup.callbackTitle)).toBeTruthy()
    expect(screen.getByText(en.enterpriseSetup.handoffTitle)).toBeTruthy()
    expect(screen.getByText(new RegExp(en.enterpriseSetup.handoffProbePending))).toBeTruthy()
    expect(screen.getByText(new RegExp(en.enterpriseSetup.handoffConnection))).toBeTruthy()
  })

  it('hides login and directory sections when only the domain scope is granted', async () => {
    vi.spyOn(enterpriseSetupApi, 'redeem').mockResolvedValue({
      ...context,
      scopes: ['DOMAINS'],
      overview: {
        ...context.overview,
        login: {
          unavailable: false,
          available: true,
          canManage: true,
          connections: [{
            id: 'conn-1', displayName: 'Should not be visible', protocol: 'OIDC', status: 'ACTIVE',
            activeRevisionTested: true, publiclyAvailable: false, activeProbeStatus: 'SUCCEEDED',
          }],
        },
        directory: { unavailable: false, sources: [] },
      },
    })
    vi.spyOn(enterpriseSetupApi, 'listDomains').mockResolvedValue([])

    renderPage()

    expect(await screen.findByText(en.enterpriseSetup.domainsTitle)).toBeTruthy()
    expect(screen.queryByText(en.enterpriseSetup.connectionsTitle)).toBeNull()
    expect(screen.queryByText('Should not be visible')).toBeNull()
  })
})
