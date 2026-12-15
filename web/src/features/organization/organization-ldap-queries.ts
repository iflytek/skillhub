import { useEffect, useState } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { organizationLdapDirectoryApi as api, type LdapSyncSource } from '@/api/client'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'

export type LdapScope = { viewerId: string; organizationId: string; organizationName?: string }
export type DirectorySource = LdapSyncSource & { id: string; version: number }
export function hasSourceId(source: LdapSyncSource): source is DirectorySource {
  return !!source.id && source.version != null
}

const organizationKey = ({ viewerId, organizationId }: LdapScope) => ['organizations', viewerId, 'detail', organizationId] as const
export const ldapKey = (scope: LdapScope) => [...organizationKey(scope), 'ldap-directory'] as const
export const localErrors = { retry: false, gcTime: 0, meta: { skipGlobalErrorHandler: true } } as const
export const ldapRead = { ...localErrors, staleTime: 0, refetchOnWindowFocus: true } as const

export function useLdapIndex(scope: LdapScope, enabled = true) {
  const query = useQuery({
    ...ldapRead,
    enabled,
    queryKey: ldapKey(scope),
    queryFn: ({ signal }) => api.list(scope.organizationId, signal),
  })
  return { ...query, index: enabled && query.isSuccess ? query.data : undefined }
}

export function useRefreshLdap(scope: LdapScope) {
  const client = useQueryClient()
  return (members = false) => Promise.all([
    client.invalidateQueries({ queryKey: ldapKey(scope) }),
    client.invalidateQueries({ queryKey: onboardingOverviewKey(scope.viewerId, scope.organizationId) }),
    ...members ? ['directory-employees', 'members', 'namespace-entitlements', 'login-connections', 'oidc-preauthorizations']
      .map((key) => client.invalidateQueries({ queryKey: [...organizationKey(scope), key] })) : [],
  ])
}

export function useExpired(expiresAt?: string) {
  const end = Date.parse(expiresAt ?? '')
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    if (!Number.isFinite(end)) return
    const timeout = window.setTimeout(() => setNow(Date.now()), Math.max(0, end - Date.now()) + 1)
    return () => window.clearTimeout(timeout)
  }, [end])
  return !Number.isFinite(end) || now >= end
}
