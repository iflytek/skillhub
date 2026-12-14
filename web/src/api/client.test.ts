import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const originalWindow = globalThis.window
const originalDocument = globalThis.document

function setMockWindow(runtimeConfig?: Window['__SKILLHUB_RUNTIME_CONFIG__']) {
  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    writable: true,
    value: {
      __SKILLHUB_RUNTIME_CONFIG__: runtimeConfig,
    } satisfies Pick<Window, '__SKILLHUB_RUNTIME_CONFIG__'>,
  })
}

// Mock i18n before importing client
vi.mock('@/i18n/config', () => ({
  default: { resolvedLanguage: 'en' },
}))

// Mock api-error before importing client
vi.mock('@/shared/lib/api-error', () => ({
  ApiError: class ApiError extends Error {
    status: number
    serverMessage?: string
    serverMessageKey?: string
    constructor(message: string, status: number, serverMessage?: string, serverMessageKey?: string) {
      super(message)
      this.status = status
      this.serverMessage = serverMessage
      this.serverMessageKey = serverMessageKey
    }
  },
  handleApiError: vi.fn(),
}))

import {
  WEB_API_PREFIX,
  authApi,
  buildApiUrl,
  fetchText,
  getAppBaseUrl,
  getDirectAuthRuntimeConfig,
  getSessionBootstrapRuntimeConfig,
  namespaceApi,
  organizationCasLinkApi,
  organizationCasRegistrationApi,
  organizationConnectionApi,
  organizationDirectoryEmployeeApi,
  organizationOidcLinkApi,
  organizationOidcPreauthorizationApi,
} from './client'

beforeEach(() => {
  setMockWindow()
})

afterEach(() => {
  vi.unstubAllGlobals()

  if (originalDocument) {
    Object.defineProperty(globalThis, 'document', {
      configurable: true,
      writable: true,
      value: originalDocument,
    })
  } else {
    Reflect.deleteProperty(globalThis, 'document')
  }

  if (originalWindow) {
    Object.defineProperty(globalThis, 'window', {
      configurable: true,
      writable: true,
      value: originalWindow,
    })
    return
  }

  Reflect.deleteProperty(globalThis, 'window')
})

describe('WEB_API_PREFIX', () => {
  it('uses the /api/web prefix for web-facing endpoints', () => {
    expect(WEB_API_PREFIX).toBe('/api/web')
  })
})

describe('buildApiUrl', () => {
  it('returns the path as-is when no runtime base URL is configured', () => {
    expect(buildApiUrl('/api/v1/auth/me')).toBe('/api/v1/auth/me')
  })

  it('prepends the runtime base URL when one is set', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: 'https://api.example.com' }
    const url = buildApiUrl('/api/v1/auth/me')
    expect(url).toBe('https://api.example.com/api/v1/auth/me')
  })

  it('handles a trailing slash on the base URL', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: 'https://api.example.com/' }
    const url = buildApiUrl('/api/v1/auth/me')
    expect(url).toBe('https://api.example.com/api/v1/auth/me')
  })

  it('preserves base URL path prefixes', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: 'https://api.example.com/skill_hub' }
    const url = buildApiUrl('/api/v1/auth/me')
    expect(url).toBe('https://api.example.com/skill_hub/api/v1/auth/me')
  })

  it('supports relative base URL path prefixes', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: '/skill_hub' }
    const url = buildApiUrl('/api/v1/auth/me')
    expect(url).toBe('/skill_hub/api/v1/auth/me')
  })
})

describe('getAppBaseUrl', () => {
  it('returns the configured public application URL', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { appBaseUrl: 'https://example.com/skillhub' }

    expect(getAppBaseUrl()).toBe('https://example.com/skillhub')
  })
})

describe('fetchText', () => {
  it('applies base URL path prefixes for fetch requests', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: 'https://api.example.com/skill_hub' }
    const fetchMock = vi.fn().mockResolvedValue({
      ok: true,
      text: async () => 'ok',
    })
    vi.stubGlobal('fetch', fetchMock)

    await fetchText('/api/v1/auth/me')

    expect(fetchMock).toHaveBeenCalledWith(
      'https://api.example.com/skill_hub/api/v1/auth/me',
      expect.objectContaining({
        headers: expect.any(Headers),
      }),
    )
  })
})

describe('organization login confirmation API', () => {
  it('uses uncached reads and CSRF-protected POST actions under the configured API base', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: '/skillhub' }
    const attempt = `a${'b'.repeat(43)}`
    const url = `/skillhub/api/v1/auth/enterprise/confirmation/${attempt}`
    vi.stubGlobal('document', { cookie: 'XSRF-TOKEN=test-token' })
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(Response.json({ code: 0, msg: 'ok', data: { organizationName: 'Nebula', accountName: 'Alice' } }))
      .mockResolvedValueOnce(Response.json({ code: 0, msg: 'ok', data: { redirectTo: '/login' } }))
    vi.stubGlobal('fetch', fetchMock)

    await expect(authApi.getEnterpriseLoginConfirmation(attempt)).resolves.toEqual({ organizationName: 'Nebula', accountName: 'Alice' })
    await expect(authApi.completeEnterpriseLoginConfirmation(attempt, 'cancel')).resolves.toEqual({ redirectTo: '/login' })

    expect(fetchMock).toHaveBeenNthCalledWith(1, url, expect.objectContaining({ cache: 'no-store' }))
    expect(fetchMock).toHaveBeenNthCalledWith(2, `${url}/cancel`, expect.objectContaining({ method: 'POST', cache: 'no-store' }))
    expect(fetchMock.mock.calls[1][1].headers.get('X-XSRF-TOKEN')).toBe('test-token')
  })
})

describe('organization CAS self-link and registration APIs', () => {
  it('uses the deployed subpath for CAS options and protects credential and revoke requests with CSRF', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: '/skillhub' }
    vi.stubGlobal('document', { cookie: 'XSRF-TOKEN=cas-test-token' })
    const options = [{ connectionId: 'connection/a', displayName: 'Staff CAS' }]
    const prepare = { authorizationUrl: 'https://idp.example.com/cas/login' }
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(Response.json({ code: 0, data: options }))
      .mockResolvedValueOnce(Response.json({ code: 0, data: prepare }))
      .mockResolvedValueOnce(Response.json({ code: 0, data: null }))
    vi.stubGlobal('fetch', fetchMock)
    const base = '/skillhub/api/v1/organizations/org%2Ftest'
    const signal = new AbortController().signal
    const credentials = { currentPassword: 'local-test-password' }

    await expect(organizationCasLinkApi.options('org/test', signal)).resolves.toEqual(options)
    await expect(organizationCasLinkApi.prepare('org/test', 'connection/a', credentials, signal)).resolves.toEqual(prepare)
    await organizationCasRegistrationApi.revoke('org/test', 'connection/a', 'registration/b')

    expect(fetchMock).toHaveBeenNthCalledWith(1, `${base}/cas-self-link/options`, expect.objectContaining({ cache: 'no-store' }))
    expect(fetchMock).toHaveBeenNthCalledWith(2, `${base}/cas-self-link/connection%2Fa/prepare`, expect.objectContaining({
      method: 'POST', cache: 'no-store', mode: 'same-origin', redirect: 'error', body: JSON.stringify(credentials),
    }))
    expect(fetchMock).toHaveBeenNthCalledWith(3, `${base}/login-connections/connection%2Fa/cas-registrations/registration%2Fb`,
      expect.objectContaining({ method: 'DELETE' }))
    expect(fetchMock.mock.calls[1][1].headers.get('X-XSRF-TOKEN')).toBe('cas-test-token')
    expect(fetchMock.mock.calls[2][1].headers.get('X-XSRF-TOKEN')).toBe('cas-test-token')
  })
})

describe('organization OIDC link API', () => {
  it('scopes the options and protected password request to the selected organization', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: '/skillhub' }
    vi.stubGlobal('document', { cookie: 'XSRF-TOKEN=fake-xsrf' })
    const options = { connections: [{ publicHandle: 'corp-oidc', displayName: 'Company SSO' }] }
    const start = { authorizationUrl: 'https://idp.example.com/authorize' }
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(Response.json({ code: 0, msg: 'ok', data: options }))
      .mockResolvedValueOnce(Response.json({ code: 0, msg: 'ok', data: start }))
    vi.stubGlobal('fetch', fetchMock)
    const signal = new AbortController().signal
    const base = '/skillhub/api/v1/organizations/org%2Ftest/oidc-link'

    await expect(organizationOidcLinkApi.options('org/test', signal)).resolves.toEqual(options)
    await expect(organizationOidcLinkApi.start('org/test', 'corp-oidc', 'fake-test-password', signal)).resolves.toEqual(start)

    expect(fetchMock).toHaveBeenNthCalledWith(1, `${base}/options`, expect.objectContaining({ cache: 'no-store' }))
    expect(fetchMock).toHaveBeenNthCalledWith(2, `${base}/start`, expect.objectContaining({ method: 'POST', cache: 'no-store' }))
    const request = fetchMock.mock.calls[1][1]
    expect(request.headers.get('X-XSRF-TOKEN')).toBe('fake-xsrf')
    expect(JSON.parse(request.body)).toEqual({ publicHandle: 'corp-oidc', password: 'fake-test-password' })
  })
})

describe('organization LDAP sign-in API', () => {
  it('checks an exact sample login on the selected revision without putting it in the URL', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: '/skillhub' }
    vi.stubGlobal('document', { cookie: 'XSRF-TOKEN=test-token' })
    const result = { success: false, revisionId: 'rev/3', failureReason: 'LDAP_NOT_FOUND' }
    const fetchMock = vi.fn().mockResolvedValue(Response.json({ code: 0, data: result }))
    vi.stubGlobal('fetch', fetchMock)
    const body = { username: 'MiXed*(user)' }

    await expect(organizationConnectionApi.checkLdapEmployee('org/a', 'staff/b', 'rev/3', body)).resolves.toEqual(result)
    expect(fetchMock).toHaveBeenCalledExactlyOnceWith(
      '/skillhub/api/v1/organizations/org%2Fa/login-connections/staff%2Fb/revisions/rev%2F3/ldap-employee-check',
      expect.objectContaining({ method: 'POST', body: JSON.stringify(body) }),
    )
    expect(fetchMock.mock.calls[0][1].headers.get('X-XSRF-TOKEN')).toBe('test-token')
  })

  it('posts only to the selected same-origin connection with CSRF and the submitted form', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: '/skillhub' }
    vi.stubGlobal('document', { cookie: 'XSRF-TOKEN=ldap-test-token' })
    const response = { returnTo: '/dashboard/organizations' }
    const fetchMock = vi.fn().mockResolvedValue(Response.json({ code: 0, msg: 'ok', data: response }))
    vi.stubGlobal('fetch', fetchMock)
    const form = { username: 'employee', password: 'directory-test-password', returnTo: '/dashboard' }

    await expect(authApi.loginEnterpriseLdap('staff', form, new AbortController().signal)).resolves.toEqual(response)

    expect(fetchMock).toHaveBeenCalledExactlyOnceWith('/skillhub/api/v1/auth/enterprise/ldap/staff/login', expect.objectContaining({
      method: 'POST', cache: 'no-store', mode: 'same-origin', redirect: 'error', body: JSON.stringify(form),
    }))
    expect(fetchMock.mock.calls[0][1].headers.get('X-XSRF-TOKEN')).toBe('ldap-test-token')
  })
})

describe('organization OIDC preauthorizations', () => {
  it('keeps IDs in their organization path and the exact subject in the CSRF-protected registration body', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: '/skillhub' }
    vi.stubGlobal('document', { cookie: 'XSRF-TOKEN=test-token' })
    const request = { membershipId: 'member-a', loginConnectionId: 'connection-b', expectedActiveRevisionId: 'revision-a', subject: ' MiX/Case+01 ' }
    const employee = { membershipId: 'member-a', userName: 'alice', displayName: 'Alice' }
    const page = { items: [employee], total: 21, size: 20, page: 1 }
    const registered = { ...employee, loginConnectionId: 'connection-b', claimId: 'claim/c' }
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(Response.json({ code: 0, data: page }))
      .mockResolvedValueOnce(Response.json({ code: 0, data: registered }))
      .mockResolvedValueOnce(Response.json({ code: 0, data: null }))
    vi.stubGlobal('fetch', fetchMock)
    const base = '/skillhub/api/v1/organizations/org%2Ftest/oidc-preauthorizations'

    await expect(organizationOidcPreauthorizationApi.candidates('org/test', 1, 20)).resolves.toEqual(page)
    await expect(organizationOidcPreauthorizationApi.register('org/test', request)).resolves.toEqual(registered)
    await organizationOidcPreauthorizationApi.withdraw('org/test', registered.claimId)

    expect(fetchMock).toHaveBeenNthCalledWith(1, `${base}/candidates?page=1&size=20`, expect.objectContaining({ cache: 'no-store' }))
    expect(fetchMock).toHaveBeenNthCalledWith(2, base, expect.objectContaining({ method: 'POST', body: JSON.stringify(request) }))
    expect(fetchMock).toHaveBeenNthCalledWith(3, `${base}/claim%2Fc`, expect.objectContaining({ method: 'DELETE' }))
    expect(fetchMock.mock.calls[1][1].headers.get('X-XSRF-TOKEN')).toBe('test-token')
    expect(fetchMock.mock.calls[2][1].headers.get('X-XSRF-TOKEN')).toBe('test-token')
  })
})

describe('directory employee reads', () => {
  it('encodes organization, employee, and search inputs and uses private requests', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: '/skillhub' }
    const employee = { membershipId: 'member/a', displayName: 'Alice', source: 'SCIM_2_0', membershipStatus: 'ACTIVE', oidcLinked: true, registrationAllowed: false }
    const page = { items: [employee], total: 1 }
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(Response.json({ code: 0, data: page }))
      .mockResolvedValueOnce(Response.json({ code: 0, data: employee }))
      .mockResolvedValueOnce(Response.json({ code: 403, msg: 'Access denied' }, { status: 403 }))
    vi.stubGlobal('fetch', fetchMock)
    const base = '/skillhub/api/v1/organizations/org%2Fa/directory-employees'

    await expect(organizationDirectoryEmployeeApi.list('org/a', 2, 20, 'A & B')).resolves.toEqual(page)
    await expect(organizationDirectoryEmployeeApi.get('org/a', 'member/a')).resolves.toEqual(employee)
    await expect(organizationDirectoryEmployeeApi.access('org/a', 'member/a')).rejects.toMatchObject({ status: 403 })

    const options = expect.objectContaining({ cache: 'no-store' })
    expect(fetchMock).toHaveBeenNthCalledWith(1, `${base}?page=2&size=20&q=A+%26+B`, options)
    expect(fetchMock).toHaveBeenNthCalledWith(2, `${base}/member%2Fa`, options)
    expect(fetchMock).toHaveBeenNthCalledWith(3, `${base}/member%2Fa/access`, options)
  })
})

describe('namespaceApi.delete', () => {
  it('sends a DELETE request to the normalized namespace endpoint', async () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = { apiBaseUrl: 'https://api.example.com' }
    Object.defineProperty(globalThis, 'document', {
      configurable: true,
      writable: true,
      value: {
        cookie: 'XSRF-TOKEN=test-token',
      },
    })

    const fetchMock = vi.fn().mockResolvedValue({
      ok: true,
      json: async () => ({
        code: 0,
        msg: 'ok',
        data: null,
        timestamp: '2026-05-07T00:00:00Z',
        requestId: 'req-test',
      }),
    })
    vi.stubGlobal('fetch', fetchMock)

    await namespaceApi.delete('@team-delete')

    expect(fetchMock).toHaveBeenCalledWith(
      'https://api.example.com/api/web/namespaces/team-delete',
      expect.objectContaining({
        method: 'DELETE',
        headers: expect.any(Headers),
      }),
    )
  })
})

describe('namespace invitation API', () => {
  it('uses the Issue #911 plural paths for status, create, revoke, preview, and accept', async () => {
    Object.defineProperty(globalThis, 'document', {
      configurable: true,
      writable: true,
      value: { cookie: 'XSRF-TOKEN=test-token' },
    })
    const fetchMock = vi.fn().mockResolvedValue({
      ok: true,
      json: async () => ({ code: 0, msg: 'ok', data: {}, timestamp: '', requestId: '' }),
    })
    vi.stubGlobal('fetch', fetchMock)

    await namespaceApi.invitationHistory('@team', 2, 10)
    await namespaceApi.invitationStatus('@team')
    await namespaceApi.createInvitation('@team', false)
    await namespaceApi.revokeInvitation('@team')
    await namespaceApi.previewInvitation('raw-token')
    await namespaceApi.acceptInvitation('raw-token')

    expect(fetchMock.mock.calls.map(([url, init]) => [url, init.method ?? 'GET'])).toEqual([
      ['/api/web/namespaces/team/invitations/history?page=2&size=10', 'GET'],
      ['/api/web/namespaces/team/invitations', 'GET'],
      ['/api/web/namespaces/team/invitations', 'POST'],
      ['/api/web/namespaces/team/invitations', 'DELETE'],
      ['/api/web/namespace-invitations/preview', 'POST'],
      ['/api/web/namespace-invitations/accept', 'POST'],
    ])
    expect(JSON.parse(fetchMock.mock.calls[2][1].body)).toEqual({ replace: false })
    expect(JSON.parse(fetchMock.mock.calls[4][1].body)).toEqual({ token: 'raw-token' })
  })
})

describe('getDirectAuthRuntimeConfig', () => {
  it('returns disabled when no runtime config is present', () => {
    const config = getDirectAuthRuntimeConfig()
    expect(config.enabled).toBe(false)
    expect(config.provider).toBeUndefined()
  })

  it('returns enabled with provider when both flag and provider are set', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = {
      authDirectEnabled: 'true',
      authDirectProvider: 'ldap',
    }
    const config = getDirectAuthRuntimeConfig()
    expect(config.enabled).toBe(true)
    expect(config.provider).toBe('ldap')
  })

  it('returns disabled when the flag is true but the provider is missing', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = {
      authDirectEnabled: 'true',
    }
    const config = getDirectAuthRuntimeConfig()
    expect(config.enabled).toBe(false)
  })

  it('returns disabled when the flag is false', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = {
      authDirectEnabled: 'false',
      authDirectProvider: 'ldap',
    }
    const config = getDirectAuthRuntimeConfig()
    expect(config.enabled).toBe(false)
  })

  it('treats various truthy flag values correctly', () => {
    for (const flag of ['1', 'yes', 'on', 'TRUE', ' True ']) {
      window.__SKILLHUB_RUNTIME_CONFIG__ = {
        authDirectEnabled: flag,
        authDirectProvider: 'ldap',
      }
      expect(getDirectAuthRuntimeConfig().enabled).toBe(true)
    }
  })
})

describe('getSessionBootstrapRuntimeConfig', () => {
  it('returns disabled when no runtime config is present', () => {
    const config = getSessionBootstrapRuntimeConfig()
    expect(config.enabled).toBe(false)
    expect(config.auto).toBe(false)
    expect(config.provider).toBeUndefined()
  })

  it('returns fully enabled config when all flags and provider are set', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = {
      authSessionBootstrapEnabled: '1',
      authSessionBootstrapProvider: 'sso',
      authSessionBootstrapAuto: 'true',
    }
    const config = getSessionBootstrapRuntimeConfig()
    expect(config.enabled).toBe(true)
    expect(config.provider).toBe('sso')
    expect(config.auto).toBe(true)
  })

  it('returns disabled when the provider is blank', () => {
    window.__SKILLHUB_RUNTIME_CONFIG__ = {
      authSessionBootstrapEnabled: 'true',
      authSessionBootstrapProvider: '  ',
    }
    const config = getSessionBootstrapRuntimeConfig()
    expect(config.enabled).toBe(false)
  })
})
