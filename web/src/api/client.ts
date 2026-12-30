import createClient from 'openapi-fetch'
import { BASE_PATH } from '@/shared/lib/base-path'
import type { components, paths } from './generated/schema'
import type {
  ChangePasswordRequest,
  PasswordResetConfirmRequest,
  PasswordResetRequest,
  ApiToken,
  CreateTokenRequest,
  CreateTokenResponse,
  MergeConfirmRequest,
  LocalLoginRequest,
  LocalRegisterRequest,
  MergeInitiateRequest,
  MergeInitiateResponse,
  MergeApprovalDetails,
  MergeVerifyRequest,
  ReviewSkillDetail,
  ReviewProgressPage,
  ReviewTask,
  GithubSyncReviewSource,
  GithubSyncReviewQueueItem,
  PromotionSortBy,
  PromotionSortDirection,
  PromotionStatus,
  PromotionTask,
  PromotionSourceState,
  PromotionRevocation,
  AuditLogItem,
  SkillSummary,
  SkillReport,
  GovernanceSummary,
  GovernanceInboxItem,
  GovernanceActivityItem,
  GovernanceNotification,
  PagedResponse,
  ReportDisposition,
  AuthMethod,
  LocalAuthCapabilities,
  SystemAuthSettings,
  AvatarReviewSettings,
  SkillAvatarStatus,
  ExternalRoleGrantRule,
  PlatformRole,
  OAuthProvider,
  EnterpriseLoginDiscovery,
  User,
  ManagedNamespace,
  AdminNamespace,
  AdminNamespaceList,
  Namespace,
  CreateNamespaceRequest,
  NamespaceMember,
  NamespaceInvitationHistoryPage,
  NamespaceCandidateUser,
  NotificationItem,
  NotificationPreferenceItem,
  NotificationUnreadCount,
  SkillDeleteResult,
  AdminLabelInput,
  LabelDefinition,
  LabelItem,
  BatchMemberResponse,
  SkillSuite,
  SkillSuiteDraftInput,
  EvalDataset,
  EvalDatasetSnapshot,
  CreateCustomEvalDatasetInput,
  GenerateAutoEvalDatasetInput,
  EvalTask,
  CreateEvalTaskInput,
  EvalLogChunk,
  EvalReport,
  EvalTrajectory,
} from './types'
import { ApiError } from '@/shared/lib/api-error'
import i18n from '@/i18n/config'

/**
 * Front-end API foundation for generated OpenAPI calls and hand-written convenience wrappers.
 *
 * This module centralizes runtime-config lookup, CSRF handling, localized request headers, envelope
 * unwrapping, and exported API groups used throughout feature hooks.
 */
export { ApiError }

export const WEB_API_PREFIX = '/api/web'

type RuntimeConfig = {
  apiBaseUrl?: string
  appBaseUrl?: string
  authDirectEnabled?: string
  authDirectProvider?: string
  authSessionBootstrapEnabled?: string
  authSessionBootstrapProvider?: string
  authSessionBootstrapAuto?: string
  authEnterpriseOidcEnabled?: string
  authEnterpriseLdapEnabled?: string
  authEnterpriseCasEnabled?: string
  authEnterpriseSamlEnabled?: string
  authEnterpriseGatewayEnabled?: string
  analytics?: unknown
}

declare global {
  interface Window {
    __SKILLHUB_RUNTIME_CONFIG__?: RuntimeConfig
  }
}

function getRuntimeConfig(): RuntimeConfig {
  if (typeof window === 'undefined') {
    return {}
  }
  return window.__SKILLHUB_RUNTIME_CONFIG__ ?? {}
}

function getApiBaseUrl(): string {
  const configured = getRuntimeConfig().apiBaseUrl
  if (configured) {
    return configured
  }
  // Default the API prefix to the deployment base path so that setting only
  // SKILLHUB_WEB_BASE_PATH (e.g. /skillhub/) still routes API calls to
  // /skillhub/api/... instead of /api/... behind a sub-path-only reverse proxy.
  // BASE_PATH is import.meta.env.BASE_URL (substituted at container start) and
  // always ends with '/'; drop it so requests are /skillhub/api, not /skillhub//api.
  return BASE_PATH === '/' ? '' : BASE_PATH.replace(/\/+$/, '')
}

export function getAppBaseUrl(): string {
  return getRuntimeConfig().appBaseUrl ?? ''
}

function parseBooleanFlag(value: string | undefined): boolean {
  if (!value) {
    return false
  }
  return ['1', 'true', 'yes', 'on'].includes(value.trim().toLowerCase())
}

const client = createClient<paths>({ baseUrl: getApiBaseUrl() })

function getCsrfToken(): string | null {
  const match = document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]+)/)
  return match ? decodeURIComponent(match[1]) : null
}

function withRequestHeaders(headers?: HeadersInit): Headers {
  const merged = new Headers(headers)
  const language = i18n.resolvedLanguage?.trim()
  if (language) {
    merged.set('Accept-Language', language)
  }
  return merged
}

function withCsrf(headers?: HeadersInit): HeadersInit {
  const merged = withRequestHeaders(headers)
  const csrfToken = getCsrfToken()
  if (!csrfToken) {
    return merged
  }

  merged.set('X-XSRF-TOKEN', csrfToken)
  return merged
}

export async function ensureCsrfHeaders(headers?: HeadersInit): Promise<HeadersInit> {
  if (!getCsrfToken()) {
    await client.GET('/api/v1/auth/providers', {
      headers: withRequestHeaders(),
    } as never)
  }
  return withCsrf(headers)
}

function isApiEnvelope<T>(value: unknown): value is ApiEnvelope<T> {
  return typeof value === 'object' && value !== null && 'code' in value && 'msg' in value && 'data' in value
}

function unwrapOpenApiResponse<T>(data: unknown, error: unknown, response: Response): T {
  const envelope = isApiEnvelope<T>(data)
    ? data
    : isApiEnvelope<T>(error)
      ? error
      : null
  if (!response.ok || error || !envelope || envelope.code !== 0) {
    const message = envelope?.msg || `HTTP ${response.status}`
    throw new ApiError(message, response.status, envelope?.msg, envelope?.msg)
  }
  return envelope.data
}

export function getCsrfHeaders(headers?: HeadersInit): HeadersInit {
  return withCsrf(headers)
}

export async function discoverSkills(body: components['schemas']['SkillDiscoveryRequest'], signal?: AbortSignal) {
  const { data, error, response } = await client.POST('/api/v1/skills/discover', { body, signal, headers: await ensureCsrfHeaders() })
  return unwrapOpenApiResponse<components['schemas']['SkillDiscoveryResponse']>(data, error, response)
}

type GithubSyncPage<T> = { items?: T[]; total?: number; page?: number; size?: number }
export type GithubSyncSource = components['schemas']['GithubSyncSourceSummaryResponse']
export type GithubSyncRun = components['schemas']['GithubSyncRunSummaryResponse']
export type GithubSyncRunQuery = NonNullable<paths['/api/v1/admin/github-sync/runs']['get']['parameters']['query']>
export type GithubSyncRepository = components['schemas']['GithubSyncRepositorySummary']
export type GithubSyncRepositoryDetail = components['schemas']['GithubSyncRepositoryDetail']
export type GithubSyncRepositoryPage = components['schemas']['PageGithubSyncRepositorySummary']
export type GithubSyncRepositoryOriginPage = components['schemas']['PageGithubSyncRepositoryOrigin']
export type GithubSyncRepositoryPathPage = components['schemas']['PageGithubDeepDiscoveryPathResult']
export type GithubSyncRepositoryQuery = NonNullable<paths['/api/v1/admin/github-sync/repositories']['get']['parameters']['query']>
export type GithubPlatformControl = components['schemas']['GithubPlatformControlState']
export type GithubPlatformControlUpdateInput = components['schemas']['GithubPlatformControlUpdateRequest']
export type GithubSyncRunDetail = components['schemas']['GithubSyncRunDetailResponse'] & {
  id: string; kind: string; status: string; createdAt: string; finishedAt?: string | null
  taskCount: number; pathCount: number; nextRetryAt?: string | null
  receivedPackages: number; processingPackages: number; pendingReviewPackages: number
  blockedPackages: number; failedPackages: number; lastErrorCode?: string | null
}
export type GithubSyncRunTask = components['schemas']['GithubSyncRunTaskResponse'] & {
  id: string; sourceId?: number | null; repository?: string | null; kind: string; mode?: string | null
  status: string; fixedCommitSha?: string | null; lastErrorCode?: string | null
  retryAt?: string | null; createdAt: string; completedAt?: string | null
}
export type GithubSyncRunPath = components['schemas']['GithubSyncRunPathResponse'] & {
  taskId: string; sourceId?: number | null; repository?: string | null; skillPath: string
  commitSha: string; outcome: string; reason?: string | null; ingestionStatus?: string | null
  ingestionErrorCode?: string | null
  reviewStatus?: string | null; retryAt?: string | null; updatedAt: string
}
export type GithubSyncSkillPath = components['schemas']['GithubSyncSkillPathResponse'] & {
  latestBindingIngestionStatus?: string | null
  retryRequested?: boolean
  retryInProgress?: boolean
}
export type GithubSyncAdmissionPolicy = components['schemas']['GithubSyncAdmissionPolicyResponse']
export type GithubSyncWorkerStatus = components['schemas']['GithubSyncWorkerStatusResponse']
export type GithubSyncAdmissionPolicyInput = components['schemas']['GithubSyncAdmissionPolicyUpdateRequest']
export type GithubSyncSchedulePolicy = components['schemas']['GithubSyncSchedulePolicyResponse']
export type GithubSyncSchedulePolicyInput = components['schemas']['GithubSyncSchedulePolicyRequest']
export type GithubDiscoveryEntry = components['schemas']['GithubDiscoveryEntryResponse']
export type GithubSearchRuleInput = components['schemas']['GithubSearchRuleRequest']
export type GithubSearchPreview = {
  id: string
  status: string
  errorCode?: string | null
  retryAt?: string | null
  criteria: { selectors: Array<{ kind: string; value: string; priority: string }> }
  searchedUntil: string
  result?: { selectors: Array<{
    kind: string; value: string; priority: string; totalCount: number
    incompleteResults: boolean; limitReached: boolean
    samples: Array<{ repositoryId: number; owner: string; name: string }>
  }> } | null
  createdAt: string
  updatedAt: string
}
export type GithubCredential = components['schemas']['GithubCredentialResponse']
export type GithubSourceIgnore = components['schemas']['GithubSourceIgnoreResponse']
export type GithubSourceRescan = components['schemas']['GithubSourceRescanResponse']
export type GithubSyncTrust = components['schemas']['GithubSyncTrustResponse']
export type GithubSyncTrustInput = components['schemas']['GithubSyncTrustGrantRequest']
export type GithubSyncManualBinding = components['schemas']['GithubSyncManualBindingResponse']

export type GithubDeepDiscoveryConfiguration = components['schemas']['GithubDeepDiscoveryConfigurationResponse']
export type GithubDeepDiscoveryConfigurationInput = components['schemas']['GithubDeepDiscoveryConfigurationRequest']
export type GithubDeepDiscoverySummary = components['schemas']['GithubDeepDiscoverySummary']
export type GithubDeepDiscoveryProgress = components['schemas']['GithubDeepDiscoveryProgress']
export type GithubDeepDiscoveryRepository = components['schemas']['GithubDeepDiscoveryRepositorySummary']
export type GithubDeepDiscoveryRepositoryDetail = components['schemas']['GithubDeepDiscoveryRepositoryDetail']
export type GithubDeepDiscoveryProvenance = components['schemas']['GithubDeepDiscoveryProvenance']
export type GithubDeepDiscoveryPathResult = components['schemas']['GithubDeepDiscoveryPathResult']
export type GithubDeepDiscoveryWait = components['schemas']['GithubDeepDiscoveryWait']
export type GithubDeepDiscoveryRepositoryPage = components['schemas']['DiscoveryPageGithubDeepDiscoveryRepositorySummary']
export type GithubDeepDiscoveryProvenancePage = components['schemas']['DiscoveryPageGithubDeepDiscoveryProvenance']
export type GithubDeepDiscoveryPathPage = components['schemas']['DiscoveryPageGithubDeepDiscoveryPathResult']
export type GithubDeepDiscoveryRepositoryQuery = NonNullable<paths['/api/v1/admin/github-sync/deep-discovery/repositories']['get']['parameters']['query']>

export const githubDeepDiscoveryApi = {
  async configuration(signal?: AbortSignal): Promise<GithubDeepDiscoveryConfiguration> {
    const result = await client.GET('/api/v1/admin/github-sync/deep-discovery/configuration', {
      headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubDeepDiscoveryConfiguration>(result.data, result.error, result.response)
  },
  async updateConfiguration(body: GithubDeepDiscoveryConfigurationInput): Promise<GithubDeepDiscoveryConfiguration> {
    const result = await client.PUT('/api/v1/admin/github-sync/deep-discovery/configuration', {
      body, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDeepDiscoveryConfiguration>(result.data, result.error, result.response)
  },
  async summary(from: string, until: string, signal?: AbortSignal): Promise<GithubDeepDiscoverySummary> {
    const result = await client.GET('/api/v1/admin/github-sync/deep-discovery/summary', {
      params: { query: { from, until } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubDeepDiscoverySummary>(result.data, result.error, result.response)
  },
  async progress(signal?: AbortSignal): Promise<GithubDeepDiscoveryProgress> {
    const result = await client.GET('/api/v1/admin/github-sync/deep-discovery/progress', {
      headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubDeepDiscoveryProgress>(result.data, result.error, result.response)
  },
  async repositories(query: GithubDeepDiscoveryRepositoryQuery, signal?: AbortSignal): Promise<GithubDeepDiscoveryRepositoryPage> {
    const result = await client.GET('/api/v1/admin/github-sync/deep-discovery/repositories', {
      params: { query }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubDeepDiscoveryRepositoryPage>(result.data, result.error, result.response)
  },
  async repository(repositoryId: number, signal?: AbortSignal): Promise<GithubDeepDiscoveryRepositoryDetail> {
    const result = await client.GET('/api/v1/admin/github-sync/deep-discovery/repositories/{repositoryId}', {
      params: { path: { repositoryId } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubDeepDiscoveryRepositoryDetail>(result.data, result.error, result.response)
  },
  async provenance(repositoryId: number, page: number, asOf?: string, signal?: AbortSignal): Promise<GithubDeepDiscoveryProvenancePage> {
    const result = await client.GET('/api/v1/admin/github-sync/deep-discovery/repositories/{repositoryId}/provenance', {
      params: { path: { repositoryId }, query: { page, size: 20, asOf } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubDeepDiscoveryProvenancePage>(result.data, result.error, result.response)
  },
  async paths(repositoryId: number, page: number, asOf?: string, signal?: AbortSignal): Promise<GithubDeepDiscoveryPathPage> {
    const result = await client.GET('/api/v1/admin/github-sync/deep-discovery/repositories/{repositoryId}/paths', {
      params: { path: { repositoryId }, query: { page, size: 20, asOf } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubDeepDiscoveryPathPage>(result.data, result.error, result.response)
  },
}

export const githubSyncAdminApi = {
  async platformControl(signal?: AbortSignal): Promise<GithubPlatformControl> {
    const result = await client.GET('/api/v1/admin/github-sync/platform-control', {
      headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubPlatformControl>(result.data, result.error, result.response)
  },
  async updatePlatformControl(body: GithubPlatformControlUpdateInput): Promise<GithubPlatformControl> {
    const result = await client.PUT('/api/v1/admin/github-sync/platform-control', {
      body, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubPlatformControl>(result.data, result.error, result.response)
  },
  async repositories(query: GithubSyncRepositoryQuery, signal?: AbortSignal): Promise<GithubSyncRepositoryPage> {
    const result = await client.GET('/api/v1/admin/github-sync/repositories', {
      params: { query }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncRepositoryPage>(result.data, result.error, result.response)
  },
  async repository(repositoryId: number, signal?: AbortSignal): Promise<GithubSyncRepositoryDetail> {
    const result = await client.GET('/api/v1/admin/github-sync/repositories/{repositoryId}', {
      params: { path: { repositoryId } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncRepositoryDetail>(result.data, result.error, result.response)
  },
  async repositoryOrigins(repositoryId: number, page: number, size: number, asOf?: string, signal?: AbortSignal): Promise<GithubSyncRepositoryOriginPage> {
    const result = await client.GET('/api/v1/admin/github-sync/repositories/{repositoryId}/origins', {
      params: { path: { repositoryId }, query: { page, size, asOf } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncRepositoryOriginPage>(result.data, result.error, result.response)
  },
  async repositoryPaths(repositoryId: number, page: number, size: number, asOf?: string, signal?: AbortSignal): Promise<GithubSyncRepositoryPathPage> {
    const result = await client.GET('/api/v1/admin/github-sync/repositories/{repositoryId}/paths', {
      params: { path: { repositoryId }, query: { page, size, asOf } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncRepositoryPathPage>(result.data, result.error, result.response)
  },
  async workerStatus(signal?: AbortSignal): Promise<GithubSyncWorkerStatus> {
    const result = await client.GET('/api/v1/admin/github-sync/worker-status', {
      headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncWorkerStatus>(result.data, result.error, result.response)
  },
  async schedulePolicy(signal?: AbortSignal): Promise<GithubSyncSchedulePolicy> {
    const result = await client.GET('/api/v1/admin/github-sync/schedule-policy', {
      headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncSchedulePolicy>(result.data, result.error, result.response)
  },
  async updateSchedulePolicy(body: GithubSyncSchedulePolicyInput): Promise<GithubSyncSchedulePolicy> {
    const result = await client.PUT('/api/v1/admin/github-sync/schedule-policy', {
      body, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSyncSchedulePolicy>(result.data, result.error, result.response)
  },
  async rescan(sourceId: number): Promise<GithubSourceRescan> {
    const result = await client.POST('/api/v1/admin/github-sync/sources/{sourceId}/rescan', {
      params: { path: { sourceId } }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSourceRescan>(result.data, result.error, result.response)
  },
  async retryRejectedSkill(sourceId: number, skillPath: string): Promise<GithubSourceRescan> {
    return fetchJson<GithubSourceRescan>(`/api/v1/admin/github-sync/sources/${sourceId}/retry-rejected-skill`, {
      method: 'POST', headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ skillPath }),
    })
  },
  async sources(page: number, size: number, signal?: AbortSignal): Promise<GithubSyncPage<GithubSyncSource>> {
    const result = await client.GET('/api/v1/admin/github-sync/sources', {
      params: { query: { page, size } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncPage<GithubSyncSource>>(result.data, result.error, result.response)
  },
  async runs(page: number, size: number, signal?: AbortSignal, kind?: GithubSyncRunQuery['kind'], status?: GithubSyncRunQuery['status']): Promise<GithubSyncPage<GithubSyncRun>> {
    const result = await client.GET('/api/v1/admin/github-sync/runs', {
      params: { query: { page, size, kind, status } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncPage<GithubSyncRun>>(result.data, result.error, result.response)
  },
  async runDetail(runId: string, signal?: AbortSignal): Promise<GithubSyncRunDetail> {
    const result = await client.GET('/api/v1/admin/github-sync/runs/{runId}', {
      params: { path: { runId } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncRunDetail>(result.data, result.error, result.response)
  },
  async runTasks(runId: string, page: number, size: number, signal?: AbortSignal): Promise<GithubSyncPage<GithubSyncRunTask>> {
    const result = await client.GET('/api/v1/admin/github-sync/runs/{runId}/tasks', {
      params: { path: { runId }, query: { page, size } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncPage<GithubSyncRunTask>>(result.data, result.error, result.response)
  },
  async runPaths(runId: string, page: number, size: number, signal?: AbortSignal): Promise<GithubSyncPage<GithubSyncRunPath>> {
    const result = await client.GET('/api/v1/admin/github-sync/runs/{runId}/paths', {
      params: { path: { runId }, query: { page, size } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncPage<GithubSyncRunPath>>(result.data, result.error, result.response)
  },
  async skillPaths(sourceId: number, page: number, size: number, signal?: AbortSignal): Promise<GithubSyncPage<GithubSyncSkillPath>> {
    const result = await client.GET('/api/v1/admin/github-sync/sources/{sourceId}/skills', {
      params: { path: { sourceId }, query: { page, size } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncPage<GithubSyncSkillPath>>(result.data, result.error, result.response)
  },
  async bindExistingSkill(ingestionId: string, skillId: number, reason: string): Promise<GithubSyncManualBinding> {
    const result = await client.POST('/api/v1/admin/github-sync/conflicts/{ingestionId}/bind-skill', {
      params: { path: { ingestionId } }, body: { skillId, reason }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSyncManualBinding>(result.data, result.error, result.response)
  },
  async ignorePatterns(sourceId: number): Promise<GithubSourceIgnore> {
    const result = await client.GET('/api/v1/admin/github-sync/sources/{sourceId}/ignore-patterns', {
      params: { path: { sourceId } }, headers: withRequestHeaders(),
    })
    return unwrapOpenApiResponse<GithubSourceIgnore>(result.data, result.error, result.response)
  },
  async updateIgnorePatterns(sourceId: number, ignorePatterns: string[]): Promise<GithubSourceIgnore> {
    const result = await client.PUT('/api/v1/admin/github-sync/sources/{sourceId}/ignore-patterns', {
      params: { path: { sourceId } }, body: { ignorePatterns }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSourceIgnore>(result.data, result.error, result.response)
  },
  async sourceTrust(sourceId: number, signal?: AbortSignal): Promise<GithubSyncTrust> {
    const result = await client.GET('/api/v1/admin/github-sync/sources/{sourceId}/trust', {
      params: { path: { sourceId } }, headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncTrust>(result.data, result.error, result.response)
  },
  async updateSourceTrust(sourceId: number, granted: boolean, reason?: string): Promise<GithubSyncTrust> {
    const result = await client.PUT('/api/v1/admin/github-sync/sources/{sourceId}/trust', {
      params: { path: { sourceId } }, body: { granted, reason }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSyncTrust>(result.data, result.error, result.response)
  },
  async admissionPolicy(signal?: AbortSignal): Promise<GithubSyncAdmissionPolicy> {
    const result = await client.GET('/api/v1/admin/github-sync/admission-policy', {
      headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubSyncAdmissionPolicy>(result.data, result.error, result.response)
  },
  async updateAdmissionPolicy(body: GithubSyncAdmissionPolicyInput): Promise<GithubSyncAdmissionPolicy> {
    const result = await client.PUT('/api/v1/admin/github-sync/admission-policy', {
      body, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSyncAdmissionPolicy>(result.data, result.error, result.response)
  },
  async discoveryEntries(signal?: AbortSignal): Promise<GithubDiscoveryEntry[]> {
    const result = await client.GET('/api/v1/admin/github-sync/discovery-entries', {
      headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry[]>(result.data, result.error, result.response)
  },
  async addRepository(ownerLogin: string, repositoryName: string): Promise<GithubDiscoveryEntry> {
    const result = await client.POST('/api/v1/admin/github-sync/discovery-entries/curated-repositories', {
      body: { ownerLogin, repositoryName }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry>(result.data, result.error, result.response)
  },
  async addOwner(ownerLogin: string, targetHours?: number): Promise<GithubDiscoveryEntry> {
    const result = await client.POST('/api/v1/admin/github-sync/discovery-entries/curated-owners', {
      body: { ownerLogin, targetHours }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry>(result.data, result.error, result.response)
  },
  async addSearchRule(body: GithubSearchRuleInput): Promise<GithubDiscoveryEntry> {
    const result = await client.POST('/api/v1/admin/github-sync/discovery-entries/search-rules', {
      body, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry>(result.data, result.error, result.response)
  },
  async previewSearchRule(body: GithubSearchRuleInput): Promise<GithubSearchPreview> {
    const result = await client.POST('/api/v1/admin/github-sync/discovery-entries/search-rules/preview', {
      body, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSearchPreview>(result.data, result.error, result.response)
  },
  async searchRulePreview(id: string): Promise<GithubSearchPreview> {
    const result = await client.GET('/api/v1/admin/github-sync/discovery-entries/search-rules/previews/{id}', {
      params: { path: { id } }, headers: withRequestHeaders(),
    })
    return unwrapOpenApiResponse<GithubSearchPreview>(result.data, result.error, result.response)
  },
  async updateSearchRule(id: string, body: GithubSearchRuleInput): Promise<GithubDiscoveryEntry> {
    const result = await client.PUT('/api/v1/admin/github-sync/discovery-entries/search-rules/{id}', {
      params: { path: { id } }, body, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry>(result.data, result.error, result.response)
  },
  async setDiscoveryEnabled(id: string, enabled: boolean): Promise<GithubDiscoveryEntry> {
    const result = await client.PUT('/api/v1/admin/github-sync/discovery-entries/{id}/enabled', {
      params: { path: { id } }, body: { enabled }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry>(result.data, result.error, result.response)
  },
  async credentials(signal?: AbortSignal): Promise<GithubCredential[]> {
    const result = await client.GET('/api/v1/admin/github-sync/credentials', {
      headers: withRequestHeaders(), signal,
    })
    return unwrapOpenApiResponse<GithubCredential[]>(result.data, result.error, result.response)
  },
  async createCredential(label: string, token: string): Promise<GithubCredential> {
    const result = await client.POST('/api/v1/admin/github-sync/credentials', {
      body: { label, token }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubCredential>(result.data, result.error, result.response)
  },
  async replaceCredential(id: string, label: string, token: string): Promise<GithubCredential> {
    const result = await client.PUT('/api/v1/admin/github-sync/credentials/{id}', {
      params: { path: { id } }, body: { label, token }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubCredential>(result.data, result.error, result.response)
  },
  async setCredentialEnabled(id: string, enabled: boolean): Promise<GithubCredential> {
    const result = await client.PUT('/api/v1/admin/github-sync/credentials/{id}/enabled', {
      params: { path: { id } }, body: { enabled }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubCredential>(result.data, result.error, result.response)
  },
}

export const githubTeamSourcesApi = {
  async rescan(namespaceSlug: string, sourceId: number): Promise<GithubSourceRescan> {
    const result = await client.POST('/api/v1/namespaces/{namespaceSlug}/github-sources/resolved/{sourceId}/rescan', {
      params: { path: { namespaceSlug, sourceId } }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSourceRescan>(result.data, result.error, result.response)
  },
  async retryRejectedSkill(namespaceSlug: string, sourceId: number, skillPath: string): Promise<GithubSourceRescan> {
    return fetchJson<GithubSourceRescan>(`/api/v1/namespaces/${encodeURIComponent(namespaceSlug)}/github-sources/resolved/${sourceId}/retry-rejected-skill`, {
      method: 'POST', headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ skillPath }),
    })
  },
  async entries(namespaceSlug: string): Promise<GithubDiscoveryEntry[]> {
    const result = await client.GET('/api/v1/namespaces/{namespaceSlug}/github-sources', {
      params: { path: { namespaceSlug } }, headers: withRequestHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry[]>(result.data, result.error, result.response)
  },
  async resolved(namespaceSlug: string, page: number, size: number): Promise<GithubSyncPage<GithubSyncSource>> {
    const result = await client.GET('/api/v1/namespaces/{namespaceSlug}/github-sources/resolved', {
      params: { path: { namespaceSlug }, query: { page, size } }, headers: withRequestHeaders(),
    })
    return unwrapOpenApiResponse<GithubSyncPage<GithubSyncSource>>(result.data, result.error, result.response)
  },
  async runs(namespaceSlug: string, page: number, size: number): Promise<GithubSyncPage<GithubSyncRun>> {
    const result = await client.GET('/api/v1/namespaces/{namespaceSlug}/github-sources/runs', {
      params: { path: { namespaceSlug }, query: { page, size } }, headers: withRequestHeaders(),
    })
    return unwrapOpenApiResponse<GithubSyncPage<GithubSyncRun>>(result.data, result.error, result.response)
  },
  async skillPaths(namespaceSlug: string, sourceId: number, page: number, size: number): Promise<GithubSyncPage<GithubSyncSkillPath>> {
    const result = await client.GET('/api/v1/namespaces/{namespaceSlug}/github-sources/resolved/{sourceId}/skills', {
      params: { path: { namespaceSlug, sourceId }, query: { page, size } }, headers: withRequestHeaders(),
    })
    return unwrapOpenApiResponse<GithubSyncPage<GithubSyncSkillPath>>(result.data, result.error, result.response)
  },
  async bindExistingSkill(namespaceSlug: string, ingestionId: string, skillId: number, reason: string): Promise<GithubSyncManualBinding> {
    const result = await client.POST('/api/v1/namespaces/{namespaceSlug}/github-sources/conflicts/{ingestionId}/bind-skill', {
      params: { path: { namespaceSlug, ingestionId } }, body: { skillId, reason },
      headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSyncManualBinding>(result.data, result.error, result.response)
  },
  async ignorePatterns(namespaceSlug: string, sourceId: number): Promise<GithubSourceIgnore> {
    const result = await client.GET('/api/v1/namespaces/{namespaceSlug}/github-sources/resolved/{sourceId}/ignore-patterns', {
      params: { path: { namespaceSlug, sourceId } }, headers: withRequestHeaders(),
    })
    return unwrapOpenApiResponse<GithubSourceIgnore>(result.data, result.error, result.response)
  },
  async updateIgnorePatterns(namespaceSlug: string, sourceId: number, ignorePatterns: string[]): Promise<GithubSourceIgnore> {
    const result = await client.PUT('/api/v1/namespaces/{namespaceSlug}/github-sources/resolved/{sourceId}/ignore-patterns', {
      params: { path: { namespaceSlug, sourceId } }, body: { ignorePatterns }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubSourceIgnore>(result.data, result.error, result.response)
  },
  async create(namespaceSlug: string, ownerLogin: string, repositoryName: string, visibility: string): Promise<GithubDiscoveryEntry> {
    const result = await client.POST('/api/v1/namespaces/{namespaceSlug}/github-sources', {
      params: { path: { namespaceSlug } }, body: { ownerLogin, repositoryName, visibility },
      headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry>(result.data, result.error, result.response)
  },
  async setEnabled(namespaceSlug: string, entryId: string, enabled: boolean): Promise<GithubDiscoveryEntry> {
    const result = await client.PUT('/api/v1/namespaces/{namespaceSlug}/github-sources/{entryId}/enabled', {
      params: { path: { namespaceSlug, entryId } }, body: { enabled }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry>(result.data, result.error, result.response)
  },
  async setVisibility(namespaceSlug: string, entryId: string, visibility: string): Promise<GithubDiscoveryEntry> {
    const result = await client.PUT('/api/v1/namespaces/{namespaceSlug}/github-sources/{entryId}/visibility', {
      params: { path: { namespaceSlug, entryId } }, body: { visibility }, headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<GithubDiscoveryEntry>(result.data, result.error, result.response)
  },
}

export type SessionBootstrapRuntimeConfig = {
  enabled: boolean
  provider?: string
  auto: boolean
}

export type DirectAuthRuntimeConfig = {
  enabled: boolean
  provider?: string
}

export function getDirectAuthRuntimeConfig(): DirectAuthRuntimeConfig {
  const config = getRuntimeConfig()
  const provider = config.authDirectProvider?.trim()
  return {
    enabled: parseBooleanFlag(config.authDirectEnabled) && !!provider,
    provider: provider || undefined,
  }
}

export function getSessionBootstrapRuntimeConfig(): SessionBootstrapRuntimeConfig {
  const config = getRuntimeConfig()
  const provider = config.authSessionBootstrapProvider?.trim()
  return {
    enabled: parseBooleanFlag(config.authSessionBootstrapEnabled) && !!provider,
    provider: provider || undefined,
    auto: parseBooleanFlag(config.authSessionBootstrapAuto),
  }
}

export function getEnterpriseOidcRuntimeConfig(): { enabled: boolean } {
  return { enabled: parseBooleanFlag(getRuntimeConfig().authEnterpriseOidcEnabled) }
}

export function getEnterpriseLdapRuntimeConfig(): { enabled: boolean } {
  const runtime = getRuntimeConfig().authEnterpriseLdapEnabled
  const vite = import.meta.env.VITE_AUTH_ENTERPRISE_LDAP_ENABLED
  return { enabled: parseBooleanFlag(import.meta.env.DEV && vite !== undefined ? vite : runtime || vite) }
}

export function getEnterpriseCasRuntimeConfig(): { enabled: boolean } {
  const runtime = getRuntimeConfig().authEnterpriseCasEnabled
  const vite = import.meta.env.VITE_AUTH_ENTERPRISE_CAS_ENABLED
  return { enabled: parseBooleanFlag(import.meta.env.DEV && vite !== undefined ? vite : runtime || vite) }
}

export function getEnterpriseSamlRuntimeConfig(): { enabled: boolean } {
  const runtime = getRuntimeConfig().authEnterpriseSamlEnabled
  const vite = import.meta.env.VITE_AUTH_ENTERPRISE_SAML_ENABLED
  return { enabled: parseBooleanFlag(import.meta.env.DEV && vite !== undefined ? vite : runtime || vite) }
}

export function getEnterpriseGatewayRuntimeConfig(): { enabled: boolean } {
  const runtime = getRuntimeConfig().authEnterpriseGatewayEnabled
  const vite = import.meta.env.VITE_AUTH_ENTERPRISE_GATEWAY_ENABLED
  return { enabled: parseBooleanFlag(import.meta.env.DEV && vite !== undefined ? vite : runtime || vite) }
}

type ApiEnvelope<T> = {
  code: number
  msg: string
  data: T
  timestamp: string
  requestId: string
  errorCode?: string
}

type RequestWithTimeout = RequestInit & {
  timeoutMs?: number
}

function createRequestSignal(init?: RequestWithTimeout): { signal?: AbortSignal, cleanup: () => void } {
  if (!init?.timeoutMs && !init?.signal) {
    return { signal: init?.signal ?? undefined, cleanup: () => {} }
  }

  const controller = new AbortController()
  const timeoutId = init?.timeoutMs ? window.setTimeout(() => controller.abort('timeout'), init.timeoutMs) : undefined
  const abortListener = () => controller.abort()

  if (init?.signal) {
    if (init.signal.aborted) {
      controller.abort()
    } else {
      init.signal.addEventListener('abort', abortListener, { once: true })
    }
  }

  return {
    signal: controller.signal,
    cleanup: () => {
      if (timeoutId !== undefined) {
        window.clearTimeout(timeoutId)
      }
      init?.signal?.removeEventListener('abort', abortListener)
    },
  }
}

export async function fetchJson<T>(input: RequestInfo | URL, init?: RequestWithTimeout): Promise<T> {
  const { signal, cleanup } = createRequestSignal(init)
  let response: Response
  try {
    response = await fetch(withBaseUrl(input), {
      ...init,
      signal,
      headers: withRequestHeaders(init?.headers),
    })
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      throw new ApiError('error.request.timeout', 408)
    }
    throw new ApiError('apiError.networkError', 0)
  } finally {
    cleanup()
  }

  let json: ApiEnvelope<T> | null = null

  try {
    json = (await response.json()) as ApiEnvelope<T>
  } catch {
    if (!response.ok) {
      throw new ApiError(`HTTP ${response.status}`, response.status)
    }
    throw new ApiError('Invalid JSON response', response.status)
  }

  if (!response.ok || json.code !== 0) {
    throw new ApiError(json.msg || `HTTP ${response.status}`, response.status, json.msg, json.msg, json.errorCode, json.data, json.requestId)
  }

  return json.data
}

export async function fetchText(input: RequestInfo | URL, init?: RequestInit): Promise<string> {
  const response = await fetch(withBaseUrl(input), {
    ...init,
    headers: withRequestHeaders(init?.headers),
  })
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}`)
  }
  return response.text()
}

function withBaseUrl(input: RequestInfo | URL): RequestInfo | URL {
  const baseUrl = getApiBaseUrl()
  if (!baseUrl || typeof input !== 'string' || !input.startsWith('/')) {
    return input
  }
  return prependApiBaseUrl(baseUrl, input)
}

export function buildApiUrl(path: string): string {
  const baseUrl = getApiBaseUrl()
  if (!baseUrl) {
    return path
  }
  return prependApiBaseUrl(baseUrl, path)
}

function prependApiBaseUrl(baseUrl: string, path: string): string {
  const normalizedBaseUrl = trimTrailingSlash(baseUrl)
  const normalizedPath = path.startsWith('/') ? path : `/${path}`
  return `${normalizedBaseUrl}${normalizedPath}`
}

function trimTrailingSlash(value: string): string {
  if (value.length > 1 && value.endsWith('/')) {
    return value.slice(0, -1)
  }
  return value
}

export async function getCurrentUser(): Promise<User | null> {
  try {
    const user = await fetchJson<User>('/api/v1/auth/me')
    return {
      ...user,
      userId: user.userId ?? '',
      displayName: user.displayName ?? '',
      platformRoles: user.platformRoles ?? [],
    }
  } catch (error) {
    if (error instanceof ApiError && error.status === 401) {
      return null
    }
    throw error
  }
}

export type EnterpriseLoginConfirmation = components['schemas']['EnterpriseLoginConfirmationResponse']
export type EnterpriseLoginConfirmationAction = 'continue' | 'switch-account' | 'cancel'

type JsonRequest<Operation extends { requestBody: { content: { 'application/json': unknown } } }> =
  Operation['requestBody']['content']['application/json']
type EnvelopeData<Operation extends { responses: { 200: { content: { '*/*': { data?: unknown } } } } }> =
  NonNullable<Operation['responses'][200]['content']['*/*']['data']>
type EnterpriseLdapLogin = paths['/api/v1/auth/enterprise/ldap/{publicHandle}/login']['post']

export const authApi = {
  getMe: getCurrentUser,

  getLocalCapabilities(): Promise<LocalAuthCapabilities> {
    return fetchJson<LocalAuthCapabilities>('/api/v1/auth/local/capabilities')
  },

  async getProviders(returnTo?: string): Promise<OAuthProvider[]> {
    const params = returnTo ? `?returnTo=${encodeURIComponent(returnTo)}` : ''
    const providers = await fetchJson<OAuthProvider[]>(`/api/v1/auth/providers${params}`)
    return providers
      .filter((provider) => provider.id && provider.name && provider.authorizationUrl)
      .map((provider) => ({
        ...provider,
        id: provider.id!,
        name: provider.name!,
        authorizationUrl: provider.authorizationUrl!,
      }))
  },

  async getMethods(returnTo?: string): Promise<AuthMethod[]> {
    const query = returnTo ? `?returnTo=${encodeURIComponent(returnTo)}` : ''
    const methods = await fetchJson<AuthMethod[]>(`/api/v1/auth/methods${query}`)
    return methods
      .filter((method) => method.id && method.methodType && method.provider && method.displayName && method.actionUrl)
      .map((method) => ({
        ...method,
        id: method.id,
        methodType: method.methodType,
        provider: method.provider,
        displayName: method.displayName,
        actionUrl: method.actionUrl,
      }))
  },

  async discoverEnterprise(body: components['schemas']['EnterpriseLoginDiscoveryRequest'], signal: AbortSignal): Promise<EnterpriseLoginDiscovery> {
    const { data, error, response } = await client.POST('/api/v1/auth/enterprise/discovery', {
      body, signal, cache: 'no-store', headers: withRequestHeaders(),
    })
    if (response.status === 429) {
      const seconds = Number(response.headers.get('Retry-After'))
      throw Object.assign(new ApiError('error.rateLimit.exceeded', 429), {
        retryAfterSeconds: Number.isSafeInteger(seconds) && seconds > 0 ? seconds : undefined,
      })
    }
    return unwrapOpenApiResponse<EnterpriseLoginDiscovery>(data, error, response)
  },

  loginEnterpriseLdap(publicHandle: string, request: JsonRequest<EnterpriseLdapLogin>, signal: AbortSignal) {
    return postEnterpriseCredentials<EnvelopeData<EnterpriseLdapLogin>>(
      `/api/v1/auth/enterprise/ldap/${encodeURIComponent(publicHandle)}/login`, request, signal,
    )
  },

  getEnterpriseLoginConfirmation(attempt: string, signal?: AbortSignal): Promise<EnterpriseLoginConfirmation> {
    return fetchJson<EnterpriseLoginConfirmation>(
      `/api/v1/auth/enterprise/confirmation/${encodeURIComponent(attempt)}`,
      { signal, cache: 'no-store' },
    )
  },

  async completeEnterpriseLoginConfirmation(attempt: string, action: EnterpriseLoginConfirmationAction) {
    return fetchJson<components['schemas']['EnterpriseLoginConfirmationActionResponse']>(
      `/api/v1/auth/enterprise/confirmation/${encodeURIComponent(attempt)}/${action}`,
      { method: 'POST', headers: await ensureCsrfHeaders(), cache: 'no-store' },
    )
  },

  async localLogin(request: LocalLoginRequest): Promise<User> {
    return fetchJson<User>('/api/v1/auth/local/login', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async localRegister(request: LocalRegisterRequest): Promise<User> {
    return fetchJson<User>('/api/v1/auth/local/register', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async changePassword(request: ChangePasswordRequest): Promise<void> {
    await fetchJson<void>('/api/v1/auth/local/change-password', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async requestPasswordReset(request: PasswordResetRequest): Promise<void> {
    await fetchJson<void>('/api/v1/auth/local/password-reset/request', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async confirmPasswordReset(request: PasswordResetConfirmRequest): Promise<void> {
    await fetchJson<void>('/api/v1/auth/local/password-reset/confirm', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async logout(): Promise<void> {
    const response = await fetch(buildApiUrl('/api/v1/auth/logout'), {
      method: 'POST',
      headers: withCsrf(),
    })
    if (response.status !== 200 && response.status !== 204) {
      throw new Error(`HTTP ${response.status}`)
    }
  },

  async bootstrapSession(provider: string): Promise<User> {
    return fetchJson<User>('/api/v1/auth/session/bootstrap', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ provider }),
    })
  },

  async directLogin(provider: string, request: LocalLoginRequest): Promise<User> {
    return fetchJson<User>('/api/v1/auth/direct/login', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({
        provider,
        username: request.username,
        password: request.password,
      }),
    })
  },
}

export const systemConfigApi = {
  getAvatarReview(): Promise<AvatarReviewSettings> {
    return fetchJson<AvatarReviewSettings>('/api/v1/admin/system-config/avatar-review')
  },

  updateAvatarReview(request: Pick<AvatarReviewSettings, 'machineEnabled' | 'manualEnabled' | 'version'>): Promise<AvatarReviewSettings> {
    return fetchJson<AvatarReviewSettings>('/api/v1/admin/system-config/avatar-review', {
      method: 'PUT',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(request),
    })
  },
  getLocalAuth(): Promise<SystemAuthSettings> {
    return fetchJson<SystemAuthSettings>('/api/v1/admin/system-config/auth/local')
  },

  updateLocalAuth(request: Pick<SystemAuthSettings, 'passwordLoginEnabled' | 'selfRegistrationEnabled' | 'version'>): Promise<SystemAuthSettings> {
    return fetchJson<SystemAuthSettings>('/api/v1/admin/system-config/auth/local', {
      method: 'PUT',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(request),
    })
  },

  listRoles(): Promise<PlatformRole[]> {
    return fetchJson<PlatformRole[]>('/api/v1/admin/system-config/roles')
  },

  listRoleGrants(): Promise<ExternalRoleGrantRule[]> {
    return fetchJson<ExternalRoleGrantRule[]>('/api/v1/admin/system-config/role-grants')
  },

  createRoleGrant(request: { providerCode: string; email: string; roleCode: string }): Promise<ExternalRoleGrantRule> {
    return fetchJson<ExternalRoleGrantRule>('/api/v1/admin/system-config/role-grants', {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(request),
    })
  },

  updateRoleGrant(id: number, request: { roleCode: string; version: number }): Promise<ExternalRoleGrantRule> {
    return fetchJson<ExternalRoleGrantRule>(`/api/v1/admin/system-config/role-grants/${id}`, {
      method: 'PUT',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(request),
    })
  },

  disableRoleGrant(id: number, version: number): Promise<ExternalRoleGrantRule> {
    return fetchJson<ExternalRoleGrantRule>(`/api/v1/admin/system-config/role-grants/${id}?version=${version}`, {
      method: 'DELETE',
      headers: getCsrfHeaders(),
    })
  },
}

function avatarPath(namespace: string, slug: string): string {
  return `/api/v1/skills/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/avatar`
}

export const skillAvatarApi = {
  stage(file: Blob): Promise<components['schemas']['SkillAvatarUploadResponse']> {
    const body = new FormData()
    body.append('file', file, 'avatar.png')
    return fetchJson(`${WEB_API_PREFIX}/skills/avatar-uploads`, {
      method: 'POST', headers: getCsrfHeaders(), body,
    })
  },
  submit(namespace: string, slug: string, uploadId: string): Promise<SkillAvatarStatus> {
    return fetchJson(`${WEB_API_PREFIX}/skills/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/avatar`, {
      method: 'POST', headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ uploadId }),
    })
  },
  status(namespace: string, slug: string): Promise<SkillAvatarStatus> {
    return fetchJson<SkillAvatarStatus>(`${avatarPath(namespace, slug)}/status`)
  },
  upload(namespace: string, slug: string, file: Blob): Promise<SkillAvatarStatus> {
    const body = new FormData()
    body.append('file', file, 'avatar.png')
    return fetchJson<SkillAvatarStatus>(avatarPath(namespace, slug), {
      method: 'POST', headers: getCsrfHeaders(), body,
    })
  },
  delete(namespace: string, slug: string): Promise<void> {
    return fetchJson<void>(avatarPath(namespace, slug), { method: 'DELETE', headers: getCsrfHeaders() })
  },
  appeal(namespace: string, slug: string, candidateId: number): Promise<SkillAvatarStatus> {
    return fetchJson<SkillAvatarStatus>(`${avatarPath(namespace, slug)}/candidates/${candidateId}/appeal`, {
      method: 'POST', headers: getCsrfHeaders(),
    })
  },
  retry(namespace: string, slug: string, candidateId: number): Promise<SkillAvatarStatus> {
    return fetchJson<SkillAvatarStatus>(`${avatarPath(namespace, slug)}/candidates/${candidateId}/retry`, {
      method: 'POST', headers: getCsrfHeaders(),
    })
  },
  queue(): Promise<SkillAvatarStatus[]> {
    return fetchJson<SkillAvatarStatus[]>('/api/v1/skills/avatar-review/queue')
  },
  decide(namespace: string, slug: string, candidateId: number, approved: boolean, reason: string): Promise<SkillAvatarStatus> {
    return fetchJson<SkillAvatarStatus>(`${avatarPath(namespace, slug)}/candidates/${candidateId}/decision`, {
      method: 'POST', headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ approved, reason }),
    })
  },
  takedown(namespace: string, slug: string, reason: string): Promise<void> {
    return fetchJson<void>(`${avatarPath(namespace, slug)}/takedown`, {
      method: 'POST', headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ reason }),
    })
  },
}

export const accountApi = {
  async getMergeOverview(signal?: AbortSignal) {
    return fetchJson<components['schemas']['AccountMergeOverviewResponse']>('/api/v1/account/merge/overview', { signal })
  },

  async initiateMerge(request: MergeInitiateRequest): Promise<MergeInitiateResponse> {
    return fetchJson<MergeInitiateResponse>('/api/v1/account/merge/initiate', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async getMergeApprovalDetails(mergeRequestId: number): Promise<MergeApprovalDetails> {
    return fetchJson<MergeApprovalDetails>(`/api/v1/account/merge/requests/${mergeRequestId}`)
  },

  async verifyMerge(request: MergeVerifyRequest): Promise<void> {
    await fetchJson<void>('/api/v1/account/merge/verify', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async cancelMerge(request: MergeConfirmRequest): Promise<void> {
    await fetchJson<void>('/api/v1/account/merge/cancel', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async confirmMerge(request: MergeConfirmRequest): Promise<void> {
    await fetchJson<void>('/api/v1/account/merge/confirm', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },
}

export const skillLifecycleApi = {
  async getVisibility(namespace: string, slug: string) {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    return fetchJson<components['schemas']['Result']>(
      `${WEB_API_PREFIX}/skills/${encodeURIComponent(cleanNamespace)}/${encodeURIComponent(slug)}/visibility`)
  },
  async changeVisibility(namespace: string, slug: string, visibility: 'PUBLIC' | 'NAMESPACE_ONLY' | 'PRIVATE') {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    return fetchJson<components['schemas']['Result']>(
      `${WEB_API_PREFIX}/skills/${encodeURIComponent(cleanNamespace)}/${encodeURIComponent(slug)}/visibility`, {
        method: 'POST', headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ visibility }),
      })
  },
  async archiveSkill(namespace: string, slug: string, reason?: string): Promise<void> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/archive`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(reason?.trim() ? { reason: reason.trim() } : {}),
    })
  },

  async unarchiveSkill(namespace: string, slug: string): Promise<void> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/unarchive`, {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },

  async deleteSkill(namespace: string, slug: string, ownerId?: string): Promise<SkillDeleteResult> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    const params = ownerId ? `?ownerId=${encodeURIComponent(ownerId)}` : ''
    return fetchJson<SkillDeleteResult>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}${params}`, {
      method: 'DELETE',
      headers: await ensureCsrfHeaders(),
    })
  },

  async deleteVersion(namespace: string, slug: string, version: string): Promise<void> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}`, {
      method: 'DELETE',
      headers: await ensureCsrfHeaders(),
    })
  },

  async withdrawReview(namespace: string, slug: string, version: string): Promise<void> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/withdraw-review`, {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },

  async rereleaseVersion(namespace: string, slug: string, version: string, targetVersion: string, confirmWarnings = false): Promise<void> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/rerelease`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ targetVersion, confirmWarnings }),
    })
  },

  /**
   * Submit an UPLOADED version for review.
   * Transitions version status from UPLOADED to PENDING_REVIEW.
   */
  async submitForReview(namespace: string, slug: string, version: string, targetVisibility: 'PUBLIC' | 'NAMESPACE_ONLY'): Promise<void> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/submit-review`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ version, targetVisibility }),
    })
  },

  /**
   * Confirm publish for a PRIVATE skill version.
   * Transitions version status from UPLOADED to PUBLISHED without review.
   */
  async confirmPublish(namespace: string, slug: string, version: string): Promise<void> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/confirm-publish`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ version }),
    })
  },
}

function normalizeNamespaceSlug(namespace: string): string {
  return namespace.startsWith('@') ? namespace.slice(1) : namespace
}

export const labelApi = {
  async listVisible(): Promise<LabelItem[]> {
    return fetchJson<LabelItem[]>(`${WEB_API_PREFIX}/labels`)
  },

  async listSkillLabels(namespace: string, slug: string): Promise<LabelItem[]> {
    const cleanNamespace = normalizeNamespaceSlug(namespace)
    return fetchJson<LabelItem[]>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/labels`)
  },

  async attachSkillLabel(namespace: string, slug: string, labelSlug: string): Promise<LabelItem> {
    const cleanNamespace = normalizeNamespaceSlug(namespace)
    return fetchJson<LabelItem>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/labels/${encodeURIComponent(labelSlug)}`, {
      method: 'PUT',
      headers: await ensureCsrfHeaders(),
    })
  },

  async detachSkillLabel(namespace: string, slug: string, labelSlug: string): Promise<void> {
    const cleanNamespace = normalizeNamespaceSlug(namespace)
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/labels/${encodeURIComponent(labelSlug)}`, {
      method: 'DELETE',
      headers: await ensureCsrfHeaders(),
    })
  },

  async listSuiteLabels(namespace: string, slug: string): Promise<LabelItem[]> {
    const cleanNamespace = normalizeNamespaceSlug(namespace)
    return fetchJson<LabelItem[]>(`${WEB_API_PREFIX}/suites/${cleanNamespace}/${encodeURIComponent(slug)}/labels`)
  },

  async attachSuiteLabel(namespace: string, slug: string, labelSlug: string): Promise<LabelItem> {
    const cleanNamespace = normalizeNamespaceSlug(namespace)
    return fetchJson<LabelItem>(`${WEB_API_PREFIX}/suites/${cleanNamespace}/${encodeURIComponent(slug)}/labels/${encodeURIComponent(labelSlug)}`, {
      method: 'PUT',
      headers: await ensureCsrfHeaders(),
    })
  },

  async detachSuiteLabel(namespace: string, slug: string, labelSlug: string): Promise<void> {
    const cleanNamespace = normalizeNamespaceSlug(namespace)
    await fetchJson<void>(`${WEB_API_PREFIX}/suites/${cleanNamespace}/${encodeURIComponent(slug)}/labels/${encodeURIComponent(labelSlug)}`, {
      method: 'DELETE',
      headers: await ensureCsrfHeaders(),
    })
  },

  async listAdminDefinitions(): Promise<LabelDefinition[]> {
    return fetchJson<LabelDefinition[]>('/api/v1/admin/labels')
  },

  async createAdminDefinition(request: AdminLabelInput): Promise<LabelDefinition> {
    return fetchJson<LabelDefinition>('/api/v1/admin/labels', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({
        slug: request.slug.trim(),
        type: request.type,
        visibleInFilter: request.visibleInFilter,
        sortOrder: request.sortOrder,
        translations: request.translations.map((translation) => ({
          locale: translation.locale.trim(),
          displayName: translation.displayName.trim(),
        })),
      }),
    })
  },

  async updateAdminDefinition(slug: string, request: Omit<AdminLabelInput, 'slug'>): Promise<LabelDefinition> {
    return fetchJson<LabelDefinition>(`/api/v1/admin/labels/${encodeURIComponent(slug)}`, {
      method: 'PUT',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({
        type: request.type,
        visibleInFilter: request.visibleInFilter,
        sortOrder: request.sortOrder,
        translations: request.translations.map((translation) => ({
          locale: translation.locale.trim(),
          displayName: translation.displayName.trim(),
        })),
      }),
    })
  },

  async deleteAdminDefinition(slug: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/labels/${encodeURIComponent(slug)}`, {
      method: 'DELETE',
      headers: await ensureCsrfHeaders(),
    })
  },

  async updateAdminSortOrder(items: Array<{ slug: string; sortOrder: number }>): Promise<LabelDefinition[]> {
    return fetchJson<LabelDefinition[]>('/api/v1/admin/labels/sort-order', {
      method: 'PUT',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ items }),
    })
  },
}

export type OrganizationSummary = components['schemas']['OrganizationSummaryResponse']
type DirectoryOrganizationPermissions = {
  canViewDirectoryConnections?: boolean
  canManageDirectoryConnections?: boolean
  canRotateDirectorySecrets?: boolean
}
export type OrganizationDetail = components['schemas']['OrganizationDetailResponse'] & {
  permissions?: components['schemas']['OrganizationPermissionsResponse'] & DirectoryOrganizationPermissions
}
export type OrganizationOnboardingOverviewResponse = components['schemas']['OrganizationOnboardingOverviewResponse']
export type OrganizationLoginPolicyResponse = components['schemas']['OrganizationLoginPolicyResponse']
export type OrganizationLoginPolicyUpdateRequest = components['schemas']['OrganizationLoginPolicyUpdateRequest']
export type OrganizationSetupLinkResponse = components['schemas']['OrganizationSetupLinkResponse']
export type OrganizationSetupLinkCreateRequest = components['schemas']['OrganizationSetupLinkCreateRequest']
export type EnterpriseSetupContextResponse = components['schemas']['EnterpriseSetupContextResponse']
export type EnterpriseSetupRedeemRequest = components['schemas']['EnterpriseSetupRedeemRequest']
export type OrganizationSetupLinkScope = 'DOMAINS' | 'LOGIN' | 'LOGIN_SECRETS' | 'DIRECTORY' | 'DIRECTORY_SECRETS'
export type OrganizationMember = components['schemas']['OrganizationMemberResponse']
export type OrganizationDirectoryEmployeeSummary = components['schemas']['OrganizationDirectoryEmployeeSummary']
export type OrganizationDirectoryEmployee = components['schemas']['OrganizationDirectoryEmployeeResponse']
export type OrganizationDirectoryEmployeeAccess = components['schemas']['OrganizationDirectoryEmployeeAccessResponse']

/**
 * What removing one member takes away (REQ-DEP-06). Counts are Skills in the namespace only;
 * public content stays public after removal.
 */
export interface DepartedSkill {
  skillId: number
  slug: string
  displayName: string | null
  namespaceSlug: string
  namespaceId: number
  ownershipType: string
  ownerId: string | null
  maintainerId: string | null
  visibility: string
  status: string
  hidden: boolean
}

/**
 * The ownership remediation list. Defined here rather than in the generated schema because the
 * OpenAPI types are regenerated from a running backend and must not be hand-edited.
 */
export interface DepartedSkillPage {
  items: DepartedSkill[]
  total: number
  page: number
  size: number
}

export interface MemberRemovalImpact {
  userId: string
  ownedSkills: number
  maintainedSkills: number
  losesInternalAccessImmediately: boolean
}

/**
 * One unfinished removal conversion and its item progress (REQ-DEP-09). While any item is pending,
 * the responsibility it recorded stays restricted.
 */
export interface SkillConversionItem {
  itemId: number
  skillId: number
  responsibility: string
  status: string
  recordedRevision: number
  failureReason: string | null
  processedAt: string | null
}

export interface SkillConversionProgress {
  conversionId: number
  removedUserId: string
  operatorId: string
  reason: string | null
  status: string
  createdAt: string
  pendingItems: number
  items: SkillConversionItem[]
}
export type OrganizationRole = components['schemas']['OrganizationRoleGrantRequest']['role']
export type OrganizationRoleBinding = components['schemas']['OrganizationRoleBindingResponse']
type ConnectionSummary = components['schemas']['LoginConnectionSummaryResponse']
type ConnectionManagement = components['schemas']['LoginConnectionManagementResponse']
export type OrganizationLoginConnection = components['schemas']['LoginConnectionResponse']
export type OrganizationDirectoryConnection = {
  id: string
  organizationId: string
  protocol: string
  status: string
  secretVersion: number
  tokenHint: string
  scimBaseUrl: string
  createdAt: string
  updatedAt: string
  bootstrapToken?: string | null
}
type ConnectionDraft = components['schemas']['LoginConnectionCreateRequest']
type ConnectionRevision = components['schemas']['LoginConnectionRevisionCreateRequest']
type ConnectionCredential = components['schemas']['LoginConnectionSecretRequest']
type ConnectionProbe = components['schemas']['LoginConnectionTestResponse']
type ConnectionConfirmation = components['schemas']['ConfirmedConnectionActionRequest']

type LdapCreate = paths['/api/v1/organizations/{organizationId}/login-connections/ldap']['post']
type LdapRevisions = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-revisions']
type LdapEmployeeCheck = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/revisions/{revisionId}/ldap-employee-check']['post']
export type LdapConnectionConfiguration = NonNullable<JsonRequest<LdapCreate>['configuration']>

type CasCreate = paths['/api/v1/organizations/{organizationId}/login-connections/cas']['post']
type CasRevisions = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/cas-revisions']
export type CasConnectionConfiguration = NonNullable<JsonRequest<CasCreate>['configuration']>
type CasRegistrations = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/cas-registrations']
type CasRegistrationCandidates = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/cas-registrations/candidates']['get']
type GatewayCreate = paths['/api/v1/organizations/{organizationId}/login-connections/gateway']['post']
type GatewayRevisions = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/gateway-revisions']
export type GatewayConnectionConfiguration = NonNullable<JsonRequest<GatewayCreate>['configuration']>
type GatewayRegistrations = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/gateway-registrations']
type GatewayRegistrationCandidates = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/gateway-registrations/candidates']['get']
type GatewayTrial = paths['/api/v1/organizations/{organizationId}/gateway-connections/{connectionId}/trial']['post']
type FeishuCreate = paths['/api/v1/organizations/{organizationId}/login-connections/feishu']['post']
type FeishuRevisions = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/feishu-revisions']
type FeishuRegistrations = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/feishu-registrations']
type FeishuRegistrationCandidates = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/feishu-registrations/candidates']['get']
export type WorkplaceProvider = 'wecom'
type CorporateProvider = WorkplaceProvider
type WorkplaceCreate = paths['/api/v1/organizations/{organizationId}/login-connections/{provider}']['post']
type WorkplaceRevision = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/{provider}-revisions']['post']
type RegistrationRoute = 'feishu' | '{provider}'
type WorkplaceRegistrations = paths[`/api/v1/organizations/{organizationId}/login-connections/{connectionId}/${RegistrationRoute}-registrations`]
type WorkplaceCandidates = paths[`/api/v1/organizations/{organizationId}/login-connections/{connectionId}/${RegistrationRoute}-registrations/candidates`]['get']
export type FeishuConnectionConfiguration = components['schemas']['FeishuLoginConnectionSettings']
type DingtalkCreate = paths['/api/v1/organizations/{organizationId}/login-connections/dingtalk']['post']
type DingtalkRevisions = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/dingtalk-revisions']
type DingtalkRegistrations = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/dingtalk-registrations']
type DingtalkRegistrationCandidates = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/dingtalk-registrations/candidates']['get']
export type DingTalkConnectionConfiguration = components['schemas']['DingTalkLoginConnectionSettings']
type CasBindings = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/cas-bindings']['get']
type CasBindingRevoke = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/cas-bindings/{bindingId}/revoke']['post']
type CasLinkOptions = paths['/api/v1/organizations/{organizationId}/cas-self-link/options']['get']
type CasLinkPrepare = paths['/api/v1/organizations/{organizationId}/cas-self-link/{connectionId}/prepare']['post']

type LdapRegistrationBase = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-registrations']
type LdapRegistrationCandidates = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-registrations/candidates']['get']
type LdapRegistrationLookup = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-registrations/lookup']['post']
type LdapRegistrationConfirm = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-registrations/confirm']['post']

type LdapLinkOptions = paths['/api/v1/organizations/{organizationId}/ldap-link-options']['get']
type LdapLinkPrepare = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-link/prepare']['post']
type LdapBindings = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-bindings']['get']
type LdapBindingRevoke = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-bindings/{bindingId}/revoke']['post']
type LdapLinkConfirm = paths['/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-link/confirm']['post']

export const organizationOidcLinkApi = {
  options(organizationId: string, signal?: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationOidcLinkOptionsResponse']>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/oidc-link/options`,
      { cache: 'no-store', signal },
    )
  },
  async start(organizationId: string, publicHandle: string, password: string, signal: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationOidcLinkStartResponse']>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/oidc-link/start`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ publicHandle, password } satisfies components['schemas']['OrganizationOidcLinkStartRequest']),
        cache: 'no-store',
        signal,
      },
    )
  },
}

export const organizationFeishuLinkApi = {
  options(organizationId: string, signal?: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationOidcLinkOptionsResponse']>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/feishu-link/options`,
      { cache: 'no-store', signal },
    )
  },
  async oidcStart(organizationId: string, publicHandle: string, signal: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationOidcLinkStartResponse']>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/feishu-link/oidc/start`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ publicHandle } satisfies components['schemas']['OrganizationFeishuOidcLinkStartRequest']),
        cache: 'no-store',
        signal,
      },
    )
  },
  async start(organizationId: string, publicHandle: string, password: string, signal: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationOidcLinkStartResponse']>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/feishu-link/start`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ publicHandle, password } satisfies components['schemas']['OrganizationOidcLinkStartRequest']),
        cache: 'no-store',
        signal,
      },
    )
  },
}

export function workplaceLinkApi(provider: WorkplaceProvider) {
  return {
    options(organizationId: string, signal?: AbortSignal) {
      return fetchJson<components['schemas']['OrganizationOidcLinkOptionsResponse']>(
        `/api/v1/organizations/${encodeURIComponent(organizationId)}/${provider}-link/options`,
        { cache: 'no-store', signal },
      )
    },
    async oidcStart(organizationId: string, publicHandle: string, signal: AbortSignal) {
      return fetchJson<components['schemas']['OrganizationOidcLinkStartResponse']>(
        `/api/v1/organizations/${encodeURIComponent(organizationId)}/${provider}-link/oidc/start`, {
          method: 'POST',
          headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
          body: JSON.stringify({ publicHandle } satisfies components['schemas']['OrganizationFeishuOidcLinkStartRequest']),
          cache: 'no-store',
          signal,
        },
      )
    },
    async start(organizationId: string, publicHandle: string, password: string, signal: AbortSignal) {
      return fetchJson<components['schemas']['OrganizationOidcLinkStartResponse']>(
        `/api/v1/organizations/${encodeURIComponent(organizationId)}/${provider}-link/start`, {
          method: 'POST',
          headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
          body: JSON.stringify({ publicHandle, password } satisfies components['schemas']['OrganizationOidcLinkStartRequest']),
          cache: 'no-store',
          signal,
        },
      )
    },
  }
}

export const organizationDingtalkLinkApi = {
  options(organizationId: string, signal?: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationOidcLinkOptionsResponse']>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/dingtalk-link/options`,
      { cache: 'no-store', signal },
    )
  },
  async oidcStart(organizationId: string, publicHandle: string, signal: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationOidcLinkStartResponse']>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/dingtalk-link/oidc/start`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ publicHandle } satisfies components['schemas']['OrganizationDingTalkOidcLinkStartRequest']),
        cache: 'no-store',
        signal,
      },
    )
  },
  async start(organizationId: string, publicHandle: string, password: string, signal: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationOidcLinkStartResponse']>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/dingtalk-link/start`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ publicHandle, password } satisfies components['schemas']['OrganizationOidcLinkStartRequest']),
        cache: 'no-store',
        signal,
      },
    )
  },
}

export const organizationApi = {
  list(page = 0, size = 20) {
    return fetchJson<PagedResponse<OrganizationSummary>>(`/api/v1/organizations?page=${page}&size=${size}`)
  },
  get(id: string) {
    return fetchJson<OrganizationDetail>(`/api/v1/organizations/${encodeURIComponent(id)}`)
  },
  onboardingOverview(id: string, signal?: AbortSignal) {
    return fetchJson<OrganizationOnboardingOverviewResponse>(
      `/api/v1/organizations/${encodeURIComponent(id)}/onboarding-overview`, { signal },
    )
  },
  members(id: string, page = 0, size = 20) {
    return fetchJson<PagedResponse<OrganizationMember>>(
      `/api/v1/organizations/${encodeURIComponent(id)}/members?page=${page}&size=${size}`,
    )
  },
  async addMember(id: string, userId: string) {
    return fetchJson<OrganizationMember>(`/api/v1/organizations/${encodeURIComponent(id)}/members`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ userId: userId.trim() }),
    })
  },
  async grantRole(id: string, userId: string, role: OrganizationRole) {
    return fetchJson<OrganizationRoleBinding>(
      `/api/v1/organizations/${encodeURIComponent(id)}/members/${encodeURIComponent(userId)}/roles`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ role }),
      },
    )
  },
  async revokeRole(id: string, bindingId: string) {
    return fetchJson<OrganizationRoleBinding>(
      `/api/v1/organizations/${encodeURIComponent(id)}/role-bindings/${encodeURIComponent(bindingId)}`, {
        method: 'DELETE',
        headers: await ensureCsrfHeaders(),
      },
    )
  },
}

export const organizationLoginPolicyApi = {
  get(organizationId: string, signal?: AbortSignal) {
    return fetchJson<OrganizationLoginPolicyResponse>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/login-policy`, { cache: 'no-store', signal },
    )
  },
  async update(organizationId: string, body: OrganizationLoginPolicyUpdateRequest, signal?: AbortSignal) {
    return fetchJson<OrganizationLoginPolicyResponse>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/login-policy`, {
        method: 'PUT',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify(body),
        cache: 'no-store',
        signal,
      },
    )
  },
}

export const platformOrganizationLoginPolicyApi = {
  async suspend(organizationId: string, reason: string) {
    return fetchJson<OrganizationLoginPolicyResponse>(
      `/api/v1/admin/organizations/${encodeURIComponent(organizationId)}/login-policy/suspend`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ reason }),
      },
    )
  },
  async restore(organizationId: string, reason: string) {
    return fetchJson<OrganizationLoginPolicyResponse>(
      `/api/v1/admin/organizations/${encodeURIComponent(organizationId)}/login-policy/restore`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ reason }),
      },
    )
  },
}

export const organizationSetupLinkApi = {
  list(organizationId: string, signal?: AbortSignal) {
    return fetchJson<OrganizationSetupLinkResponse[]>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/setup-links`, { cache: 'no-store', signal },
    )
  },
  async create(organizationId: string, body: OrganizationSetupLinkCreateRequest) {
    return fetchJson<OrganizationSetupLinkResponse>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/setup-links`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify(body),
      },
    )
  },
  async revoke(organizationId: string, linkId: string) {
    return fetchJson<OrganizationSetupLinkResponse>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/setup-links/${encodeURIComponent(linkId)}/revoke`, {
        method: 'POST',
        headers: await ensureCsrfHeaders(),
      },
    )
  },
  async reissue(organizationId: string, linkId: string) {
    return fetchJson<OrganizationSetupLinkResponse>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/setup-links/${encodeURIComponent(linkId)}/reissue`, {
        method: 'POST',
        headers: await ensureCsrfHeaders(),
      },
    )
  },
}

export const enterpriseSetupApi = {
  async redeem(token: string) {
    return fetchJson<EnterpriseSetupContextResponse>('/api/v1/enterprise-setup/redeem', {
      method: 'POST',
      headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ token } satisfies EnterpriseSetupRedeemRequest),
      cache: 'no-store',
    })
  },
  context(signal?: AbortSignal) {
    return fetchJson<EnterpriseSetupContextResponse>('/api/v1/enterprise-setup/context', { cache: 'no-store', signal })
  },
  async logout() {
    return fetchJson<void>('/api/v1/enterprise-setup/logout', {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },
  async discoverOidcMetadata(metadataUrl: string) {
    return fetchJson<components['schemas']['OidcMetadataDiscoveryResponse']>(
      '/api/v1/enterprise-setup/connections/oidc/metadata', {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ metadataUrl }),
      },
    )
  },
  async createOidcConnection(displayName: string, issuer: string, clientId: string) {
    return fetchJson<components['schemas']['LoginConnectionResponse']>('/api/v1/enterprise-setup/connections/oidc', {
      method: 'POST',
      headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ displayName, issuer, clientId }),
    })
  },
  async createOidcRevision(connectionId: string, expectedRevisionId: string, issuer: string, clientId: string) {
    return fetchJson<components['schemas']['LoginConnectionResponse']>(
      `/api/v1/enterprise-setup/connections/${encodeURIComponent(connectionId)}/revisions`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ expectedRevisionId, issuer, clientId }),
      },
    )
  },
  async writeOidcSecret(connectionId: string, revisionId: string, clientSecret: string) {
    return fetchJson<components['schemas']['LoginConnectionResponse']>(
      `/api/v1/enterprise-setup/connections/${encodeURIComponent(connectionId)}/revisions/${encodeURIComponent(revisionId)}/secret`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ clientSecret }),
      },
    )
  },
  async testOidcRevision(connectionId: string, revisionId: string) {
    return fetchJson<components['schemas']['LoginConnectionTestResponse']>(
      `/api/v1/enterprise-setup/connections/${encodeURIComponent(connectionId)}/revisions/${encodeURIComponent(revisionId)}/test`, {
        method: 'POST',
        headers: await ensureCsrfHeaders(),
      },
    )
  },
  async createDirectoryDraft() {
    return fetchJson<components['schemas']['DirectoryConnectionResponse']>('/api/v1/enterprise-setup/directory-connections', {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },
  listDomains(signal?: AbortSignal) {
    return fetchJson<components['schemas']['OrganizationDomainResponse'][]>('/api/v1/enterprise-setup/domains', {
      cache: 'no-store', signal,
    })
  },
  async createDomain(domain: string) {
    return fetchJson<components['schemas']['OrganizationDomainChallengeResponse']>('/api/v1/enterprise-setup/domains', {
      method: 'POST',
      headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ domain }),
    })
  },
  async reissueDomain(domainId: string, version: number) {
    return fetchJson<components['schemas']['OrganizationDomainChallengeResponse']>(
      `/api/v1/enterprise-setup/domains/${encodeURIComponent(domainId)}/reissue`, {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ version }),
      },
    )
  },
  async verifyDomain(domainId: string) {
    return fetchJson<components['schemas']['OrganizationDomainResponse']>(
      `/api/v1/enterprise-setup/domains/${encodeURIComponent(domainId)}/verify`, {
        method: 'POST',
        headers: await ensureCsrfHeaders(),
      },
    )
  },
  async setDomainDiscovery(domainId: string, enabled: boolean) {
    return fetchJson<components['schemas']['OrganizationDomainResponse']>(
      `/api/v1/enterprise-setup/domains/${encodeURIComponent(domainId)}/discovery`, {
        method: 'PUT',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ enabled }),
      },
    )
  },
}

function directoryEmployeesPath(organizationId: string, membershipId?: string) {
  const base = `/api/v1/organizations/${encodeURIComponent(organizationId)}/directory-employees`
  return membershipId ? `${base}/${encodeURIComponent(membershipId)}` : base
}

export const organizationDirectoryEmployeeApi = {
  list(organizationId: string, page: number, size: number, query: string, signal?: AbortSignal) {
    const search = new URLSearchParams({ page: String(page), size: String(size) })
    if (query) search.set('q', query)
    return fetchJson<components['schemas']['PageResponseOrganizationDirectoryEmployeeSummary']>(
      `${directoryEmployeesPath(organizationId)}?${search}`, { cache: 'no-store', signal },
    )
  },
  get(organizationId: string, membershipId: string, signal?: AbortSignal) {
    return fetchJson<OrganizationDirectoryEmployee>(directoryEmployeesPath(organizationId, membershipId), {
      cache: 'no-store', signal,
    })
  },
  access(organizationId: string, membershipId: string, signal?: AbortSignal) {
    return fetchJson<OrganizationDirectoryEmployeeAccess>(`${directoryEmployeesPath(organizationId, membershipId)}/access`, {
      cache: 'no-store', signal,
    })
  },
}

function connectionPath(organizationId: string, connectionId?: string, revisionId?: string): string {
  const base = `/api/v1/organizations/${encodeURIComponent(organizationId)}/login-connections`
  if (!connectionId) return base
  const detail = `${base}/${encodeURIComponent(connectionId)}`
  return revisionId ? `${detail}/revisions/${encodeURIComponent(revisionId)}` : detail
}

async function postConnection<T>(path: string, body?: object): Promise<T> {
  return fetchJson<T>(path, {
    method: 'POST',
    headers: await ensureCsrfHeaders(body ? { 'Content-Type': 'application/json' } : undefined),
    body: body ? JSON.stringify(body) : undefined,
  })
}

async function postEnterpriseCredentials<T>(path: string, body: object, signal: AbortSignal): Promise<T> {
  return fetchJson<T>(path, {
    method: 'POST',
    headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(body),
    cache: 'no-store',
    mode: 'same-origin',
    redirect: 'error',
    signal,
  })
}

type EnrollmentSchema = components['schemas']
export type EnrollmentPolicy = EnrollmentSchema['NamespaceEnrollmentPolicyResponse']
export type EnrollmentTarget = EnrollmentSchema['NamespaceEnrollmentTargetResponse']
export type EnrollmentSource = EnrollmentSchema['NamespaceEnrollmentSourceResponse']
export type EnrollmentImpactRequest = EnrollmentSchema['NamespaceEnrollmentImpactRequest']
export type EnrollmentImpact = EnrollmentSchema['NamespaceEnrollmentImpactResponse']
export type EnrollmentBackfillPreview = EnrollmentSchema['NamespaceEnrollmentBackfillPreviewResponse']
export type EnrollmentBackfillRun = EnrollmentSchema['NamespaceEnrollmentBackfillRunResponse']
export type EnrollmentBackfillItem = EnrollmentSchema['NamespaceEnrollmentBackfillItemResponse']
export type EnrollmentGrant = EnrollmentSchema['NamespaceEnrollmentGrantResponse']
export type EnrollmentAuditEvent = EnrollmentSchema['NamespaceEnrollmentAuditResponse']
export type EnrollmentAuditFilters = Omit<NonNullable<paths['/api/v1/admin/namespace-enrollment/policies/{policyId}/audit']['get']['parameters']['query']>, 'page' | 'size'>

const enrollmentPaging = (page: number, size: number) => new URLSearchParams({ page: String(page), size: String(size) })
const readEnrollment = <T,>(path: string, signal?: AbortSignal) => fetchJson<T>(path, { cache: 'no-store', signal })

export class NamespaceEnrollmentApi {
  private readonly scope: string

  constructor(organizationId?: string) {
    this.scope = organizationId === undefined
      ? '/api/v1/admin/namespace-enrollment'
      : `/api/v1/organizations/${encodeURIComponent(organizationId)}/namespace-enrollment`
  }

  private policy(id: number) {
    return `${this.scope}/policies/${id}`
  }

  list = (signal?: AbortSignal) => readEnrollment<EnrollmentSchema['NamespaceEnrollmentPolicyListResponse']>(`${this.scope}/policies`, signal)
  targets(q: string, page: number, size: number, signal?: AbortSignal) {
    const params = enrollmentPaging(page, size)
    if (q) params.set('q', q)
    return readEnrollment<EnrollmentSchema['NamespaceEnrollmentTargetPageResponse']>(`${this.scope}/targets?${params}`, signal)
  }
  sources = (signal?: AbortSignal) => readEnrollment<EnrollmentSource[]>(`${this.scope}/sources`, signal)
  create = (body: EnrollmentSchema['NamespaceEnrollmentCreatePolicyRequest']) => postConnection<EnrollmentPolicy>(`${this.scope}/policies`, body)
  enable = (id: number, body: EnrollmentSchema['NamespaceEnrollmentVersionRequest']) => postConnection<EnrollmentPolicy>(`${this.policy(id)}/enable`, body)
  pause = (id: number, body: EnrollmentSchema['NamespaceEnrollmentVersionRequest']) => postConnection<EnrollmentPolicy>(`${this.policy(id)}/pause`, body)
  previewImpact = (id: number, body: EnrollmentImpactRequest) => postConnection<EnrollmentImpact>(`${this.policy(id)}/impact-preview`, body)
  applyImpact = (id: number, body: EnrollmentSchema['NamespaceEnrollmentImpactConfirmRequest']) => postConnection<EnrollmentPolicy>(`${this.policy(id)}/impact-confirm`, body)
  createPreview = (id: number, body: EnrollmentSchema['NamespaceEnrollmentBackfillPreviewRequest']) =>
    postConnection<EnrollmentBackfillPreview>(`${this.policy(id)}/backfill/previews`, body)
  preview = (id: number, previewId: string, page: number, size: number, signal?: AbortSignal) =>
    readEnrollment<EnrollmentBackfillPreview>(`${this.policy(id)}/backfill/previews/${encodeURIComponent(previewId)}?${enrollmentPaging(page, size)}`, signal)
  confirm = (id: number, previewId: string, body: EnrollmentSchema['NamespaceEnrollmentBackfillConfirmRequest']) =>
    postConnection<EnrollmentBackfillRun>(`${this.policy(id)}/backfill/previews/${encodeURIComponent(previewId)}/confirm`, body)
  runs = (id: number, page: number, size: number, signal?: AbortSignal) =>
    readEnrollment<EnrollmentSchema['NamespaceEnrollmentRunPageResponse']>(`${this.policy(id)}/backfill/runs?${enrollmentPaging(page, size)}`, signal)
  run = (id: number, runId: string, page: number, size: number, signal?: AbortSignal) =>
    readEnrollment<EnrollmentBackfillRun>(`${this.policy(id)}/backfill/runs/${encodeURIComponent(runId)}?${enrollmentPaging(page, size)}`, signal)
  retry = (id: number, runId: string) => postConnection<EnrollmentBackfillRun>(`${this.policy(id)}/backfill/runs/${encodeURIComponent(runId)}/retry`)
  grants = (id: number, page: number, size: number, signal?: AbortSignal) =>
    readEnrollment<EnrollmentSchema['NamespaceEnrollmentGrantPageResponse']>(`${this.policy(id)}/grants?${enrollmentPaging(page, size)}`, signal)
  revoke = (id: number, grantId: number, body: EnrollmentSchema['NamespaceEnrollmentVersionRequest']) =>
    postConnection<EnrollmentGrant>(`${this.policy(id)}/grants/${grantId}/revoke`, body)
  work = (id: number, page: number, size: number, signal?: AbortSignal) =>
    readEnrollment<EnrollmentSchema['NamespaceEnrollmentWorkPageResponse']>(`${this.policy(id)}/work?${enrollmentPaging(page, size)}`, signal)
  retryWork = (id: number, workId: number) =>
    postConnection<EnrollmentSchema['NamespaceEnrollmentWorkResponse']>(`${this.policy(id)}/work/${workId}/retry`)
  audit(id: number, page: number, size: number, filters: EnrollmentAuditFilters, signal?: AbortSignal) {
    const params = enrollmentPaging(page, size)
    if (filters.userId) params.set('userId', filters.userId)
    if (filters.namespaceId !== undefined) params.set('namespaceId', String(filters.namespaceId))
    if (filters.sourceKey) params.set('sourceKey', filters.sourceKey)
    if (filters.action) params.set('action', filters.action)
    if (filters.revision !== undefined) params.set('revision', String(filters.revision))
    if (filters.result) params.set('result', filters.result)
    return readEnrollment<EnrollmentSchema['NamespaceEnrollmentAuditPageResponse']>(`${this.policy(id)}/audit?${params}`, signal)
  }

  memberAccess(slug: string, userId: string, signal?: AbortSignal) {
    const params = new URLSearchParams({ userId })
    return readEnrollment<EnrollmentSchema['NamespaceEnrollmentMemberAccessResponse']>(
      `${this.scope}/targets/${encodeURIComponent(slug)}/member-access?${params}`, signal,
    )
  }
}

export type OidcPreauthorizationCandidate = components['schemas']['OidcPreauthorizationCandidateResponse']
type OidcPreauthorizationRequest = components['schemas']['OidcPreauthorizationRequest']

function oidcPreauthorizationsPath(organizationId: string) {
  return `/api/v1/organizations/${encodeURIComponent(organizationId)}/oidc-preauthorizations`
}

export const organizationOidcPreauthorizationApi = {
  candidates(organizationId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<PagedResponse<OidcPreauthorizationCandidate>>(
      `${oidcPreauthorizationsPath(organizationId)}/candidates?page=${page}&size=${size}`, { cache: 'no-store', signal },
    )
  },
  register(organizationId: string, request: OidcPreauthorizationRequest) {
    return postConnection<OidcPreauthorizationCandidate>(oidcPreauthorizationsPath(organizationId), request)
  },
  async withdraw(organizationId: string, claimId: string) {
    return fetchJson<void>(`${oidcPreauthorizationsPath(organizationId)}/${encodeURIComponent(claimId)}`, {
      method: 'DELETE', headers: await ensureCsrfHeaders(),
    })
  },
}

export const organizationConnectionApi = {
  list(organizationId: string, page: number, size: number) {
    return fetchJson<PagedResponse<ConnectionSummary>>(`${connectionPath(organizationId)}?page=${page}&size=${size}`)
  },
  management(organizationId: string) {
    return fetchJson<ConnectionManagement>(`${connectionPath(organizationId)}/management`)
  },
  get(organizationId: string, connectionId: string) {
    return fetchJson<OrganizationLoginConnection>(connectionPath(organizationId, connectionId))
  },
  create(organizationId: string, draft: ConnectionDraft) {
    return postConnection<OrganizationLoginConnection>(connectionPath(organizationId), draft)
  },
  revise(organizationId: string, connectionId: string, revision: ConnectionRevision) {
    return postConnection<OrganizationLoginConnection>(`${connectionPath(organizationId, connectionId)}/revisions`, revision)
  },
  createLdap(organizationId: string, body: JsonRequest<LdapCreate>) {
    return postConnection<EnvelopeData<LdapCreate>>(`${connectionPath(organizationId)}/ldap`, body)
  },
  reviseLdap(organizationId: string, connectionId: string, body: JsonRequest<LdapRevisions['post']>) {
    return postConnection<EnvelopeData<LdapRevisions['post']>>(`${connectionPath(organizationId, connectionId)}/ldap-revisions`, body)
  },
  ldapRevisions(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<LdapRevisions['get']>>(
      `${connectionPath(organizationId, connectionId)}/ldap-revisions?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  createFeishu(organizationId: string, body: JsonRequest<FeishuCreate>) {
    return postConnection<EnvelopeData<FeishuCreate>>(`${connectionPath(organizationId)}/feishu`, body)
  },
  reviseFeishu(organizationId: string, connectionId: string, body: JsonRequest<FeishuRevisions['post']>) {
    return postConnection<EnvelopeData<FeishuRevisions['post']>>(`${connectionPath(organizationId, connectionId)}/feishu-revisions`, body)
  },
  createDingtalk(organizationId: string, body: JsonRequest<DingtalkCreate>) {
    return postConnection<EnvelopeData<DingtalkCreate>>(`${connectionPath(organizationId)}/dingtalk`, body)
  },
  reviseDingtalk(organizationId: string, connectionId: string, body: JsonRequest<DingtalkRevisions['post']>) {
    return postConnection<EnvelopeData<DingtalkRevisions['post']>>(`${connectionPath(organizationId, connectionId)}/dingtalk-revisions`, body)
  },
  createWorkplace(organizationId: string, provider: CorporateProvider, body: JsonRequest<WorkplaceCreate>) {
    return postConnection<EnvelopeData<WorkplaceCreate>>(`${connectionPath(organizationId)}/${provider}`, body)
  },
  reviseWorkplace(organizationId: string, connectionId: string, provider: CorporateProvider, body: JsonRequest<WorkplaceRevision>) {
    return postConnection<EnvelopeData<WorkplaceRevision>>(`${connectionPath(organizationId, connectionId)}/${provider}-revisions`, body)
  },
  createCas(organizationId: string, body: JsonRequest<CasCreate>) {
    return postConnection<EnvelopeData<CasCreate>>(`${connectionPath(organizationId)}/cas`, body)
  },
  reviseCas(organizationId: string, connectionId: string, body: JsonRequest<CasRevisions['post']>) {
    return postConnection<EnvelopeData<CasRevisions['post']>>(`${connectionPath(organizationId, connectionId)}/cas-revisions`, body)
  },
  casRevisions(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<CasRevisions['get']>>(
      `${connectionPath(organizationId, connectionId)}/cas-revisions?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  createGateway(organizationId: string, body: JsonRequest<GatewayCreate>) {
    return postConnection<EnvelopeData<GatewayCreate>>(`${connectionPath(organizationId)}/gateway`, body)
  },
  reviseGateway(organizationId: string, connectionId: string, body: JsonRequest<GatewayRevisions['post']>) {
    return postConnection<EnvelopeData<GatewayRevisions['post']>>(`${connectionPath(organizationId, connectionId)}/gateway-revisions`, body)
  },
  gatewayRevisions(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<GatewayRevisions['get']>>(
      `${connectionPath(organizationId, connectionId)}/gateway-revisions?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  gatewayTrial(organizationId: string, connectionId: string, body: JsonRequest<GatewayTrial>) {
    return postConnection<EnvelopeData<GatewayTrial>>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/gateway-connections/${encodeURIComponent(connectionId)}/trial`, body)
  },
  writeSecret(organizationId: string, connectionId: string, revisionId: string, body: ConnectionCredential) {
    return postConnection<OrganizationLoginConnection>(`${connectionPath(organizationId, connectionId, revisionId)}/secret`, body)
  },
  test(organizationId: string, connectionId: string, revisionId: string) {
    return postConnection<ConnectionProbe>(`${connectionPath(organizationId, connectionId, revisionId)}/test`)
  },
  checkLdapEmployee(organizationId: string, connectionId: string, revisionId: string, body: JsonRequest<LdapEmployeeCheck>) {
    return postConnection<EnvelopeData<LdapEmployeeCheck>>(
      `${connectionPath(organizationId, connectionId, revisionId)}/ldap-employee-check`, body,
    )
  },
  activate(organizationId: string, connectionId: string, revisionId: string) {
    return postConnection<OrganizationLoginConnection>(`${connectionPath(organizationId, connectionId, revisionId)}/activate`, {
      confirmed: true,
    } satisfies ConnectionConfirmation)
  },
  resume(organizationId: string, connectionId: string, revisionId: string) {
    return postConnection<OrganizationLoginConnection>(`${connectionPath(organizationId, connectionId, revisionId)}/resume`, {
      confirmed: true,
    } satisfies ConnectionConfirmation)
  },
  changeStatus(organizationId: string, connectionId: string, action: 'suspend' | 'disable') {
    return postConnection<OrganizationLoginConnection>(`${connectionPath(organizationId, connectionId)}/${action}`, {
      confirmed: true,
    } satisfies ConnectionConfirmation)
  },
}

function ldapRegistrationPath(organizationId: string, connectionId: string) {
  return `${connectionPath(organizationId, connectionId)}/ldap-registrations`
}

export const organizationLdapRegistrationApi = {
  list(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<LdapRegistrationBase['get']>>(
      `${ldapRegistrationPath(organizationId, connectionId)}?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  candidates(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<LdapRegistrationCandidates>>(
      `${ldapRegistrationPath(organizationId, connectionId)}/candidates?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  lookup(organizationId: string, connectionId: string, body: JsonRequest<LdapRegistrationLookup>) {
    return postConnection<EnvelopeData<LdapRegistrationLookup>>(`${ldapRegistrationPath(organizationId, connectionId)}/lookup`, body)
  },
  confirm(organizationId: string, connectionId: string, body: JsonRequest<LdapRegistrationConfirm>) {
    return postConnection<EnvelopeData<LdapRegistrationConfirm>>(`${ldapRegistrationPath(organizationId, connectionId)}/confirm`, body)
  },
  revoke(organizationId: string, connectionId: string, registrationId: string) {
    return postConnection<void>(`${ldapRegistrationPath(organizationId, connectionId)}/${encodeURIComponent(registrationId)}/revoke`)
  },
}

function casRegistrationPath(organizationId: string, connectionId: string) {
  return `${connectionPath(organizationId, connectionId)}/cas-registrations`
}

export const organizationCasRegistrationApi = {
  list(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<CasRegistrations['get']>>(
      `${casRegistrationPath(organizationId, connectionId)}?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  candidates(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<CasRegistrationCandidates>>(
      `${casRegistrationPath(organizationId, connectionId)}/candidates?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  register(organizationId: string, connectionId: string, body: JsonRequest<CasRegistrations['post']>) {
    return postConnection<EnvelopeData<CasRegistrations['post']>>(casRegistrationPath(organizationId, connectionId), body)
  },
  async revoke(organizationId: string, connectionId: string, registrationId: string) {
    return fetchJson<void>(`${casRegistrationPath(organizationId, connectionId)}/${encodeURIComponent(registrationId)}`, {
      method: 'DELETE', headers: await ensureCsrfHeaders(),
    })
  },
}

function gatewayRegistrationPath(organizationId: string, connectionId: string) {
  return `${connectionPath(organizationId, connectionId)}/gateway-registrations`
}

export const organizationGatewayRegistrationApi = {
  list(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<GatewayRegistrations['get']>>(
      `${gatewayRegistrationPath(organizationId, connectionId)}?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  candidates(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<GatewayRegistrationCandidates>>(
      `${gatewayRegistrationPath(organizationId, connectionId)}/candidates?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  register(organizationId: string, connectionId: string, body: JsonRequest<GatewayRegistrations['post']>) {
    return postConnection<EnvelopeData<GatewayRegistrations['post']>>(gatewayRegistrationPath(organizationId, connectionId), body)
  },
  async revoke(organizationId: string, connectionId: string, registrationId: string) {
    return fetchJson<void>(`${gatewayRegistrationPath(organizationId, connectionId)}/${encodeURIComponent(registrationId)}`, {
      method: 'DELETE', headers: await ensureCsrfHeaders(),
    })
  },
}

function feishuRegistrationPath(organizationId: string, connectionId: string) {
  return `${connectionPath(organizationId, connectionId)}/feishu-registrations`
}

export const organizationFeishuRegistrationApi = {
  list(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<FeishuRegistrations['get']>>(
      `${feishuRegistrationPath(organizationId, connectionId)}?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  candidates(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<FeishuRegistrationCandidates>>(
      `${feishuRegistrationPath(organizationId, connectionId)}/candidates?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  register(organizationId: string, connectionId: string, body: JsonRequest<FeishuRegistrations['post']>) {
    return postConnection<EnvelopeData<FeishuRegistrations['post']>>(feishuRegistrationPath(organizationId, connectionId), body)
  },
  async revoke(organizationId: string, connectionId: string, registrationId: string) {
    return fetchJson<void>(`${feishuRegistrationPath(organizationId, connectionId)}/${encodeURIComponent(registrationId)}`, {
      method: 'DELETE', headers: await ensureCsrfHeaders(),
    })
  },
}

function dingtalkRegistrationPath(organizationId: string, connectionId: string) {
  return `${connectionPath(organizationId, connectionId)}/dingtalk-registrations`
}

export const organizationDingtalkRegistrationApi = {
  list(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<DingtalkRegistrations['get']>>(
      `${dingtalkRegistrationPath(organizationId, connectionId)}?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  candidates(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<DingtalkRegistrationCandidates>>(
      `${dingtalkRegistrationPath(organizationId, connectionId)}/candidates?page=${page}&size=${size}`, { signal, cache: 'no-store' },
    )
  },
  register(organizationId: string, connectionId: string, body: JsonRequest<DingtalkRegistrations['post']>) {
    return postConnection<EnvelopeData<DingtalkRegistrations['post']>>(dingtalkRegistrationPath(organizationId, connectionId), body)
  },
  async revoke(organizationId: string, connectionId: string, registrationId: string) {
    return fetchJson<void>(`${dingtalkRegistrationPath(organizationId, connectionId)}/${encodeURIComponent(registrationId)}`, {
      method: 'DELETE', headers: await ensureCsrfHeaders(),
    })
  },
}

export function workplaceRegistrationApi(provider: WorkplaceProvider) {
  function path(organizationId: string, connectionId: string) {
    return `${connectionPath(organizationId, connectionId)}/${provider}-registrations`
  }
  return {
    list(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
      return fetchJson<EnvelopeData<WorkplaceRegistrations['get']>>(
        `${path(organizationId, connectionId)}?page=${page}&size=${size}`, { signal, cache: 'no-store' },
      )
    },
    candidates(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
      return fetchJson<EnvelopeData<WorkplaceCandidates>>(
        `${path(organizationId, connectionId)}/candidates?page=${page}&size=${size}`, { signal, cache: 'no-store' },
      )
    },
    register(organizationId: string, connectionId: string, body: JsonRequest<WorkplaceRegistrations['post']>) {
      return postConnection<EnvelopeData<WorkplaceRegistrations['post']>>(path(organizationId, connectionId), body)
    },
    async revoke(organizationId: string, connectionId: string, registrationId: string) {
      return fetchJson<void>(`${path(organizationId, connectionId)}/${encodeURIComponent(registrationId)}`, {
        method: 'DELETE', headers: await ensureCsrfHeaders(),
      })
    },
  }
}

export const organizationCasBindingApi = {
  list(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<CasBindings>>(`${connectionPath(organizationId, connectionId)}/cas-bindings?page=${page}&size=${size}`, { signal, cache: 'no-store' })
  },
  revoke(organizationId: string, connectionId: string, bindingId: string) {
    return postConnection<void>(`${connectionPath(organizationId, connectionId)}/cas-bindings/${encodeURIComponent(bindingId)}/revoke`, {
      confirmed: true,
    } satisfies JsonRequest<CasBindingRevoke>)
  },
}

type SamlOptions = paths['/api/v1/organizations/{organizationId}/saml-self-link/options']['get']
type SamlPrepare = paths['/api/v1/organizations/{organizationId}/saml-self-link/{connectionId}/prepare']['post']
type SamlConfirmation = paths['/api/v1/auth/enterprise/saml/confirmations/{attempt}']['get']
type SamlAccept = paths['/api/v1/auth/enterprise/saml/confirmations/{attempt}/accept']['post']

export const employeeSamlApi = {
  options(organizationId: string, signal: AbortSignal) {
    return fetchJson<EnvelopeData<SamlOptions>>(`/api/v1/organizations/${encodeURIComponent(organizationId)}/saml-self-link/options`,
      { signal, cache: 'no-store', mode: 'same-origin' })
  },
  prepare(organizationId: string, connectionId: string, body: JsonRequest<SamlPrepare>, signal: AbortSignal) {
    return postEnterpriseCredentials<EnvelopeData<SamlPrepare>>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/saml-self-link/${encodeURIComponent(connectionId)}/prepare`, body, signal)
  },
  confirmation(attempt: string, signal: AbortSignal) {
    return fetchJson<EnvelopeData<SamlConfirmation>>(`/api/v1/auth/enterprise/saml/confirmations/${encodeURIComponent(attempt)}`,
      { signal, cache: 'no-store', mode: 'same-origin' })
  },
  async complete(attempt: string, action: 'accept' | 'cancel') {
    return fetchJson<EnvelopeData<SamlAccept>>(`/api/v1/auth/enterprise/saml/confirmations/${encodeURIComponent(attempt)}/${action}`,
      { method: 'POST', headers: await ensureCsrfHeaders(), cache: 'no-store', mode: 'same-origin' })
  },
}

type GatewayOptions = paths['/api/v1/organizations/{organizationId}/gateway-self-link/options']['get']
type GatewayPrepare = paths['/api/v1/organizations/{organizationId}/gateway-self-link/{connectionId}/prepare']['post']
type GatewayConfirmation = paths['/api/v1/auth/enterprise/gateway/confirmations/{attempt}']['get']
type GatewayAccept = paths['/api/v1/auth/enterprise/gateway/confirmations/{attempt}/accept']['post']

export const employeeGatewayApi = {
  options(organizationId: string, signal: AbortSignal) {
    return fetchJson<EnvelopeData<GatewayOptions>>(`/api/v1/organizations/${encodeURIComponent(organizationId)}/gateway-self-link/options`,
      { signal, cache: 'no-store', mode: 'same-origin' })
  },
  prepare(organizationId: string, connectionId: string, body: JsonRequest<GatewayPrepare>, signal: AbortSignal) {
    return postEnterpriseCredentials<EnvelopeData<GatewayPrepare>>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/gateway-self-link/${encodeURIComponent(connectionId)}/prepare`, body, signal)
  },
  confirmation(attempt: string, signal: AbortSignal) {
    return fetchJson<EnvelopeData<GatewayConfirmation>>(`/api/v1/auth/enterprise/gateway/confirmations/${encodeURIComponent(attempt)}`,
      { signal, cache: 'no-store', mode: 'same-origin' })
  },
  async complete(attempt: string, action: 'accept' | 'cancel') {
    return fetchJson<EnvelopeData<GatewayAccept>>(`/api/v1/auth/enterprise/gateway/confirmations/${encodeURIComponent(attempt)}/${action}`,
      { method: 'POST', headers: await ensureCsrfHeaders(), cache: 'no-store', mode: 'same-origin' })
  },
}

function casLinkPath(organizationId: string) {
  return `/api/v1/organizations/${encodeURIComponent(organizationId)}/cas-self-link`
}

export const organizationCasLinkApi = {
  options(organizationId: string, signal: AbortSignal) {
    return fetchJson<EnvelopeData<CasLinkOptions>>(`${casLinkPath(organizationId)}/options`, { signal, cache: 'no-store', mode: 'same-origin' })
  },
  prepare(organizationId: string, connectionId: string, body: JsonRequest<CasLinkPrepare>, signal: AbortSignal) {
    return postEnterpriseCredentials<EnvelopeData<CasLinkPrepare>>(
      `${casLinkPath(organizationId)}/${encodeURIComponent(connectionId)}/prepare`, body, signal,
    )
  },
}

export const organizationLdapBindingApi = {
  list(organizationId: string, connectionId: string, page: number, size: number, signal?: AbortSignal) {
    return fetchJson<EnvelopeData<LdapBindings>>(`${connectionPath(organizationId, connectionId)}/ldap-bindings?page=${page}&size=${size}`, { signal, cache: 'no-store' })
  },
  revoke(organizationId: string, connectionId: string, bindingId: string) {
    return postConnection<void>(`${connectionPath(organizationId, connectionId)}/ldap-bindings/${encodeURIComponent(bindingId)}/revoke`, {
      confirmed: true,
    } satisfies JsonRequest<LdapBindingRevoke>)
  },
}

export const organizationLdapLinkApi = {
  options(organizationId: string, signal: AbortSignal) {
    return fetchJson<EnvelopeData<LdapLinkOptions>>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/ldap-link-options`, { signal, cache: 'no-store', mode: 'same-origin' },
    )
  },
  prepare(organizationId: string, connectionId: string, body: JsonRequest<LdapLinkPrepare>, signal: AbortSignal) {
    return postEnterpriseCredentials<EnvelopeData<LdapLinkPrepare>>(
      `${connectionPath(organizationId, connectionId)}/ldap-link/prepare`, body, signal,
    )
  },
  complete(organizationId: string, connectionId: string, action: 'confirm' | 'cancel', body: JsonRequest<LdapLinkConfirm>, signal: AbortSignal) {
    return postEnterpriseCredentials<void>(`${connectionPath(organizationId, connectionId)}/ldap-link/${action}`, body, signal)
  },
}

export const organizationDirectoryConnectionApi = {
  list(organizationId: string) {
    return fetchJson<OrganizationDirectoryConnection[]>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/directory-connections`,
    )
  },
  create(organizationId: string) {
    return postConnection<OrganizationDirectoryConnection>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/directory-connections`,
    )
  },
  activate(organizationId: string, connectionId: string) {
    return postConnection<OrganizationDirectoryConnection>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/directory-connections/${encodeURIComponent(connectionId)}/activate`,
    )
  },
  suspend(organizationId: string, connectionId: string) {
    return postConnection<OrganizationDirectoryConnection>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/directory-connections/${encodeURIComponent(connectionId)}/suspend`,
    )
  },
  disable(organizationId: string, connectionId: string) {
    return postConnection<OrganizationDirectoryConnection>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/directory-connections/${encodeURIComponent(connectionId)}/disable`,
    )
  },
  rotateSecret(organizationId: string, connectionId: string) {
    return postConnection<OrganizationDirectoryConnection>(
      `/api/v1/organizations/${encodeURIComponent(organizationId)}/directory-connections/${encodeURIComponent(connectionId)}/rotate-secret`,
    )
  },
}

export type LdapSyncIndex = components['schemas']['LdapSyncIndex']
export type LdapSyncTemplate = components['schemas']['LdapSyncTemplate']
export type LdapSyncConfig = components['schemas']['LdapSyncConfig']
export type LdapSyncSource = components['schemas']['LdapSyncSource']
export type LdapSyncRun = components['schemas']['LdapSyncRun']
export type LdapSyncChange = components['schemas']['LdapSyncChange']
export type LdapSyncBatch = components['schemas']['LdapSyncBatch']
export type LdapSyncEmployee = components['schemas']['LdapSyncEmployee']
export type LdapSyncCandidate = components['schemas']['LdapSyncCandidate']

type LdapSourceAction =
  | { action: 'configure'; body: LdapSyncConfig }
  | { action: 'secret'; body: { password: string } }
  | { action: 'check'; body: { loginName: string } }
  | { action: 'activate' | 'suspend'; body?: never }
  | { action: 'schedule'; body: { intervalMinutes: number; autoSuspend: boolean } }
  | { action: 'approve-scope'; body: { runId: string } }

function ldapDirectoryPath(organizationId: string, connectionId?: string) {
  const base = `/api/v1/organizations/${encodeURIComponent(organizationId)}/ldap-directory`
  return connectionId ? `${base}/${encodeURIComponent(connectionId)}` : base
}

export const organizationLdapDirectoryApi = {
  list(org: string, signal?: AbortSignal) {
    return fetchJson<LdapSyncIndex>(ldapDirectoryPath(org), { signal, cache: 'no-store' })
  },
  create(org: string, config: LdapSyncConfig) {
    return postConnection<LdapSyncSource>(ldapDirectoryPath(org), config)
  },
  update(org: string, id: string, version: number, change: LdapSourceAction) {
    return postConnection<LdapSyncSource>(`${ldapDirectoryPath(org, id)}/${change.action}?version=${version}`, change.body)
  },
  runs(org: string, id: string, signal?: AbortSignal) {
    return fetchJson<LdapSyncRun[]>(`${ldapDirectoryPath(org, id)}/runs`, { signal, cache: 'no-store' })
  },
  preview(org: string, id: string) {
    return postConnection<LdapSyncRun>(`${ldapDirectoryPath(org, id)}/preview`)
  },
  apply(org: string, id: string, runId: string, selected: string[]) {
    return postConnection<LdapSyncRun>(`${ldapDirectoryPath(org, id)}/runs/${encodeURIComponent(runId)}/apply`, { selected })
  },
  employees(org: string, id: string, signal?: AbortSignal) {
    return fetchJson<LdapSyncEmployee[]>(`${ldapDirectoryPath(org, id)}/employees`, { signal, cache: 'no-store' })
  },
  unlink(org: string, id: string, version: number, membershipId: string, referenceVersion: string) {
    return postConnection<LdapSyncEmployee[]>(`${ldapDirectoryPath(org, id)}/unlink?version=${version}`, { membershipId, referenceVersion })
  },
  candidates(org: string, id: string, signal?: AbortSignal) {
    return fetchJson<LdapSyncCandidate[]>(`${ldapDirectoryPath(org, id)}/candidates`, { signal, cache: 'no-store' })
  },
  checkBatch(org: string, id: string, membershipIds: string[]) {
    return postConnection<LdapSyncBatch>(`${ldapDirectoryPath(org, id)}/batch`, { membershipIds })
  },
  confirmBatch(org: string, id: string, batchId: string) {
    return postConnection<LdapSyncBatch>(`${ldapDirectoryPath(org, id)}/batch/${encodeURIComponent(batchId)}/confirm`)
  },
}

export type FeishuDirectoryIndex = components['schemas']['FeishuDirectoryIndex']
export type FeishuDirectorySource = components['schemas']['FeishuDirectorySource']
export type FeishuDirectoryRun = components['schemas']['FeishuDirectoryRun']
type FeishuDirectorySourceRequest = components['schemas']['FeishuDirectorySourceRequest']

function directoryReconciliationPath(organizationId: string, connectionId?: string): string {
  const base = `/api/v1/organizations/${encodeURIComponent(organizationId)}/directory-reconciliation`
  return connectionId ? `${base}/${encodeURIComponent(connectionId)}` : base
}

export const organizationDirectoryReconciliationApi = {
  list(organizationId: string) {
    return fetchJson<FeishuDirectoryIndex>(directoryReconciliationPath(organizationId))
  },
  create(organizationId: string, groupId: string) {
    return postConnection<FeishuDirectorySource>(directoryReconciliationPath(organizationId), {
      groupId,
    } satisfies FeishuDirectorySourceRequest)
  },
  createProfile(organizationId: string, key: string) {
    return postConnection<FeishuDirectorySource>(`${directoryReconciliationPath(organizationId)}/profiles/${encodeURIComponent(key)}`)
  },
  schedule(organizationId: string, connectionId: string, minutes?: number) {
    return postConnection<FeishuDirectorySource>(`${directoryReconciliationPath(organizationId, connectionId)}/schedule`,
      { minutes } satisfies components['schemas']['DirectoryScheduleRequest'])
  },
  changeSource(organizationId: string, connectionId: string, action: 'test' | 'activate' | 'suspend') {
    return postConnection<FeishuDirectorySource>(`${directoryReconciliationPath(organizationId, connectionId)}/${action}`)
  },
  runs(organizationId: string, connectionId: string) {
    return fetchJson<FeishuDirectoryRun[]>(`${directoryReconciliationPath(organizationId, connectionId)}/runs`)
  },
  preview(organizationId: string, connectionId: string) {
    return postConnection<FeishuDirectoryRun>(`${directoryReconciliationPath(organizationId, connectionId)}/preview`)
  },
  apply(organizationId: string, connectionId: string, runId: string, review?: components['schemas']['DirectoryRemovalReview']) {
    return postConnection<FeishuDirectoryRun>(
      `${directoryReconciliationPath(organizationId, connectionId)}/runs/${encodeURIComponent(runId)}/apply`,
      review,
    )
  },
}

export type EntitlementIndex = components['schemas']['EntitlementIndex']
export type EntitlementMapping = components['schemas']['EntitlementMapping']
export type EntitlementRun = components['schemas']['EntitlementRun']
type EntitlementMappingRequest = components['schemas']['EntitlementMappingRequest']
type EntitlementMappingUpdateRequest = components['schemas']['EntitlementMappingUpdateRequest']

function namespaceEntitlementsPath(organizationId: string, suffix = ''): string {
  return `/api/v1/organizations/${encodeURIComponent(organizationId)}/namespace-entitlements${suffix}`
}

export const organizationNamespaceEntitlementApi = {
  list(organizationId: string, signal?: AbortSignal) {
    return fetchJson<EntitlementIndex>(namespaceEntitlementsPath(organizationId), { cache: 'no-store', signal })
  },
  create(organizationId: string, request: EntitlementMappingRequest) {
    return postConnection<EntitlementMapping>(namespaceEntitlementsPath(organizationId), request)
  },
  async update(organizationId: string, mappingId: string, request: EntitlementMappingUpdateRequest) {
    return fetchJson<EntitlementMapping>(
      namespaceEntitlementsPath(organizationId, `/${encodeURIComponent(mappingId)}`),
      {
        method: 'PUT',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify(request),
      },
    )
  },
  suspend(organizationId: string, mappingId: string) {
    return postConnection<EntitlementMapping>(
      namespaceEntitlementsPath(organizationId, `/${encodeURIComponent(mappingId)}/suspend`),
    )
  },
  async archive(organizationId: string, mappingId: string) {
    return fetchJson<EntitlementMapping>(
      namespaceEntitlementsPath(organizationId, `/${encodeURIComponent(mappingId)}`),
      {
        method: 'DELETE',
        headers: await ensureCsrfHeaders(),
      },
    )
  },
  resume(organizationId: string, mappingId: string) {
    return postConnection<EntitlementMapping>(
      namespaceEntitlementsPath(organizationId, `/${encodeURIComponent(mappingId)}/resume`),
    )
  },
  preview(organizationId: string, mappingId: string) {
    return postConnection<EntitlementRun>(
      namespaceEntitlementsPath(organizationId, `/${encodeURIComponent(mappingId)}/preview`),
    )
  },
  apply(organizationId: string, mappingId: string, runId: string) {
    return postConnection<EntitlementRun>(
      namespaceEntitlementsPath(
        organizationId,
        `/${encodeURIComponent(mappingId)}/runs/${encodeURIComponent(runId)}/apply`,
      ),
    )
  },
  history(organizationId: string, mappingId: string, signal?: AbortSignal) {
    return fetchJson<EntitlementRun[]>(
      namespaceEntitlementsPath(organizationId, `/${encodeURIComponent(mappingId)}/runs`),
      { cache: 'no-store', signal },
    )
  },
}

export const namespaceApi = {
  async invitationHistory(slug: string, page = 0, size = 10): Promise<NamespaceInvitationHistoryPage> {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    return fetchJson<NamespaceInvitationHistoryPage>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/invitations/history?${params}`)
  },

  async invitationStatus(slug: string): Promise<{ active: boolean }> {
    return fetchJson<{ active: boolean }>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/invitations`)
  },

  async createInvitation(slug: string, replace: boolean): Promise<{ token: string; expiresAt: string; replaced: boolean }> {
    return fetchJson<{ token: string; expiresAt: string; replaced: boolean }>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/invitations`, {
      method: 'POST', headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ replace }),
    })
  },

  async revokeInvitation(slug: string): Promise<void> {
    await fetchJson<void>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/invitations`, {
      method: 'DELETE', headers: await ensureCsrfHeaders(),
    })
  },

  async previewInvitation(token: string): Promise<{ namespaceSlug: string; namespaceDisplayName: string; namespaceAvatarUrl: string | null; outcome: 'CONFIRM_REQUIRED' | 'ALREADY_MEMBER'; expiresAt: string }> {
    return fetchJson<{ namespaceSlug: string; namespaceDisplayName: string; namespaceAvatarUrl: string | null; outcome: 'CONFIRM_REQUIRED' | 'ALREADY_MEMBER'; expiresAt: string }>(`${WEB_API_PREFIX}/namespace-invitations/preview`, {
      method: 'POST', headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ token }),
    })
  },

  async acceptInvitation(token: string): Promise<{ namespaceSlug: string; outcome: 'JOINED' | 'ALREADY_MEMBER' }> {
    return fetchJson<{ namespaceSlug: string; outcome: 'JOINED' | 'ALREADY_MEMBER' }>(`${WEB_API_PREFIX}/namespace-invitations/accept`, {
      method: 'POST', headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ token }),
    })
  },

  async create(request: CreateNamespaceRequest): Promise<Namespace> {
    const namespace = await fetchJson<Namespace>('/api/v1/namespaces', {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({
        slug: normalizeNamespaceSlug(request.slug),
        displayName: request.displayName.trim(),
        description: request.description?.trim() || undefined,
      }),
    })
    return namespace
  },

  async listMine(): Promise<ManagedNamespace[]> {
    return fetchJson<ManagedNamespace[]>(`${WEB_API_PREFIX}/me/namespaces`)
  },

  async listMinePage(params?: { page?: number; size?: number }): Promise<PagedResponse<ManagedNamespace>> {
    const searchParams = new URLSearchParams()
    searchParams.set('page', String(params?.page ?? 0))
    searchParams.set('size', String(params?.size ?? 10))
    return fetchJson<PagedResponse<ManagedNamespace>>(`${WEB_API_PREFIX}/me/namespaces/page?${searchParams.toString()}`)
  },

  async getDetail(slug: string): Promise<Namespace> {
    return fetchJson<Namespace>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}`)
  },

  async freeze(slug: string): Promise<Namespace> {
    return fetchJson<Namespace>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/freeze`, {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },

  async unfreeze(slug: string): Promise<Namespace> {
    return fetchJson<Namespace>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/unfreeze`, {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },

  async archive(slug: string, reason?: string): Promise<Namespace> {
    return fetchJson<Namespace>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/archive`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(reason?.trim() ? { reason: reason.trim() } : {}),
    })
  },

  async restore(slug: string): Promise<Namespace> {
    return fetchJson<Namespace>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/restore`, {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },

  async delete(slug: string): Promise<void> {
    await fetchJson<void>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}`, {
      method: 'DELETE',
      headers: await ensureCsrfHeaders(),
    })
  },

  async listMembers(slug: string, params?: { page?: number; size?: number }): Promise<PagedResponse<NamespaceMember>> {
    const queryPage = params?.page ?? 0
    const querySize = params?.size ?? 20
    return fetchJson<PagedResponse<NamespaceMember>>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/members?page=${queryPage}&size=${querySize}`,
    )
  },

  async searchMemberCandidates(slug: string, search: string, size = 10): Promise<NamespaceCandidateUser[]> {
    const query = new URLSearchParams({
      search: search.trim(),
      size: String(size),
    })
    return fetchJson<NamespaceCandidateUser[]>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/member-candidates?${query.toString()}`,
    )
  },

  async addMember(slug: string, request: { userId: string; role: string }): Promise<NamespaceMember> {
    return fetchJson<NamespaceMember>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/members`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({
        userId: request.userId.trim(),
        role: request.role,
      }),
    })
  },

  async batchAddMembers(slug: string, members: Array<{ userId: string; role: string }>): Promise<BatchMemberResponse> {
    return fetchJson<BatchMemberResponse>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/members/batch`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ members }),
    })
  },

  async updateMemberRole(slug: string, userId: string, role: string): Promise<NamespaceMember> {
    return fetchJson<NamespaceMember>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/members/${encodeURIComponent(userId)}/role`,
      {
        method: 'PUT',
        headers: await ensureCsrfHeaders({
          'Content-Type': 'application/json',
        }),
        body: JSON.stringify({ role }),
      },
    )
  },

  async setTeamAutoPublication(slug: string, userId: string, granted: boolean): Promise<NamespaceMember> {
    return fetchJson<NamespaceMember>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/members/${encodeURIComponent(userId)}/team-auto-publication`,
      {
        method: 'PUT',
        headers: await ensureCsrfHeaders({
          'Content-Type': 'application/json',
        }),
        body: JSON.stringify({ granted }),
      },
    )
  },

  /** Historical Skills whose owner left the namespace; nothing converts until asked (REQ-DEP-05). */
  async departedSkills(slug: string, page: number, size: number): Promise<DepartedSkillPage> {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    return fetchJson<DepartedSkillPage>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/ownership/departed?${params}`,
    )
  },

  /** Unfinished removal conversions with their item progress (REQ-DEP-09). */
  async conversionProgress(slug: string, limit = 20): Promise<SkillConversionProgress[]> {
    const params = new URLSearchParams({ limit: String(limit) })
    return fetchJson<SkillConversionProgress[]>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/ownership/conversions?${params}`,
    )
  },

  /** Namespace-owned Skills nobody maintains; they need a handover to get a maintainer (REQ-DEP-06). */
  async skillsWithoutMaintainer(slug: string, page: number, size: number): Promise<DepartedSkillPage> {
    const params = new URLSearchParams({ page: String(page), size: String(size) })
    return fetchJson<DepartedSkillPage>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/ownership/without-maintainer?${params}`,
    )
  },

  /** Explicitly converts one historical Skill; the server audits operator and reason. */
  async convertDepartedSkill(slug: string, skillId: number, reason: string): Promise<void> {
    await fetchJson<void>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/ownership/departed/${skillId}/convert`,
      {
        method: 'POST',
        headers: await ensureCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ reason }),
      },
    )
  },

  /** What removing one member takes away, shown before the operator confirms (REQ-DEP-06). */
  async memberRemovalImpact(slug: string, userId: string): Promise<MemberRemovalImpact> {
    return fetchJson<MemberRemovalImpact>(
      `${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/members/${encodeURIComponent(userId)}/removal-impact`,
    )
  },

  async removeMember(slug: string, userId: string): Promise<void> {
    await fetchJson<void>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/members/${encodeURIComponent(userId)}`, {
      method: 'DELETE',
      headers: await ensureCsrfHeaders(),
    })
  },

  async update(slug: string, request: { displayName?: string; description?: string }): Promise<Namespace> {
    const body: Record<string, string> = {}
    if (request.displayName !== undefined) {
      body.displayName = request.displayName.trim()
    }
    if (request.description !== undefined) {
      body.description = request.description === '' ? '' : request.description.trim()
    }
    return fetchJson<Namespace>(`/api/v1/namespaces/${normalizeNamespaceSlug(slug)}`, {
      method: 'PUT',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(body),
    })
  },

  async transferOwnership(slug: string, newOwnerUserId: string): Promise<{ message: string }> {
    return fetchJson<{ message: string }>(`${WEB_API_PREFIX}/namespaces/${normalizeNamespaceSlug(slug)}/transfer-ownership`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ newOwnerId: newOwnerUserId.trim() }),
    })
  },
}

export const tokenApi = {
  async getTokens(params?: { page?: number, size?: number, query?: string, status?: 'ALL' | 'ACTIVE' | 'EXPIRED' }): Promise<{ items: ApiToken[], total: number, page: number, size: number }> {
    const queryPage = params?.page ?? 0
    const querySize = params?.size ?? 10
    const search = new URLSearchParams({ page: String(queryPage), size: String(querySize) })
    if (params?.query) search.set('query', params.query)
    if (params?.status) search.set('status', params.status)
    const page = await fetchJson<{ items: ApiToken[], total: number, page: number, size: number }>(
      `/api/v1/tokens?${search}`,
    )
    return {
      ...page,
      items: page.items
        .filter((token) => token.id !== undefined && token.name && token.tokenPrefix && token.createdAt)
        .map((token) => ({
          ...token,
          id: token.id!,
          name: token.name!,
          tokenPrefix: token.tokenPrefix!,
          createdAt: token.createdAt!,
        })),
    }
  },

  async createToken(request: CreateTokenRequest): Promise<CreateTokenResponse> {
    const token = await fetchJson<CreateTokenResponse>('/api/v1/tokens', {
      method: 'POST',
      headers: withCsrf({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
    if (!token.token || token.id === undefined || !token.name || !token.tokenPrefix || !token.createdAt) {
      throw new Error('Invalid token creation response')
    }
    return {
      ...token,
      token: token.token,
      id: token.id,
      name: token.name,
      tokenPrefix: token.tokenPrefix,
      createdAt: token.createdAt,
    }
  },

  async updateTokenExpiration(tokenId: number, expiresAt?: string): Promise<ApiToken> {
    return fetchJson<ApiToken>(`/api/v1/tokens/${tokenId}/expiration`, {
      method: 'PUT',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ expiresAt: expiresAt ?? '' }),
    })
  },

  async deleteToken(tokenId: number): Promise<void> {
    const { error, response } = await client.DELETE('/api/v1/tokens/{id}', {
      params: {
        path: {
          id: tokenId,
        },
      },
      headers: withCsrf(),
    } as never)

    if (response.status === 204) {
      return
    }

    const envelope = (error && isApiEnvelope<void>(error) ? error : null) as { msg?: string } | null
    if (!response.ok || error) {
      throw new ApiError(envelope?.msg || `HTTP ${response.status}`, response.status, envelope?.msg, envelope?.msg)
    }
  },
}

export const suiteApi = {
  async createVersion(suiteId: number, input: SkillSuiteDraftInput): Promise<SkillSuite> {
    const { data, error, response } = await client.POST('/api/web/suites/{suiteId}/versions', {
      params: { path: { suiteId } },
      body: input,
      headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<SkillSuite>(data, error, response)
  },

  async reopen(suiteId: number, versionId: number): Promise<void> {
    const { data, error, response } = await client.POST('/api/web/suites/{suiteId}/versions/{versionId}/reopen', {
      params: { path: { suiteId, versionId } },
      headers: await ensureCsrfHeaders(),
    })
    unwrapOpenApiResponse(data, error, response)
  },

  async yank(suiteId: number, versionId: number, reason: string): Promise<void> {
    const { data, error, response } = await client.POST('/api/web/suites/{suiteId}/versions/{versionId}/yank', {
      params: { path: { suiteId, versionId } },
      body: { reason },
      headers: await ensureCsrfHeaders(),
    })
    unwrapOpenApiResponse(data, error, response)
  },

  async setHidden(suiteId: number, hidden: boolean): Promise<void> {
    const result = hidden
      ? await client.POST('/api/web/suites/{suiteId}/hide', {
        params: { path: { suiteId } },
        headers: await ensureCsrfHeaders(),
      })
      : await client.POST('/api/web/suites/{suiteId}/restore', {
        params: { path: { suiteId } },
        headers: await ensureCsrfHeaders(),
      })
    unwrapOpenApiResponse(result.data, result.error, result.response)
  },

  async setArchived(suiteId: number, archived: boolean): Promise<void> {
    const result = archived
      ? await client.POST('/api/web/suites/{suiteId}/archive', {
        params: { path: { suiteId } },
        headers: await ensureCsrfHeaders(),
      })
      : await client.POST('/api/web/suites/{suiteId}/unarchive', {
        params: { path: { suiteId } },
        headers: await ensureCsrfHeaders(),
      })
    unwrapOpenApiResponse(result.data, result.error, result.response)
  },

  async delete(suiteId: number): Promise<void> {
    const { data, error, response } = await client.DELETE('/api/web/suites/{suiteId}', {
      params: { path: { suiteId } },
      headers: await ensureCsrfHeaders(),
    })
    unwrapOpenApiResponse(data, error, response)
  },
}

export const reviewApi = {
  batchPreview(request: import('./types').BatchReviewRequest): Promise<import('./types').BatchReviewResponse> {
    return fetchJson(`${WEB_API_PREFIX}/reviews/batch-preview`, {
      method: 'POST', headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(request), timeoutMs: 90000,
    })
  },
  batchDecide(request: import('./types').BatchReviewRequest): Promise<import('./types').BatchReviewResponse> {
    return fetchJson(`${WEB_API_PREFIX}/reviews/batch-decide`, {
      method: 'POST', headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(request), timeoutMs: 90000,
    })
  },
  async scopes(): Promise<import('./types').ReviewScope[]> {
    return fetchJson<import('./types').ReviewScope[]>(`${WEB_API_PREFIX}/reviews/scopes`)
  },
  async syncGroup(snapshotId: number) {
    return fetchJson<import('./types').GithubReviewGroup>(`${WEB_API_PREFIX}/reviews/sync/groups/${snapshotId}`)
  },
  async syncGroups(params: Record<string, string | number | undefined>) {
    const query = new URLSearchParams(Object.entries(params).filter((entry): entry is [string, string | number] => entry[1] !== undefined).map(([key, value]) => [key, String(value)]))
    return fetchJson<import('./types').PagedResponse<import('./types').GithubReviewGroup>>(`${WEB_API_PREFIX}/reviews/sync/groups?${query}`)
  },
  async syncGroupMembers(snapshotId: number, params: Record<string, string | number | undefined>) {
    const query = new URLSearchParams(Object.entries(params).filter((entry): entry is [string, string | number] => entry[1] !== undefined).map(([key, value]) => [key, String(value)]))
    return fetchJson<import('./types').PagedResponse<import('./types').GithubReviewGroupMember>>(`${WEB_API_PREFIX}/reviews/sync/groups/${snapshotId}/members?${query}`)
  },
  async listSync(params: { status: string; namespaceId?: number; page?: number; size?: number; sortDirection?: 'ASC' | 'DESC' }) {
    const result = await client.GET('/api/v1/reviews/sync', {
      params: { query: { status: params.status, namespaceId: params.namespaceId,
        page: params.page ?? 0, size: params.size ?? 20,
        sortDirection: params.sortDirection ?? 'DESC' } },
      headers: withRequestHeaders(),
    })
    return unwrapOpenApiResponse<{ items: GithubSyncReviewQueueItem[]; total: number; page: number; size: number }>(
      result.data, result.error, result.response)
  },
  async getSyncSource(id: number): Promise<GithubSyncReviewSource> {
    return fetchJson<GithubSyncReviewSource>(`${WEB_API_PREFIX}/reviews/sync/${id}/source`)
  },
  async list(params: { status: string; namespaceId?: number; q?: string; reviewKind?: string; originType?: string; scanVerdict?: string; page?: number; size?: number; sortDirection?: 'ASC' | 'DESC' }) {
    const searchParams = new URLSearchParams()
    searchParams.set('status', params.status)
    if (params.q?.trim()) searchParams.set('q', params.q.trim())
    if (params.reviewKind && params.reviewKind !== 'ALL') searchParams.set('reviewKind', params.reviewKind)
    if (params.scanVerdict && params.scanVerdict !== 'ALL') searchParams.set('scanVerdict', params.scanVerdict)
    if (params.originType && params.originType !== 'ALL') searchParams.set('originType', params.originType)
    if (params.namespaceId !== undefined) {
      searchParams.set('namespaceId', String(params.namespaceId))
    }
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    searchParams.set('sortDirection', params.sortDirection ?? 'DESC')
    return fetchJson<{ items: ReviewTask[]; total: number; page: number; size: number }>(
      `${WEB_API_PREFIX}/reviews?${searchParams.toString()}`,
    )
  },

  async get(id: number): Promise<ReviewTask> {
    return fetchJson<ReviewTask>(`${WEB_API_PREFIX}/reviews/${id}`)
  },

  async listMyProgress(params: { subjectType?: string; status?: string; q?: string; page?: number; size?: number }) {
    const searchParams = new URLSearchParams()
    if (params.subjectType) searchParams.set('subjectType', params.subjectType)
    if (params.status) searchParams.set('status', params.status)
    if (params.q) searchParams.set('q', params.q)
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    return fetchJson<ReviewProgressPage>(
      `${WEB_API_PREFIX}/reviews/my-progress?${searchParams.toString()}`,
    )
  },

  async listMyAttempts(reviewTaskId: number): Promise<ReviewTask[]> {
    return fetchJson<ReviewTask[]>(`${WEB_API_PREFIX}/reviews/my-progress/${reviewTaskId}/attempts`)
  },

  async listAttempts(reviewTaskId: number): Promise<ReviewTask[]> {
    return fetchJson<ReviewTask[]>(`${WEB_API_PREFIX}/reviews/${reviewTaskId}/attempts`)
  },

  async getSkillDetail(id: number, includeDocumentation = true): Promise<ReviewSkillDetail> {
    return fetchJson<ReviewSkillDetail>(`${WEB_API_PREFIX}/reviews/${id}/skill-detail?includeDocumentation=${includeDocumentation}`)
  },

  async approve(id: number, comment?: string): Promise<void> {
    await fetchJson<void>(`${WEB_API_PREFIX}/reviews/${id}/approve`, {
      method: 'POST',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ comment }),
    })
  },

  async reject(id: number, comment: string): Promise<void> {
    await fetchJson<void>(`${WEB_API_PREFIX}/reviews/${id}/reject`, {
      method: 'POST',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ comment }),
    })
  },
}

export const promotionApi = {
  async getSourceState(sourceSkillId: number): Promise<PromotionSourceState> {
    return fetchJson<PromotionSourceState>(`${WEB_API_PREFIX}/promotions/source/${sourceSkillId}/state`)
  },

  async submit(request: { sourceSkillId: number; sourceVersionId: number; targetNamespaceId: number }): Promise<void> {
    await fetchJson<void>(`${WEB_API_PREFIX}/promotions`, {
      method: 'POST',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async list(params: { status?: PromotionStatus; page?: number; size?: number; sortBy?: PromotionSortBy; sortDirection?: PromotionSortDirection }) {
    const searchParams = new URLSearchParams()
    searchParams.set('status', params.status ?? 'PENDING')
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    if (params.sortBy) {
      searchParams.set('sortBy', params.sortBy)
    }
    if (params.sortDirection) {
      searchParams.set('sortDirection', params.sortDirection)
    }
    return fetchJson<{ items: PromotionTask[]; total: number; page: number; size: number }>(
      `${WEB_API_PREFIX}/promotions?${searchParams.toString()}`,
    )
  },

  async get(id: number): Promise<PromotionTask> {
    return fetchJson<PromotionTask>(`${WEB_API_PREFIX}/promotions/${id}`)
  },

  async approve(id: number, comment?: string): Promise<void> {
    await fetchJson<void>(`${WEB_API_PREFIX}/promotions/${id}/approve`, {
      method: 'POST',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ comment }),
    })
  },

  async reject(id: number, comment?: string): Promise<void> {
    await fetchJson<void>(`${WEB_API_PREFIX}/promotions/${id}/reject`, {
      method: 'POST',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ comment }),
    })
  },
}

export const promotionRevocationApi = {
  submit(sourceSkillId: number, reason: string): Promise<PromotionRevocation> {
    return fetchJson<PromotionRevocation>(`${WEB_API_PREFIX}/promotion-revocations`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ sourceSkillId, reason }),
    })
  },
  direct(sourceSkillId: number, reason: string): Promise<PromotionRevocation> {
    return fetchJson<PromotionRevocation>(`${WEB_API_PREFIX}/promotion-revocations/source/${sourceSkillId}/direct`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ sourceSkillId, reason }),
    })
  },
  approve(id: number, comment: string): Promise<PromotionRevocation> {
    return fetchJson<PromotionRevocation>(`${WEB_API_PREFIX}/promotion-revocations/${id}/approve`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ comment }),
    })
  },
  reject(id: number, comment: string): Promise<PromotionRevocation> {
    return fetchJson<PromotionRevocation>(`${WEB_API_PREFIX}/promotion-revocations/${id}/reject`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ comment }),
    })
  },
  pending(): Promise<PromotionRevocation[]> {
    return fetchJson<PromotionRevocation[]>(`${WEB_API_PREFIX}/promotion-revocations/pending`)
  },
  history(sourceSkillId: number): Promise<PromotionRevocation[]> {
    return fetchJson<PromotionRevocation[]>(`${WEB_API_PREFIX}/promotion-revocations/source/${sourceSkillId}/history`)
  },
  adminHistory(page: number, size: number): Promise<PagedResponse<PromotionRevocation>> {
    return fetchJson<PagedResponse<PromotionRevocation>>(`${WEB_API_PREFIX}/promotion-revocations/history?page=${page}&size=${size}`)
  },
}

export const reportApi = {
  async submitSkillReport(namespace: string, slug: string, request: { reason: string; details?: string }): Promise<void> {
    const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
    await fetchJson<void>(`${WEB_API_PREFIX}/skills/${cleanNamespace}/${encodeURIComponent(slug)}/reports`, {
      method: 'POST',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },

  async listSkillReports(params: { status?: string; page?: number; size?: number }) {
    const searchParams = new URLSearchParams()
    searchParams.set('status', params.status ?? 'PENDING')
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    return fetchJson<{ items: SkillReport[]; total: number; page: number; size: number }>(
      `/api/v1/admin/skill-reports?${searchParams.toString()}`,
    )
  },

  async resolveSkillReport(id: number, comment?: string, disposition: ReportDisposition = 'RESOLVE_ONLY'): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/skill-reports/${id}/resolve`, {
      method: 'POST',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ comment, disposition }),
    })
  },

  async dismissSkillReport(id: number, comment?: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/skill-reports/${id}/dismiss`, {
      method: 'POST',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ comment }),
    })
  },
}

export const governanceApi = {
  async getSummary(): Promise<GovernanceSummary> {
    return fetchJson<GovernanceSummary>(`${WEB_API_PREFIX}/governance/summary`)
  },

  async getInbox(params: { type?: string; page?: number; size?: number }) {
    const searchParams = new URLSearchParams()
    if (params.type) searchParams.set('type', params.type)
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    return fetchJson<PagedResponse<GovernanceInboxItem>>(
      `${WEB_API_PREFIX}/governance/inbox?${searchParams.toString()}`,
    )
  },

  async getActivity(params: { page?: number; size?: number }) {
    const searchParams = new URLSearchParams()
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    return fetchJson<PagedResponse<GovernanceActivityItem>>(
      `${WEB_API_PREFIX}/governance/activity?${searchParams.toString()}`,
    )
  },

  async getNotifications(params: { page?: number; size?: number }): Promise<PagedResponse<GovernanceNotification>> {
    const searchParams = new URLSearchParams()
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    return fetchJson<PagedResponse<GovernanceNotification>>(`${WEB_API_PREFIX}/governance/notifications?${searchParams.toString()}`)
  },

  async markNotificationRead(id: number): Promise<GovernanceNotification> {
    return fetchJson<GovernanceNotification>(`${WEB_API_PREFIX}/governance/notifications/${id}/read`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    })
  },

  async rebuildSearchIndex(): Promise<void> {
    await fetchJson<void>('/api/v1/admin/search/rebuild', {
      method: 'POST',
      headers: getCsrfHeaders(),
    })
  },
}

export const meApi = {
  async getSkills(params?: { page?: number; size?: number; filter?: string; q?: string; namespace?: string }): Promise<{ items: SkillSummary[]; total: number; page: number; size: number }> {
    const searchParams = new URLSearchParams()
    searchParams.set('page', String(params?.page ?? 0))
    searchParams.set('size', String(params?.size ?? 10))
    if (params?.filter) {
      searchParams.set('filter', params.filter)
    }
    if (params?.q) {
      searchParams.set('q', params.q)
    }
    if (params?.namespace) {
      searchParams.set('namespace', params.namespace)
    }
    return fetchJson<{ items: SkillSummary[]; total: number; page: number; size: number }>(`${WEB_API_PREFIX}/me/skills?${searchParams.toString()}`)
  },

  async getStarsPage(params?: { page?: number; size?: number }): Promise<{ items: SkillSummary[]; total: number; page: number; size: number }> {
    const searchParams = new URLSearchParams()
    searchParams.set('page', String(params?.page ?? 0))
    searchParams.set('size', String(params?.size ?? 12))
    return fetchJson<{ items: SkillSummary[]; total: number; page: number; size: number }>(`${WEB_API_PREFIX}/me/stars?${searchParams.toString()}`)
  },

  async getStars(): Promise<SkillSummary[]> {
    const items: SkillSummary[] = []
    let page = 0
    const size = 100
    let hasMore = true

    while (hasMore) {
      const response = await meApi.getStarsPage({ page, size })
      items.push(...response.items)

      hasMore = (page + 1) * response.size < response.total && response.items.length > 0
      page += 1
    }

    return items
  },

  async getSubscriptionsPage(params?: { page?: number; size?: number }): Promise<{ items: SkillSummary[]; total: number; page: number; size: number }> {
    const searchParams = new URLSearchParams()
    searchParams.set('page', String(params?.page ?? 0))
    searchParams.set('size', String(params?.size ?? 12))
    return fetchJson<{ items: SkillSummary[]; total: number; page: number; size: number }>(`${WEB_API_PREFIX}/me/subscriptions?${searchParams.toString()}`)
  },

  async getSubscriptions(): Promise<SkillSummary[]> {
    const items: SkillSummary[] = []
    let page = 0
    const size = 100
    let hasMore = true

    while (hasMore) {
      const response = await meApi.getSubscriptionsPage({ page, size })
      items.push(...response.items)

      hasMore = (page + 1) * response.size < response.total && response.items.length > 0
      page++
    }

    return items
  },
}

export const profileApi = {
  async getProfile(): Promise<{
    displayName: string
    avatarUrl: string | null
    email: string | null
    pendingChanges: {
      status: string
      changes: Record<string, string>
      reviewComment: string | null
      createdAt: string
    } | null
    fieldPolicies: Record<string, { editable: boolean; requiresReview: boolean }>
  }> {
    return fetchJson('/api/v1/user/profile')
  },
  async updateProfile(request: Record<string, string>): Promise<{
    status: string
    appliedFields?: Record<string, string>
    pendingFields?: Record<string, string>
  }> {
    return fetchJson<{ status: string; appliedFields?: Record<string, string>; pendingFields?: Record<string, string> }>('/api/v1/user/profile', {
      method: 'PATCH',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(request),
    })
  },
}

export const adminApi = {
  async getNamespaces(params: { keyword?: string; status?: string; type?: string; page?: number; size?: number }): Promise<AdminNamespaceList> {
    const searchParams = new URLSearchParams()
    if (params.keyword) searchParams.set('keyword', params.keyword)
    if (params.status) searchParams.set('status', params.status)
    if (params.type) searchParams.set('type', params.type)
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    return fetchJson<AdminNamespaceList>(`/api/v1/admin/namespaces?${searchParams.toString()}`)
  },

  async getNamespace(slug: string): Promise<AdminNamespace> {
    return fetchJson<AdminNamespace>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}`)
  },

  async getNamespaceMembers(slug: string, params?: { page?: number; size?: number }): Promise<PagedResponse<NamespaceMember>> {
    const searchParams = new URLSearchParams()
    searchParams.set('page', String(params?.page ?? 0))
    searchParams.set('size', String(params?.size ?? 20))
    return fetchJson<PagedResponse<NamespaceMember>>(
      `/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/members?${searchParams.toString()}`,
    )
  },

  async searchNamespaceMemberCandidates(slug: string, search: string, size = 10): Promise<NamespaceCandidateUser[]> {
    const searchParams = new URLSearchParams({
      search: search.trim(),
      size: String(size),
    })
    return fetchJson<NamespaceCandidateUser[]>(
      `/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/member-candidates?${searchParams.toString()}`,
    )
  },

  async addNamespaceMember(slug: string, request: { userId: string; role: string }): Promise<NamespaceMember> {
    return fetchJson<NamespaceMember>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/members`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({
        userId: request.userId.trim(),
        role: request.role,
      }),
    })
  },

  async batchAddNamespaceMembers(slug: string, members: Array<{ userId: string; role: string }>): Promise<BatchMemberResponse> {
    return fetchJson<BatchMemberResponse>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/members/batch`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ members }),
    })
  },

  async updateNamespaceMemberRole(slug: string, userId: string, role: string): Promise<NamespaceMember> {
    return fetchJson<NamespaceMember>(
      `/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/members/${encodeURIComponent(userId)}/role`,
      {
        method: 'PUT',
        headers: await ensureCsrfHeaders({
          'Content-Type': 'application/json',
        }),
        body: JSON.stringify({ role }),
      },
    )
  },

  async removeNamespaceMember(slug: string, userId: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/members/${encodeURIComponent(userId)}`, {
      method: 'DELETE',
      headers: await ensureCsrfHeaders(),
    })
  },

  async transferNamespaceOwnership(slug: string, newOwnerUserId: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/transfer-ownership`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ newOwnerId: newOwnerUserId.trim() }),
    })
  },

  async freezeNamespace(slug: string, reason?: string): Promise<AdminNamespace> {
    return fetchJson<AdminNamespace>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/freeze`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(reason?.trim() ? { reason: reason.trim() } : {}),
    })
  },

  async unfreezeNamespace(slug: string): Promise<AdminNamespace> {
    return fetchJson<AdminNamespace>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/unfreeze`, {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },

  async archiveNamespace(slug: string, reason?: string): Promise<AdminNamespace> {
    return fetchJson<AdminNamespace>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/archive`, {
      method: 'POST',
      headers: await ensureCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify(reason?.trim() ? { reason: reason.trim() } : {}),
    })
  },

  async restoreNamespace(slug: string): Promise<AdminNamespace> {
    return fetchJson<AdminNamespace>(`/api/v1/admin/namespaces/${normalizeNamespaceSlug(slug)}/restore`, {
      method: 'POST',
      headers: await ensureCsrfHeaders(),
    })
  },

  async getUsers(params: { search?: string; status?: string; page?: number; size?: number }) {
    const searchParams = new URLSearchParams()
    if (params.search) searchParams.set('search', params.search)
    if (params.status) searchParams.set('status', params.status)
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    const response = await fetchJson<{
      items: Array<{
        id: string
        username: string
        email?: string
        platformRoles?: string[]
        status: string
        createdAt: string
      }>
      total: number
      page: number
      size: number
    }>(
      `/api/v1/admin/users?${searchParams.toString()}`,
    )
    return {
      ...response,
      items: response.items
        .filter((user) => user.id && user.username && user.status && user.createdAt)
        .map((user) => ({
          userId: user.id,
          username: user.username,
          email: user.email,
          platformRoles: user.platformRoles ?? [],
          status: user.status,
          createdAt: user.createdAt,
        })),
    }
  },

  async updateUserRole(userId: string, role: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/users/${userId}/role`, {
      method: 'PUT',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ role }),
    })
  },

  async updateUserStatus(userId: string, status: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/users/${userId}/status`, {
      method: 'PUT',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ status }),
    })
  },

  async approveUser(userId: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/users/${userId}/approve`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    })
  },

  async disableUser(userId: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/users/${userId}/disable`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    })
  },

  async enableUser(userId: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/users/${userId}/enable`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    })
  },

  async triggerPasswordReset(userId: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/users/${userId}/password-reset`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    })
  },

  async getAuditLogs(params: {
    action?: string
    userId?: string
    requestId?: string
    ipAddress?: string
    resourceType?: string
    resourceId?: string
    startTime?: string
    endTime?: string
    page?: number
    size?: number
  }) {
    const searchParams = new URLSearchParams()
    if (params.action) searchParams.set('action', params.action)
    if (params.userId) searchParams.set('userId', params.userId)
    if (params.requestId) searchParams.set('requestId', params.requestId)
    if (params.ipAddress) searchParams.set('ipAddress', params.ipAddress)
    if (params.resourceType) searchParams.set('resourceType', params.resourceType)
    if (params.resourceId) searchParams.set('resourceId', params.resourceId)
    if (params.startTime) searchParams.set('startTime', params.startTime)
    if (params.endTime) searchParams.set('endTime', params.endTime)
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    return fetchJson<{ items: AuditLogItem[]; total: number; page: number; size: number }>(
      `/api/v1/admin/audit-logs?${searchParams.toString()}`,
    )
  },

  async hideSkill(skillId: number, reason?: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/skills/${skillId}/hide`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ reason }),
    })
  },

  async unhideSkill(skillId: number): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/skills/${skillId}/unhide`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    })
  },

  async yankVersion(versionId: number, reason?: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/skills/versions/${versionId}/yank`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ reason }),
    })
  },

  async getProfileReviews(params: { status?: string; page?: number; size?: number; sortDirection?: 'ASC' | 'DESC' }) {
    const searchParams = new URLSearchParams()
    if (params.status) searchParams.set('status', params.status)
    searchParams.set('page', String(params.page ?? 0))
    searchParams.set('size', String(params.size ?? 20))
    searchParams.set('sortDirection', params.sortDirection ?? 'DESC')
    const response = await fetchJson<{
      items: Array<{
        id: number
        userId: string
        username: string
        currentDisplayName: string | null
        requestedDisplayName: string | null
        status: string
        machineResult: string | null
        reviewerId: string | null
        reviewerName: string | null
        reviewComment: string | null
        createdAt: string
        reviewedAt: string | null
      }>
      total: number
      page: number
      size: number
    }>(`/api/v1/admin/profile-reviews?${searchParams}`)

    return {
      ...response,
      totalElements: response.total,
      totalPages: response.size > 0 ? Math.ceil(response.total / response.size) : 0,
    }
  },

  async approveProfileReview(id: number): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/profile-reviews/${id}/approve`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    })
  },

  async rejectProfileReview(id: number, comment: string): Promise<void> {
    await fetchJson<void>(`/api/v1/admin/profile-reviews/${id}/reject`, {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ comment }),
    })
  },
}

export const notificationApi = {
  async list(params: { page?: number; size?: number; category?: string }) {
    const searchParams = new URLSearchParams()
    if (params.page !== undefined) searchParams.set('page', String(params.page))
    if (params.size !== undefined) searchParams.set('size', String(params.size))
    if (params.category) searchParams.set('category', params.category)
    return fetchJson<{ items: NotificationItem[]; total: number; page: number; size: number }>(
      `${WEB_API_PREFIX}/notifications?${searchParams.toString()}`,
    )
  },

  async getUnreadCount() {
    return fetchJson<NotificationUnreadCount>(`${WEB_API_PREFIX}/notifications/unread-count`)
  },

  async markRead(id: number) {
    await fetchJson<void>(`${WEB_API_PREFIX}/notifications/${id}/read`, {
      method: 'PUT',
      headers: getCsrfHeaders(),
    })
  },

  async markAllRead() {
    return fetchJson<{ count: number }>(`${WEB_API_PREFIX}/notifications/read-all`, {
      method: 'PUT',
      headers: getCsrfHeaders(),
    })
  },

  async deleteRead(id: number) {
    await fetchJson<void>(`${WEB_API_PREFIX}/notifications/${id}`, {
      method: 'DELETE',
      headers: getCsrfHeaders(),
    })
  },

  async getPreferences() {
    return fetchJson<NotificationPreferenceItem[]>(`${WEB_API_PREFIX}/notification-preferences`)
  },

  async updatePreferences(preferences: NotificationPreferenceItem[]) {
    await fetchJson<void>(`${WEB_API_PREFIX}/notification-preferences`, {
      method: 'PUT',
      headers: getCsrfHeaders({
        'Content-Type': 'application/json',
      }),
      body: JSON.stringify({ preferences }),
    })
  },
}

export const evalApi = {
  async listDatasets(skillId: number, signal?: AbortSignal): Promise<EvalDataset[]> {
    const result = await client.GET('/api/web/eval/datasets', {
      params: { query: { skillId } },
      headers: withRequestHeaders(),
      signal,
    })
    return unwrapOpenApiResponse<EvalDataset[]>(result.data, result.error, result.response)
  },

  async getDatasetSnapshot(datasetId: number, signal?: AbortSignal): Promise<EvalDatasetSnapshot> {
    const result = await client.GET('/api/web/eval/datasets/{datasetId}/snapshot', {
      params: { path: { datasetId } },
      headers: withRequestHeaders(),
      signal,
    })
    return unwrapOpenApiResponse<EvalDatasetSnapshot>(result.data, result.error, result.response)
  },

  async createCustomDataset(body: CreateCustomEvalDatasetInput): Promise<EvalDataset> {
    const result = await client.POST('/api/web/eval/datasets/custom', {
      body,
      headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<EvalDataset>(result.data, result.error, result.response)
  },

  async generateAutoDataset(body: GenerateAutoEvalDatasetInput): Promise<EvalDataset> {
    const result = await client.POST('/api/web/eval/datasets/auto', {
      body,
      headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<EvalDataset>(result.data, result.error, result.response)
  },

  async listTasks(skillId: number, signal?: AbortSignal): Promise<EvalTask[]> {
    const result = await client.GET('/api/web/eval/tasks', {
      params: { query: { skillId } },
      headers: withRequestHeaders(),
      signal,
    })
    return unwrapOpenApiResponse<EvalTask[]>(result.data, result.error, result.response)
  },

  async getTask(taskId: number, signal?: AbortSignal): Promise<EvalTask> {
    const result = await client.GET('/api/web/eval/tasks/{taskId}', {
      params: { path: { taskId } },
      headers: withRequestHeaders(),
      signal,
    })
    return unwrapOpenApiResponse<EvalTask>(result.data, result.error, result.response)
  },

  async createTask(body: CreateEvalTaskInput): Promise<EvalTask> {
    const result = await client.POST('/api/web/eval/tasks', {
      body,
      headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<EvalTask>(result.data, result.error, result.response)
  },

  async cancelTask(taskId: number): Promise<EvalTask> {
    const result = await client.POST('/api/web/eval/tasks/{taskId}/cancel', {
      params: { path: { taskId } },
      headers: await ensureCsrfHeaders(),
    })
    return unwrapOpenApiResponse<EvalTask>(result.data, result.error, result.response)
  },

  async readTaskLogs(
    taskId: number,
    params?: { offset?: number; maxBytes?: number },
    signal?: AbortSignal,
  ): Promise<EvalLogChunk> {
    const result = await client.GET('/api/web/eval/tasks/{taskId}/logs', {
      params: {
        path: { taskId },
        query: {
          offset: params?.offset,
          maxBytes: params?.maxBytes,
        },
      },
      headers: withRequestHeaders(),
      signal,
    })
    return unwrapOpenApiResponse<EvalLogChunk>(result.data, result.error, result.response)
  },

  async getTaskReport(taskId: number, signal?: AbortSignal): Promise<EvalReport> {
    const result = await client.GET('/api/web/eval/tasks/{taskId}/report', {
      params: { path: { taskId } },
      headers: withRequestHeaders(),
      signal,
    })
    return unwrapOpenApiResponse<EvalReport>(result.data, result.error, result.response)
  },

  async getTaskTrajectory(taskId: number, signal?: AbortSignal): Promise<EvalTrajectory> {
    const result = await client.GET('/api/web/eval/tasks/{taskId}/trajectory', {
      params: { path: { taskId } },
      headers: withRequestHeaders(),
      signal,
    })
    return unwrapOpenApiResponse<EvalTrajectory>(result.data, result.error, result.response)
  },
}
