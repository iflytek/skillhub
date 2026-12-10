import { ensureCsrfHeaders, fetchJson } from './client'
import type { components } from './generated/schema'

type Schemas = components['schemas']
export type DomainClaim = Schemas['OrganizationDomainResponse']
export type DomainChallenge = Schemas['OrganizationDomainChallengeResponse']

const collection = (organizationId: string) => `/api/v1/organizations/${encodeURIComponent(organizationId)}/domains`
const record = (organizationId: string, id: string) => `${collection(organizationId)}/${encodeURIComponent(id)}`

async function change<T>(url: string, method: 'POST' | 'PUT', body?: object) {
  return fetchJson<T>(url, {
    method,
    headers: await ensureCsrfHeaders(body && { 'Content-Type': 'application/json' }),
    body: body && JSON.stringify(body),
    cache: 'no-store',
  })
}

export const organizationDomainApi = {
  list: (org: string, signal: AbortSignal) => fetchJson<DomainClaim[]>(collection(org), { signal, cache: 'no-store' }),
  create: (org: string, domain: string) => change<DomainChallenge>(collection(org), 'POST', { domain } satisfies Schemas['OrganizationDomainCreateRequest']),
  reissue: (org: string, id: string, version: number) => change<DomainChallenge>(`${record(org, id)}/reissue`, 'POST', { version } satisfies Schemas['OrganizationDomainReissueRequest']),
  verify: (org: string, id: string) => change<DomainClaim>(`${record(org, id)}/verify`, 'POST'),
  discovery: (org: string, id: string, enabled: boolean) => change<DomainClaim>(`${record(org, id)}/discovery`, 'PUT', { enabled } satisfies Schemas['OrganizationDomainDiscoveryRequest']),
  disable: (org: string, id: string) => change<DomainClaim>(`${record(org, id)}/disable`, 'POST'),
}
