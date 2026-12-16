import { isSafeAuthReturnTo } from '@/shared/lib/auth-route'
import { toRouterPath } from '@/shared/lib/base-path'

const ORGANIZATION_SLUG = /^[a-z0-9](?:[a-z0-9]|-(?=[a-z0-9])){1,63}$/
const AUTH_PATH = /^\/(?:api|oauth2|login|register|reset-password)(?:[;/]|$)/i
const PROOF_PARAMETER = /^(?:attempt|ticket|state|code|access_token|id_token|refresh_token)$/i
const ENTERPRISE_REQUEST_ID = /^[A-Za-z0-9._:-]{1,128}$/
const STORAGE_KEY = 'skillhub.enterprise-sign-in'
const RECOVERY_TTL_MS = 15 * 60 * 1000

export interface LoginSearch {
  organization?: string
  returnTo?: string
  reason?: string
  enterpriseError?: 'unavailable'
  enterpriseRequestId?: string
  enterpriseResume?: 'cancelled'
}

export function parseOrganizationSlug(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim() === value && ORGANIZATION_SLUG.test(value) ? value : undefined
}

export function parseEnterpriseRequestId(value: unknown): string | undefined {
  const normalized = typeof value === 'number' && Number.isSafeInteger(value) ? String(value) : value
  return typeof normalized === 'string' && ENTERPRISE_REQUEST_ID.test(normalized) ? normalized : undefined
}

export function validateEnterpriseReturnTo(value: unknown): string | undefined {
  if (!isSafeAuthReturnTo(value) || value.length > 2048 || value.trim() !== value) return undefined

  try {
    const pathname = decodeURIComponent(value.split(/[?#]/, 1)[0])
    if (!isSafeAuthReturnTo(pathname) || /(?:^|\/)\.{1,2}(?:\/|$)/.test(pathname)
      || AUTH_PATH.test(pathname) || AUTH_PATH.test(toRouterPath(pathname))) return undefined
    const target = new URL(value, 'https://skillhub.invalid')
    for (const params of [target.searchParams, new URLSearchParams(target.hash.slice(1))]) {
      for (const key of params.keys()) {
        if (PROOF_PARAMETER.test(key)) return undefined
      }
    }
    return value
  } catch {
    return undefined
  }
}

export function getEnterpriseLoginRecovery() {
  try {
    const raw = window.sessionStorage.getItem(STORAGE_KEY)
    if (!raw) return undefined
    const data: unknown = JSON.parse(raw)
    if (typeof data === 'object' && data !== null && 'organization' in data && 'returnTo' in data && 'startedAt' in data) {
      const organization = parseOrganizationSlug(data.organization)
      const returnTo = validateEnterpriseReturnTo(data.returnTo)
      const now = Date.now()
      if (organization && returnTo && typeof data.startedAt === 'number'
        && data.startedAt <= now && now - data.startedAt < RECOVERY_TTL_MS) {
        return { organization, returnTo }
      }
    }
  } catch {
    // Storage may be disabled or contain an invalid record.
  }
  clearEnterpriseLoginRecovery()
  return undefined
}

export function rememberEnterpriseLogin(organization: string, returnTo: unknown) {
  clearEnterpriseLoginRecovery()
  if (!parseOrganizationSlug(organization)) return

  try {
    window.sessionStorage.setItem(STORAGE_KEY, JSON.stringify({
      organization,
      returnTo: validateEnterpriseReturnTo(returnTo) ?? '/',
      startedAt: Date.now(),
    }))
  } catch {
    // The current sign-in works even when optional recovery storage is unavailable.
  }
}

export function clearEnterpriseLoginRecovery() {
  try {
    window.sessionStorage.removeItem(STORAGE_KEY)
  } catch {
    // Storage is optional.
  }
}
