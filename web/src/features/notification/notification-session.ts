import type { QueryClient } from '@tanstack/react-query'

export function getNotificationQueryKeyScope(userId?: string | null) {
  return userId ? ['notifications', userId] as const : ['notifications', 'guest'] as const
}

export function clearSessionScopedQueries(queryClient: QueryClient) {
  void queryClient.resetQueries({ queryKey: ['authoring'] })
  queryClient.removeQueries({ queryKey: ['notifications'] })
  queryClient.removeQueries({ queryKey: ['labels'] })
  queryClient.removeQueries({ queryKey: ['skills', 'my'] })
  queryClient.removeQueries({ queryKey: ['skills', 'stars'] })
  // Public Skill summaries also contain viewer-specific Suite visibility. Reset
  // mounted observers so they drop the previous identity's data and refetch.
  void queryClient.resetQueries({ queryKey: ['skills', 'search'] })
  void queryClient.resetQueries({ queryKey: ['skills', 'subscriptions'] })
  queryClient.removeQueries({ queryKey: ['namespaces', 'my'] })
  queryClient.removeQueries({ queryKey: ['organizations'] })
  queryClient.removeQueries({ queryKey: ['namespace-enrollment'] })
  queryClient.removeQueries({ queryKey: ['governance'] })
  queryClient.removeQueries({ queryKey: ['reviews'] })
  queryClient.removeQueries({ queryKey: ['promotions'] })
  queryClient.removeQueries({ queryKey: ['reports'] })
  queryClient.removeQueries({ queryKey: ['admin', 'users'] })
}
