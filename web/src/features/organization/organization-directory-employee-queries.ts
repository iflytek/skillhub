import { skipToken, useQuery, type QueryClient } from '@tanstack/react-query'
import { organizationDirectoryEmployeeApi as api, type OrganizationDirectoryEmployee } from '@/api/client'

const PAGE_SIZE = 20
const readOptions = {
  staleTime: 0,
  refetchOnMount: 'always',
  refetchOnWindowFocus: true,
  retry: false,
  meta: { skipGlobalErrorHandler: true },
} as const

type Scope = { viewerId: string; organizationId: string }

function directoryEmployeesKey({ viewerId, organizationId }: Scope) {
  return ['organizations', viewerId, 'detail', organizationId, 'directory-employees'] as const
}

export function directoryEmployeeListKey(scope: Scope) {
  return [...directoryEmployeesKey(scope), 'list'] as const
}

export function directoryEmployeeKey(scope: Scope, membershipId: string) {
  return [...directoryEmployeesKey(scope), 'employee', membershipId] as const
}

export function directoryEmployeeAccessKey(scope: Scope) {
  return [...directoryEmployeesKey(scope), 'access'] as const
}

export function invalidateDirectorySourceEmployees(client: QueryClient, scope: Scope, connectionId: string) {
  return Promise.all([
    client.invalidateQueries({ queryKey: directoryEmployeeListKey(scope) }),
    client.invalidateQueries({
      queryKey: [...directoryEmployeesKey(scope), 'employee'],
      predicate: (query) => client.getQueryData<OrganizationDirectoryEmployee>(query.queryKey)?.directoryConnectionId === connectionId,
    }),
  ])
}

export function useDirectoryEmployees(scope: Scope, page: number, query: string) {
  const result = useQuery({
    ...readOptions,
    queryKey: [...directoryEmployeeListKey(scope), page, query],
    queryFn: ({ signal }) => api.list(scope.organizationId, page, PAGE_SIZE, query, signal),
  })
  return { ...result, totalPages: Math.ceil((result.data?.total ?? 0) / PAGE_SIZE) }
}

export function useDirectoryEmployee(scope: Scope, membershipId: string) {
  return useQuery({
    ...readOptions,
    queryKey: directoryEmployeeKey(scope, membershipId),
    queryFn: ({ signal }) => api.get(scope.organizationId, membershipId, signal),
  })
}

export function useDirectoryEmployeeAccess(scope: Scope, membershipId?: string) {
  return useQuery({
    ...readOptions,
    queryKey: [...directoryEmployeeAccessKey(scope), membershipId],
    queryFn: membershipId ? ({ signal }) => api.access(scope.organizationId, membershipId, signal) : skipToken,
  })
}
