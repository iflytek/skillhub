import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import type { SkillSummary, SkillDetail, SkillVersion, SkillVersionDetail, SkillVersionCompare, SkillFile, SearchParams, PagedResponse, PublishResult } from '@/api/types'
import { fetchJson, fetchText, getCsrfHeaders, skillLifecycleApi, WEB_API_PREFIX } from '@/api/client'
import { clearDeletedSkillQueries } from '@/features/skill/skill-delete-flow'
import { announcePublication } from '@/shared/lib/catalog-updates'
import { getSkillDetailQueryKey } from './query-keys'
import { buildSkillSearchUrl } from './skill-query-helpers'

const PUBLISH_REQUEST_TIMEOUT_MS = 60_000
const SCAN_POLL_INTERVAL_MS = 5_000

function withSkillId(key: unknown[], skillId?: number): unknown[] {
  return skillId == null ? key : [...key, skillId]
}

async function searchSkills(params: SearchParams): Promise<PagedResponse<SkillSummary>> {
  return fetchJson<PagedResponse<SkillSummary>>(buildSkillSearchUrl(params))
}

async function getSkillDetail(namespace: string, slug: string, skillId?: number): Promise<SkillDetail> {
  const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
  const selection = skillId == null ? '' : `?skillId=${skillId}`
  return fetchJson<SkillDetail>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}${selection}`)
}

async function getSkillVersions(namespace: string, slug: string, skillId?: number): Promise<SkillVersion[]> {
  const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
  const selection = skillId == null ? '' : `?skillId=${skillId}`
  const page = await fetchJson<PagedResponse<SkillVersion>>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/versions${selection}`)
  return page.items
}

async function getSkillFiles(namespace: string, slug: string, version: string, skillId?: number): Promise<SkillFile[]> {
  const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
  const selection = skillId == null ? '' : `?skillId=${skillId}`
  return fetchJson<SkillFile[]>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/files${selection}`)
}

async function getSkillVersionDetail(namespace: string, slug: string, version: string, skillId?: number): Promise<SkillVersionDetail> {
  const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
  const selection = skillId == null ? '' : `?skillId=${skillId}`
  return fetchJson<SkillVersionDetail>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}${selection}`)
}

async function getSkillVersionCompare(namespace: string, slug: string, from: string, to: string, skillId?: number): Promise<SkillVersionCompare> {
  const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
  const selection = skillId == null ? '' : `&skillId=${skillId}`
  return fetchJson<SkillVersionCompare>(
    `${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/versions/compare?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}${selection}`
  )
}

async function getSkillDocumentation(namespace: string, slug: string, version: string, path: string, skillId?: number): Promise<string> {
  const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
  const selection = skillId == null ? '' : `&skillId=${skillId}`
  return fetchText(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/file?path=${encodeURIComponent(path)}${selection}`)
}

async function publishSkill(params: { namespace: string; file: File; visibility: string; confirmWarnings?: boolean; avatarAction?: 'KEEP' | 'REPLACE' | 'REMOVE'; avatarUploadId?: string; expectedSlug?: string; displayName?: string; shortDescription?: string; overview?: string; resetPresentation?: boolean; changelog?: string; skillId?: number }): Promise<PublishResult> {
  const cleanNamespace = params.namespace.startsWith('@') ? params.namespace.slice(1) : params.namespace
  const formData = new FormData()
  formData.append('file', params.file)
  formData.append('visibility', params.visibility)
  formData.append('confirmWarnings', String(params.confirmWarnings === true))
  formData.append('avatarAction', params.avatarAction ?? 'KEEP')
  if (params.avatarUploadId) formData.append('avatarUploadId', params.avatarUploadId)
  if (params.expectedSlug) formData.append('expectedSlug', params.expectedSlug)
  if (params.displayName !== undefined) formData.append('displayName', params.displayName)
  if (params.shortDescription !== undefined) formData.append('shortDescription', params.shortDescription)
  if (params.overview !== undefined) formData.append('overview', params.overview)
  if (params.resetPresentation) formData.append('resetPresentation', 'true')
  if (params.changelog !== undefined) formData.append('changelog', params.changelog)
  if (params.skillId !== undefined) formData.append('skillId', String(params.skillId))

  return fetchJson<PublishResult>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/publish`, {
    method: 'POST',
    headers: getCsrfHeaders(),
    body: formData,
    timeoutMs: PUBLISH_REQUEST_TIMEOUT_MS,
  })
}

export async function previewSkillPackage(file: File): Promise<import('@/api/generated/schema').components['schemas']['SkillPackagePreviewResponse']> {
  const body = new FormData()
  body.append('file', file)
  return fetchJson(`${WEB_API_PREFIX}/skills/package-preview`, {
    method: 'POST',
    headers: getCsrfHeaders(),
    body,
    timeoutMs: PUBLISH_REQUEST_TIMEOUT_MS,
  })
}

export function useSearchSkills(params: SearchParams, enabled = true) {
  return useQuery({
    queryKey: ['skills', 'search', params],
    queryFn: () => searchSkills(params),
    enabled: enabled && params.starredOnly !== true,
    ...(params.sort === 'newest' && {
      staleTime: 0,
      refetchOnWindowFocus: true,
    }),
    // Keep prior results while typing/debouncing so the grid is not swapped for
    // skeletons (unmount churn that races header portals under React 19).
    placeholderData: (previousData, previousQuery) => {
      const previousParams = previousQuery?.queryKey[2] as SearchParams | undefined
      return (previousParams?.source ?? 'all') === (params.source ?? 'all') ? previousData : undefined
    },
  })
}

export function useSkillDetail(namespace: string, slug: string, enabled = true, skillId?: number, handleAccessErrorsLocally = false) {
  return useQuery({
    queryKey: getSkillDetailQueryKey(namespace, slug, skillId),
    queryFn: () => getSkillDetail(namespace, slug, skillId),
    enabled: enabled && !!namespace && !!slug,
    meta: { handleAccessErrorsLocally },
    refetchOnMount: 'always',
    refetchInterval: query => query.state.status !== 'error'
      && (query.state.data?.headlineVersion?.status === 'SCANNING'
        || query.state.data?.ownerPreviewVersion?.status === 'SCANNING')
      ? SCAN_POLL_INTERVAL_MS : false,
  })
}

export function useSkillVersions(namespace: string, slug: string, enabled = true, skillId?: number) {
  return useQuery({
    queryKey: withSkillId(['skills', namespace, slug, 'versions'], skillId),
    queryFn: () => getSkillVersions(namespace, slug, skillId),
    enabled: enabled && !!namespace && !!slug,
    refetchInterval: query => query.state.status !== 'error'
      && query.state.data?.some(version => version.status === 'SCANNING')
      ? SCAN_POLL_INTERVAL_MS : false,
  })
}

export function useSkillFiles(namespace: string, slug: string, version?: string, enabled = true, skillId?: number) {
  return useQuery({
    queryKey: withSkillId(['skills', namespace, slug, 'versions', version, 'files'], skillId),
    queryFn: () => getSkillFiles(namespace, slug, version!, skillId),
    enabled: enabled && !!namespace && !!slug && !!version,
  })
}

export function useSkillReadme(namespace: string, slug: string, version?: string, path?: string | null, enabled = true, skillId?: number) {
  return useQuery({
    queryKey: withSkillId(['skills', namespace, slug, 'versions', version, 'readme', path], skillId),
    queryFn: () => getSkillDocumentation(namespace, slug, version!, path!, skillId),
    enabled: enabled && !!namespace && !!slug && !!version && !!path,
  })
}

export function useSkillFile(
  namespace: string,
  slug: string,
  version: string | undefined,
  filePath: string | null,
  enabled: boolean = true,
  skillId?: number
) {
  return useQuery({
    queryKey: withSkillId(['skills', namespace, slug, 'versions', version, 'file', filePath], skillId),
    queryFn: () => getSkillDocumentation(namespace, slug, version!, filePath!, skillId),
    enabled: enabled && !!namespace && !!slug && !!version && !!filePath,
    staleTime: 5 * 60 * 1000, // Cache for 5 minutes
  })
}

export function useSkillVersionDetail(namespace: string, slug: string, version?: string, enabled = true, skillId?: number) {
  return useQuery({
    queryKey: withSkillId(['skills', namespace, slug, 'versions', version, 'detail'], skillId),
    queryFn: () => getSkillVersionDetail(namespace, slug, version!, skillId),
    enabled: enabled && !!namespace && !!slug && !!version,
    refetchInterval: query => query.state.status !== 'error' && query.state.data?.status === 'SCANNING'
      ? SCAN_POLL_INTERVAL_MS : false,
  })
}

export function useSkillVersionCompare(namespace: string, slug: string, from?: string, to?: string, enabled = true, skillId?: number) {
  return useQuery({
    queryKey: withSkillId(['skills', namespace, slug, 'versions', 'compare', from, to], skillId),
    queryFn: () => getSkillVersionCompare(namespace, slug, from!, to!, skillId),
    enabled: enabled && !!namespace && !!slug && !!from && !!to,
  })
}

export function usePublishSkill() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: publishSkill,
    meta: {
      skipGlobalErrorHandler: true,
    },
    onSuccess: async (result, variables) => {
      if (result.status === 'PUBLISHED') announcePublication()
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['skills'], refetchType: variables.avatarAction === 'REMOVE' ? 'all' : 'active' }),
        queryClient.invalidateQueries({ queryKey: ['skill-avatar', result.namespace, result.slug] }),
        queryClient.invalidateQueries({ queryKey: ['reviews'] }),
      ])
    },
  })
}

export function useArchiveSkill() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: ({ namespace, slug, reason }: { namespace: string; slug: string; reason?: string }) =>
      skillLifecycleApi.archiveSkill(namespace, slug, reason),
    onSuccess: (_data, variables) => {
      queryClient.invalidateQueries({ queryKey: ['skills', 'my'] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug, 'versions'] })
      queryClient.invalidateQueries({ queryKey: ['skills'] })
    },
  })
}

export function useUnarchiveSkill() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: ({ namespace, slug }: { namespace: string; slug: string }) =>
      skillLifecycleApi.unarchiveSkill(namespace, slug),
    onSuccess: (_data, variables) => {
      queryClient.invalidateQueries({ queryKey: ['skills', 'my'] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug, 'versions'] })
      queryClient.invalidateQueries({ queryKey: ['skills'] })
    },
  })
}

export function useDeleteSkillVersion() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: ({ namespace, slug, version }: { namespace: string; slug: string; version: string }) =>
      skillLifecycleApi.deleteVersion(namespace, slug, version),
    onSuccess: (_data, variables) => {
      queryClient.invalidateQueries({ queryKey: ['skills', 'my'] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug, 'versions'] })
      queryClient.invalidateQueries({ queryKey: ['skills'] })
    },
  })
}

export function useDeleteSkill() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: ({ namespace, slug, ownerId }: { namespace: string; slug: string; ownerId?: string }) =>
      skillLifecycleApi.deleteSkill(namespace, slug, ownerId),
    onSuccess: (data, variables) => {
      clearDeletedSkillQueries(queryClient, variables.namespace, variables.slug, data.skillId)
    },
  })
}

export function useWithdrawSkillReview() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: ({ namespace, slug, version }: { namespace: string; slug: string; version: string }) =>
      skillLifecycleApi.withdrawReview(namespace, slug, version),
    onSuccess: (_data, variables) => {
      queryClient.invalidateQueries({ queryKey: ['skills', 'my'] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug, 'versions'] })
      queryClient.invalidateQueries({ queryKey: ['skills'] })
    },
  })
}

export function useRereleaseSkillVersion() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: ({ namespace, slug, version, targetVersion, confirmWarnings }: { namespace: string; slug: string; version: string; targetVersion: string; confirmWarnings?: boolean }) =>
      skillLifecycleApi.rereleaseVersion(namespace, slug, version, targetVersion, confirmWarnings),
    meta: {
      skipGlobalErrorHandler: true,
    },
    onSuccess: (_data, variables) => {
      queryClient.invalidateQueries({ queryKey: ['skills', 'my'] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug, 'versions'] })
      queryClient.invalidateQueries({ queryKey: ['skills'] })
    },
  })
}

/**
 * Submit an UPLOADED version for review.
 * Transitions version status from UPLOADED to PENDING_REVIEW.
 */
export function useSubmitForReview() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: ({ namespace, slug, version, targetVisibility }: { namespace: string; slug: string; version: string; targetVisibility: 'PUBLIC' | 'NAMESPACE_ONLY' }) =>
      skillLifecycleApi.submitForReview(namespace, slug, version, targetVisibility),
    onSuccess: (_data, variables) => {
      queryClient.invalidateQueries({ queryKey: ['skills', 'my'] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug, 'versions'] })
      queryClient.invalidateQueries({ queryKey: ['skills'] })
    },
  })
}

/**
 * Confirm publish for a PRIVATE skill version.
 * Transitions version status from UPLOADED to PUBLISHED without review.
 */
export function useConfirmPublish() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: ({ namespace, slug, version }: { namespace: string; slug: string; version: string }) =>
      skillLifecycleApi.confirmPublish(namespace, slug, version),
    onSuccess: (_data, variables) => {
      announcePublication()
      queryClient.invalidateQueries({ queryKey: ['skills', 'my'] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug] })
      queryClient.invalidateQueries({ queryKey: ['skills', variables.namespace, variables.slug, 'versions'] })
      queryClient.invalidateQueries({ queryKey: ['skills'] })
    },
  })
}
