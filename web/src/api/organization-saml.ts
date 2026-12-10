import { buildApiUrl, ensureCsrfHeaders, fetchJson } from './client'
import type { paths } from './generated/schema'

type Collection = '/api/v1/organizations/{organizationId}/login-connections'
type Connection = `${Collection}/{connectionId}`
type Endpoint<P extends keyof paths, M extends keyof paths[P]> = paths[P][M]
type Post<P extends keyof paths> = Endpoint<P, 'post'>
type Body<Op> = Op extends { requestBody: { content: { 'application/json': infer T } } } ? T : never
type Data<Op> = Op extends { responses: { 200: { content: infer C } } }
  ? C[keyof C] extends { data?: infer T } ? NonNullable<T> : never : never

type Preview = Post<`${Connection}/saml-preview`>
type Revisions = paths[`${Connection}/saml-revisions`]
type Registrations = paths[`${Connection}/saml-registrations`]
type Trial = Post<'/api/v1/organizations/{organizationId}/saml-connections/{connectionId}/trial'>
type Audit = paths[`${Connection}/audit`]

const collection = (org: string) => `/api/v1/organizations/${encodeURIComponent(org)}/login-connections`
const entry = (org: string, id: string) => `${collection(org)}/${encodeURIComponent(id)}`

async function post<Op>(path: string, body: Body<Op>) {
  return fetchJson<Data<Op>>(path, { method: 'POST', headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(body), cache: 'no-store' })
}
export const samlAdminApi = {
  create: (org: string, displayName: string) => post<Post<`${Collection}/saml`>>(`${collection(org)}/saml`, { displayName }),
  metadataUrl: (org: string, id: string) => buildApiUrl(`${entry(org, id)}/saml-metadata`),
  preview: (org: string, id: string, metadataXml: string) => post<Preview>(`${entry(org, id)}/saml-preview`, { metadataXml }),
  revise: (org: string, id: string, body: Body<Revisions['post']>) => post<Revisions['post']>(`${entry(org, id)}/saml-revisions`, body),
  history: (org: string, id: string, page: number, size: number, signal?: AbortSignal) =>
    fetchJson<Data<Revisions['get']>>(`${entry(org, id)}/saml-revisions?page=${page}&size=${size}`, { signal, cache: 'no-store' }),
  rotate: (org: string, id: string, expectedRevisionId: string) => post<Post<`${Connection}/saml-rotate`>>(
    `${entry(org, id)}/saml-rotate`, { expectedRevisionId }),
  revoke: (org: string, id: string, fingerprint: string) => post<Post<`${Connection}/saml-revoke`>>(
    `${entry(org, id)}/saml-revoke`, { fingerprint, confirmed: true }),
  rollback: (org: string, id: string, expectedRevisionId: string, sourceRevisionId: string) => post<Post<`${Connection}/saml-rollback`>>(
    `${entry(org, id)}/saml-rollback`, { expectedRevisionId, sourceRevisionId }),
  trial: (org: string, id: string, revision: string, returnTo: string) => post<Trial>(
    `/api/v1/organizations/${encodeURIComponent(org)}/saml-connections/${encodeURIComponent(id)}/trial`, { revision, returnTo }),
  audit: (org: string, id: string, page: number, size: number, signal?: AbortSignal) => fetchJson<Data<Audit['get']>>(
    `${entry(org, id)}/audit?page=${page}&size=${size}`, { signal, cache: 'no-store' }),
}
const registrations = (org: string, id: string) => `${entry(org, id)}/saml-registrations`
export const samlRegistrationApi = {
  list: (org: string, id: string, page: number, size: number, signal?: AbortSignal) => fetchJson<Data<Registrations['get']>>(
    `${registrations(org, id)}?page=${page}&size=${size}`, { signal, cache: 'no-store' }),
  candidates: (org: string, id: string, page: number, size: number, signal?: AbortSignal) =>
    fetchJson<Data<Endpoint<`${Connection}/saml-registrations/candidates`, 'get'>>>(
      `${registrations(org, id)}/candidates?page=${page}&size=${size}`, { signal, cache: 'no-store' }),
  register: (org: string, id: string, body: Body<Registrations['post']>) => post<Registrations['post']>(registrations(org, id), body),
  revoke: async (org: string, id: string, registrationId: string) => fetchJson<void>(
    `${registrations(org, id)}/${encodeURIComponent(registrationId)}`, { method: 'DELETE', headers: await ensureCsrfHeaders(), cache: 'no-store' }),
}
