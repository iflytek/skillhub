// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen } from '@testing-library/react'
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
