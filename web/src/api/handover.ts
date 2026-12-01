import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from './client'
import type { components } from './generated/schema'

export type HandoverKind = components['schemas']['SkillHandoverResponse']['kind']
export type HandoverStatus = components['schemas']['SkillHandoverResponse']['status']
export type HandoverRecipient = components['schemas']['Recipient']
export type HandoverRequestItem = components['schemas']['HandoverRequestItemResponse']
export type HandoverCapabilities = components['schemas']['SkillHandoverCapabilities']
export type HandoverRequestPage = components['schemas']['PageResponseHandoverRequestItemResponse']
export type HandoverRecipientPage = components['schemas']['PageResponseRecipient']

export interface StartHandoverInput {
  skillId: number
  kind: NonNullable<HandoverKind>
  toUserId: string
  reason?: string
}

export interface HandoverPageQuery {
  page?: number
  size?: number
}

function pageQuery({ page = 0, size = 20 }: HandoverPageQuery = {}): string {
  return `page=${page}&size=${size}`
}

/**
 * Browser-session only: Tokens are refused by the server, so the surface is not offered to
 * automation. Every call goes through the web prefix that the session cookie covers.
 */
export const handoverApi = {
  start: ({ skillId, kind, toUserId, reason }: StartHandoverInput) =>
    fetchJson<components['schemas']['SkillHandoverResponse']>(`${WEB_API_PREFIX}/skills/${skillId}/handover-requests`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ kind, toUserId, reason }),
    }),

  searchRecipients: (skillId: number, query: { q?: string; page?: number; size?: number } = {}) => {
    const params = new URLSearchParams(pageQuery(query))
    const keyword = query.q?.trim()
    if (keyword) params.set('q', keyword)
    return fetchJson<HandoverRecipientPage>(`${WEB_API_PREFIX}/skills/${skillId}/handover-recipients?${params}`)
  },

  received: (query?: HandoverPageQuery) =>
    fetchJson<HandoverRequestPage>(`${WEB_API_PREFIX}/handover-requests/received?${pageQuery(query)}`),

  sent: (query?: HandoverPageQuery) =>
    fetchJson<HandoverRequestPage>(`${WEB_API_PREFIX}/handover-requests/sent?${pageQuery(query)}`),

  capabilities: (skillId: number) =>
    fetchJson<HandoverCapabilities>(`${WEB_API_PREFIX}/skills/${skillId}/handover-capabilities`),

  forSkill: (skillId: number) =>
    fetchJson<HandoverRequestItem | null>(`${WEB_API_PREFIX}/skills/${skillId}/handover-request`),

  accept: (id: number) =>
    fetchJson<components['schemas']['SkillHandoverResponse']>(`${WEB_API_PREFIX}/handover-requests/${id}/accept`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    }),

  reject: (id: number, note?: string) =>
    fetchJson<components['schemas']['SkillHandoverResponse']>(`${WEB_API_PREFIX}/handover-requests/${id}/reject`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ note }),
    }),

  cancel: (id: number) =>
    fetchJson<components['schemas']['SkillHandoverResponse']>(`${WEB_API_PREFIX}/handover-requests/${id}/cancel`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    }),
}
