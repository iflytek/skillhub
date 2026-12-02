import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { handoverApi, type HandoverPageQuery } from '@/api/handover'

const HANDOVER_KEY = ['handover'] as const

export function useHandoverRecipients(skillId: number | undefined, keyword: string, page: number, enabled: boolean) {
  return useQuery({
    queryKey: [...HANDOVER_KEY, 'recipients', skillId, keyword, page],
    queryFn: () => handoverApi.searchRecipients(skillId as number, { q: keyword, page, size: 20 }),
    enabled: enabled && skillId != null,
    placeholderData: keepPreviousData,
    staleTime: 10_000,
  })
}

export function useReceivedHandoverRequests(query: HandoverPageQuery = {}, enabled = true) {
  return useQuery({
    queryKey: [...HANDOVER_KEY, 'received', query.page ?? 0, query.size ?? 20],
    queryFn: () => handoverApi.received(query),
    enabled,
    placeholderData: keepPreviousData,
  })
}

export function useSentHandoverRequests(query: HandoverPageQuery = {}, enabled = true) {
  return useQuery({
    queryKey: [...HANDOVER_KEY, 'sent', query.page ?? 0, query.size ?? 20],
    queryFn: () => handoverApi.sent(query),
    enabled,
    placeholderData: keepPreviousData,
  })
}

export function useHandoverCapabilities(skillId: number | undefined, enabled: boolean) {
  return useQuery({
    queryKey: [...HANDOVER_KEY, 'capabilities', skillId],
    queryFn: () => handoverApi.capabilities(skillId as number),
    enabled: enabled && skillId != null,
  })
}

export function useSkillHandoverRequest(skillId: number | undefined, enabled: boolean) {
  return useQuery({
    queryKey: [...HANDOVER_KEY, 'skill', skillId],
    queryFn: () => handoverApi.forSkill(skillId as number),
    enabled: enabled && skillId != null,
  })
}

/** Every decision changes the request list, the Skill and the My Skills cards. */
function useHandoverInvalidation() {
  const queryClient = useQueryClient()
  return () => Promise.all([
    queryClient.invalidateQueries({ queryKey: HANDOVER_KEY }),
    queryClient.invalidateQueries({ queryKey: ['skills'] }),
    queryClient.invalidateQueries({ queryKey: ['skill'] }),
    queryClient.invalidateQueries({ queryKey: ['my-skills'] }),
    queryClient.invalidateQueries({ queryKey: ['notifications'] }),
  ])
}

export function useStartHandover() {
  const invalidate = useHandoverInvalidation()
  return useMutation({
    mutationFn: handoverApi.start,
    meta: { skipGlobalErrorHandler: true },
    onSuccess: invalidate,
  })
}

export function useAcceptHandover() {
  const invalidate = useHandoverInvalidation()
  return useMutation({
    mutationFn: (id: number) => handoverApi.accept(id),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: invalidate,
  })
}

export function useRejectHandover() {
  const invalidate = useHandoverInvalidation()
  return useMutation({
    mutationFn: ({ id, note }: { id: number; note?: string }) => handoverApi.reject(id, note),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: invalidate,
  })
}

export function useCancelHandover() {
  const invalidate = useHandoverInvalidation()
  return useMutation({
    mutationFn: (id: number) => handoverApi.cancel(id),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: invalidate,
  })
}
