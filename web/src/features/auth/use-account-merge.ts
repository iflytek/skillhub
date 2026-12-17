import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { accountApi } from '@/api/client'
import type { MergeConfirmRequest, MergeInitiateRequest, MergeVerifyRequest } from '@/api/types'

const mergeKey = ['account-merge'] as const
const localFeedback = { skipGlobalErrorHandler: true }

export function useAccountMergeOverview(userId: string) {
  return useQuery({
    queryKey: [...mergeKey, userId],
    queryFn: ({ signal }) => accountApi.getMergeOverview(signal),
    retry: false,
    staleTime: 0,
    gcTime: 0,
    refetchOnWindowFocus: true,
    meta: localFeedback,
  })
}

function useMergeRefresh() {
  const client = useQueryClient()
  return () => client.invalidateQueries({ queryKey: mergeKey })
}

export function useInitiateAccountMerge() {
  return useMutation({
    meta: localFeedback,
    onSettled: useMergeRefresh(),
    mutationFn: (request: MergeInitiateRequest) => accountApi.initiateMerge(request),
  })
}

export function useInspectAccountMerge() {
  return useMutation({
    meta: localFeedback,
    mutationFn: (mergeRequestId: number) => accountApi.getMergeApprovalDetails(mergeRequestId),
  })
}

export function useVerifyAccountMerge() {
  return useMutation({
    meta: localFeedback,
    onSettled: useMergeRefresh(),
    mutationFn: (request: MergeVerifyRequest) => accountApi.verifyMerge(request),
  })
}

export function useCancelAccountMerge() {
  return useMutation({
    meta: localFeedback,
    onSettled: useMergeRefresh(),
    mutationFn: (request: MergeConfirmRequest) => accountApi.cancelMerge(request),
  })
}

export function useConfirmAccountMerge() {
  const queryClient = useQueryClient()
  return useMutation({
    meta: localFeedback,
    onSettled: useMergeRefresh(),
    mutationFn: (request: MergeConfirmRequest) => accountApi.confirmMerge(request),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['auth', 'me'] })
      queryClient.invalidateQueries({ queryKey: ['namespaces'] })
    },
  })
}
