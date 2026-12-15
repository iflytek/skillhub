import { History, Pause, Play, Plus, RefreshCw, ShieldCheck, Trash2 } from 'lucide-react'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'
import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  organizationNamespaceEntitlementApi,
  type EntitlementIndex,
  type EntitlementMapping,
  type EntitlementRun,
  type OrganizationDirectoryEmployeeAccess,
} from '@/api/client'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/ui/dialog'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { toast } from '@/shared/lib/toast'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { ApiError } from '@/shared/lib/api-error'
import { directoryEmployeeAccessKey, useDirectoryEmployeeAccess } from './organization-directory-employee-queries'
import { DirectoryReadFailure } from './organization-directory-reconciliation'

type Props = {
  viewerId: string
  organizationId: string
  targetMappingId?: string
  employeeMembershipId?: string
  targetRunId?: string
  sourceFilter?: string
  onClearSource?: () => void
}

type Editor =
  | { mode: 'create'; connectionId?: string }
  | { mode: 'edit'; mapping: MappingView }

type NamespaceRole = 'OWNER' | 'ADMIN' | 'MEMBER'
type MappingStatus = 'ACTIVE' | 'SUSPENDED' | 'ARCHIVED'
type ChangeView = {
  action: 'ADD' | 'UPDATE' | 'REMOVE'
  userId?: string
  membershipId?: string
  displayName?: string
  namespaceId: number
  namespaceRole: NamespaceRole
}
type MappingView = {
  id: string
  connectionId: string
  connectionProtocol?: string
  externalGroupId: string
  groupDisplayName?: string
  namespaceId: number
  namespaceSlug: string
  namespaceDisplayName?: string
  namespaceRole: NamespaceRole
  status: MappingStatus
  revision: number
  latestRunStatus?: string
  manageable: boolean
  createdAt?: string
  updatedAt?: string
}
type GroupView = { externalId: string; displayName?: string; memberCount: number }
type ConnectionView = { id: string; protocol: string; groups: GroupView[] }
type NamespaceView = {
  id: number
  slug: string
  displayName: string
  canGrantOwner: boolean
}
type IndexView = {
  manageable: boolean
  mappings: MappingView[]
  connections: ConnectionView[]
  namespaces: NamespaceView[]
  candidateLimit: number
  groupCandidatesTruncated: boolean
  namespaceCandidatesTruncated: boolean
}
type RunView = {
  id: string
  mappingId: string
  status: string
  mappingRevision: number
  sourceRevision: string
  namespaceRevision: number
  changes: ChangeView[]
  errorCode?: string
  expiresAt?: string
  createdAt: string
  appliedAt?: string
}

function normalizeIndex(index: EntitlementIndex): IndexView {
  return {
    manageable: index.manageable === true,
    mappings: (index.mappings ?? []).map((mapping) => ({
      id: mapping.id ?? '',
      connectionId: mapping.connectionId ?? '',
      connectionProtocol: mapping.connectionProtocol,
      externalGroupId: mapping.externalGroupId ?? '',
      groupDisplayName: mapping.groupDisplayName,
      namespaceId: mapping.namespaceId ?? 0,
      namespaceSlug: mapping.namespaceSlug ?? '',
      namespaceDisplayName: mapping.namespaceDisplayName,
      namespaceRole: (mapping.namespaceRole ?? 'MEMBER') as NamespaceRole,
      status: (mapping.status ?? 'ACTIVE') as MappingStatus,
      revision: mapping.revision ?? 0,
      latestRunStatus: mapping.latestRunStatus,
      manageable: mapping.manageable === true,
      createdAt: mapping.createdAt,
      updatedAt: mapping.updatedAt,
    })),
    connections: (index.connections ?? []).map((connection) => ({
      id: connection.id ?? '',
      protocol: connection.protocol ?? '',
      groups: (connection.groups ?? []).map((group) => ({
        externalId: group.externalId ?? '',
        displayName: group.displayName,
        memberCount: group.memberCount ?? 0,
      })),
    })),
    namespaces: (index.namespaces ?? []).map((namespace) => ({
      id: namespace.id ?? 0,
      slug: namespace.slug ?? '',
      displayName: namespace.displayName ?? namespace.slug ?? '',
      canGrantOwner: namespace.canGrantOwner === true,
    })),
    candidateLimit: index.candidateLimit ?? 200,
    groupCandidatesTruncated: index.groupCandidatesTruncated === true,
    namespaceCandidatesTruncated: index.namespaceCandidatesTruncated === true,
  }
}

function normalizeRun(run: Awaited<ReturnType<typeof organizationNamespaceEntitlementApi.preview>>): RunView {
  return {
    id: run.id ?? '',
    mappingId: run.mappingId ?? '',
    status: run.status ?? '',
    mappingRevision: run.mappingRevision ?? 0,
    sourceRevision: run.sourceRevision ?? '',
    namespaceRevision: run.namespaceRevision ?? 0,
    changes: (run.changes ?? []).map((change) => ({
      action: (change.action ?? 'ADD') as ChangeView['action'],
      userId: change.userId ?? undefined,
      membershipId: change.membershipId ?? undefined,
      displayName: change.displayName,
      namespaceId: change.namespaceId ?? 0,
      namespaceRole: (change.namespaceRole ?? 'MEMBER') as NamespaceRole,
    })),
    errorCode: run.errorCode,
    expiresAt: run.expiresAt,
    createdAt: run.createdAt ?? '',
    appliedAt: run.appliedAt,
  }
}

export function entitlementKey(viewerId: string, organizationId: string) {
  return ['organizations', viewerId, 'detail', organizationId, 'namespace-entitlements'] as const
}

export function OrganizationNamespaceEntitlements({ viewerId, organizationId, targetMappingId, employeeMembershipId, targetRunId, sourceFilter, onClearSource }: Props) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [editor, setEditor] = useState<Editor>()
  const [preview, setPreview] = useState<{ mapping: MappingView; run: RunView }>()
  const [historyMappingId, setHistoryMappingId] = useState(targetRunId ? targetMappingId : undefined)
  const [selectedRunId, setSelectedRunId] = useState(targetRunId)
  const [archiveTarget, setArchiveTarget] = useState<MappingView>()
  const previewTrigger = useRef<HTMLButtonElement>(null)
  const historyTrigger = useRef<HTMLButtonElement>(null)
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => {
    if (targetMappingId) heading.current?.focus()
  }, [targetMappingId])
  const key = entitlementKey(viewerId, organizationId)
  const index = useQuery({
    queryKey: key,
    queryFn: async ({ signal }) => normalizeIndex(await organizationNamespaceEntitlementApi.list(organizationId, signal)),
    refetchOnWindowFocus: true,
    refetchOnMount: targetMappingId ? 'always' : undefined,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const scope = { viewerId, organizationId }
  const employeeAccess = useDirectoryEmployeeAccess(scope, employeeMembershipId)
  const employeeProjection = !employeeAccess.error && employeeAccess.isFetchedAfterMount && !employeeAccess.data?.namespacesUnavailable
    ? employeeAccess.data?.namespaces?.find((namespace) => namespace.directory?.some((mapping) => mapping.mappingId === targetMappingId))
      ?.directory?.find((mapping) => mapping.mappingId === targetMappingId) : undefined
  const employeeReadFailed = !!employeeMembershipId && (employeeAccess.error || employeeAccess.data?.namespacesUnavailable)
  const employeeLoading = !!employeeMembershipId && !employeeReadFailed && !employeeAccess.isFetchedAfterMount
  const refresh = (mappingId?: string) => Promise.all([
    queryClient.invalidateQueries({ queryKey: key, exact: true }),
    queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId), exact: true }),
    queryClient.invalidateQueries({ queryKey: mappingId ? [...key, 'runs', mappingId] : [...key, 'runs'] }),
    queryClient.invalidateQueries({
      queryKey: directoryEmployeeAccessKey(scope),
      predicate: mappingId ? (query) => query.queryKey.at(-1) === employeeMembershipId
        || (queryClient.getQueryData<OrganizationDirectoryEmployeeAccess>(query.queryKey)?.namespaces?.some((namespace) =>
          namespace.directory?.some((source) => source.mappingId === mappingId)) ?? false) : undefined,
    }),
  ])
  const mutation = useMutation({
    mutationFn: ({ action }: { action: () => Promise<EntitlementRun | EntitlementMapping>; mappingId: string }) => action(),
    meta: targetMappingId ? { skipGlobalErrorHandler: true } : undefined,
    onSuccess: async (_, { mappingId }) => { await refresh(mappingId) },
    onError: (error, { mappingId }) => {
      if (error instanceof ApiError && [401, 403, 404, 409].includes(error.status)) void refresh(mappingId)
    },
  })
  const data = index.error || (targetMappingId && !index.isFetchedAfterMount) ? undefined : index.data
  const mappings = targetMappingId ? data?.mappings.filter((mapping) => mapping.id === targetMappingId
    && (!employeeMembershipId || employeeProjection)) : sourceFilter ? data?.mappings.filter((mapping) => mapping.connectionId === sourceFilter) : data?.mappings
  const currentPreviewMapping = preview && mappings?.find((mapping) => mapping.id === preview.mapping.id)
  const historyMapping = mappings?.find((mapping) => mapping.id === historyMappingId)
  const currentArchiveMapping = archiveTarget && mappings?.find((mapping) => mapping.id === archiveTarget.id)
  const targetDenied = targetMappingId && index.error instanceof ApiError && [401, 403, 404].includes(index.error.status)

  const runAction = (mapping: MappingView, action: () => Promise<EntitlementMapping>, successKey: string) => {
    mutation.mutate({ action, mappingId: mapping.id }, {
      onSuccess: () => toast.success(t(successKey)),
    })
  }

  const previewMapping = (mapping: MappingView) => {
    mutation.mutate(
      { action: () => organizationNamespaceEntitlementApi.preview(organizationId, mapping.id), mappingId: mapping.id },
      {
        onSuccess: (run) => {
          if ('mappingId' in run) setPreview({ mapping, run: normalizeRun(run) })
        },
      },
    )
  }

  function closeHistory() {
    setHistoryMappingId(undefined)
    setSelectedRunId(undefined)
  }

  return (
    <section className="space-y-4 border-t pt-6" aria-labelledby="namespace-entitlements-heading">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <h3 ref={heading} id="namespace-entitlements-heading" tabIndex={-1} className="flex scroll-mt-24 items-center gap-2 text-base font-semibold">
            <ShieldCheck className="size-4" aria-hidden="true" />
            {t('namespaceEntitlements.title')}
          </h3>
          <p className="max-w-2xl text-sm text-muted-foreground">{t('namespaceEntitlements.description')}</p>
          <p className="max-w-2xl text-xs text-muted-foreground">{t('namespaceEntitlements.manualBoundary')}</p>
          <p className="max-w-2xl text-xs text-muted-foreground">{t('namespaceEntitlements.suspensionBoundary')}</p>
        </div>
        {data?.manageable && !targetMappingId && data.connections.length > 0 && data.namespaces.length > 0 ? (
          <Button type="button" size="sm" onClick={() => setEditor({ mode: 'create', connectionId: sourceFilter })}>
            <Plus className="size-4" aria-hidden="true" />
            {t('namespaceEntitlements.add')}
          </Button>
        ) : data && !data.manageable ? (
          <span className="rounded-full bg-muted px-3 py-1 text-xs text-muted-foreground">
            {t('namespaceEntitlements.readOnly')}
          </span>
        ) : null}
      </div>
      {!targetMappingId && data?.manageable && (data.connections.length === 0 || data.namespaces.length === 0) ? (
        <p className="text-sm text-muted-foreground">{t('namespaceEntitlements.noCandidates')}</p>
      ) : null}
      {!targetMappingId && (data?.groupCandidatesTruncated || data?.namespaceCandidatesTruncated) ? (
        <p role="status" className="rounded-lg border border-amber-300/60 bg-amber-50 px-3 py-2 text-sm text-amber-900 dark:border-amber-900 dark:bg-amber-950/40 dark:text-amber-200">
          {t('namespaceEntitlements.candidateLimitReached', { limit: data.candidateLimit })}
        </p>
      ) : null}

      {targetDenied ? <p role="status" className="text-sm text-muted-foreground">{t('organizationDirectoryEmployees.mappingUnavailable')}</p> : null}
      {index.error && !targetDenied ? <DirectoryReadFailure label={t(index.error instanceof ApiError && [401, 403].includes(index.error.status)
        ? 'apiError.forbidden' : targetMappingId ? 'organizationDirectoryEmployees.mappingReadFailed' : 'namespaceEntitlements.loadFailed')}
        retry={() => void index.refetch()} /> : null}
      {mutation.error ? (
        <p role="alert" className="break-words text-sm text-destructive">{targetMappingId
          ? t(mutation.error instanceof ApiError && [401, 403].includes(mutation.error.status) ? 'apiError.forbidden' : 'organizationDirectoryEmployees.mappingActionFailed')
          : mutation.error.message}</p>
      ) : null}
      {!index.error && employeeReadFailed ? <DirectoryReadFailure label={t('organizationDirectoryEmployees.accessFailed')}
        retry={() => void employeeAccess.refetch()} /> : null}
      {(!data && !index.error) || employeeLoading ? (
        <p role="status" className="text-sm text-muted-foreground">{t('namespaceEntitlements.loading')}</p>
      ) : null}
      {data && targetMappingId && !mappings?.length && !employeeLoading && !employeeReadFailed ? (
        <p role="status" className="text-sm text-muted-foreground">{t('organizationDirectoryEmployees.mappingUnavailable')}</p>
      ) : null}
      {sourceFilter && <div className="flex flex-wrap items-center gap-2 text-sm">
        <span className="break-all">{t('ldapSync.mappingFilter', { source: sourceFilter })}</span>
        <Button size="sm" variant="outline" onClick={onClearSource}>{t('ldapSync.reset')}</Button>
      </div>}
      {data && !targetMappingId && !mappings?.length ? (
        <div className="rounded-lg border border-dashed px-4 py-6 text-center">
          <p className="text-sm font-medium">{t('namespaceEntitlements.empty')}</p>
          <p className="mt-1 text-sm text-muted-foreground">{t('namespaceEntitlements.emptyHint')}</p>
        </div>
      ) : null}
      <div className="space-y-3">
        {data && mappings?.map((mapping) => (
          <Card key={mapping.id} className="p-4">
            <div className="flex flex-wrap items-start justify-between gap-4">
              <div className="min-w-0 space-y-1">
                <p className="truncate font-medium">
                  {mapping.groupDisplayName ?? mapping.externalGroupId}
                </p>
                <p className="truncate text-xs text-muted-foreground">
                  {t('namespaceEntitlements.group')}: {mapping.externalGroupId}
                </p>
                <p className="text-sm">
                  <span className="font-medium">{mapping.namespaceSlug}</span>
                  <span className="text-muted-foreground">
                    {' · '}{t(`namespaceEntitlements.roles.${mapping.namespaceRole}`)}
                  </span>
                </p>
                <div className="flex flex-wrap gap-2 pt-1 text-xs">
                  <StatusLabel
                    tone={mapping.status === 'ACTIVE' ? 'success' : 'muted'}
                    text={t(`namespaceEntitlements.mappingStatus.${mapping.status}`)}
                  />
                  {mapping.status === 'ACTIVE' && mapping.latestRunStatus ? (
                    <StatusLabel
                      tone={runTone(mapping.latestRunStatus)}
                      text={t(`namespaceEntitlements.runStatus.${mapping.latestRunStatus}`)}
                    />
                  ) : null}
                </div>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                <Button type="button" size="sm" variant="ghost" disabled={mutation.isPending}
                  onClick={(event) => {
                    historyTrigger.current = event.currentTarget
                    setHistoryMappingId(mapping.id)
                  }}>
                  <History className="size-4" aria-hidden="true" />
                  {t('namespaceEntitlements.history')}
                </Button>
                {data.manageable && mapping.manageable && mapping.status === 'ACTIVE' ? (
                  <>
                    <Button type="button" size="sm" variant="outline" disabled={mutation.isPending}
                      onClick={() => setEditor({ mode: 'edit', mapping })}>
                      {t('namespaceEntitlements.edit')}
                    </Button>
                    <Button type="button" size="sm" disabled={mutation.isPending || index.isFetching || employeeAccess.isFetching
                      || (!!employeeMembershipId && !employeeProjection?.canManage)}
                      onClick={(event) => {
                        previewTrigger.current = event.currentTarget
                        previewMapping(mapping)
                      }}>
                      <RefreshCw className="size-4" aria-hidden="true" />
                      {t('namespaceEntitlements.preview')}
                    </Button>
                    <Button type="button" size="sm" variant="ghost" disabled={mutation.isPending}
                      onClick={() => runAction(
                        mapping,
                        () => organizationNamespaceEntitlementApi.suspend(organizationId, mapping.id),
                        'namespaceEntitlements.suspended',
                      )}>
                      <Pause className="size-4" aria-hidden="true" />
                      {t('namespaceEntitlements.suspend')}
                    </Button>
                    <Button type="button" size="sm" variant="ghost"
                      className="text-destructive hover:text-destructive" disabled={mutation.isPending}
                      onClick={() => {
                        mutation.reset()
                        setArchiveTarget(mapping)
                      }}>
                      <Trash2 className="size-4" aria-hidden="true" />
                      {t('namespaceEntitlements.remove')}
                    </Button>
                  </>
                ) : null}
                {data.manageable && mapping.manageable && mapping.status === 'SUSPENDED' ? (
                  <>
                    <Button type="button" size="sm" variant="outline" disabled={mutation.isPending}
                      onClick={() => runAction(
                        mapping,
                        () => organizationNamespaceEntitlementApi.resume(organizationId, mapping.id),
                        'namespaceEntitlements.resumed',
                      )}>
                      <Play className="size-4" aria-hidden="true" />
                      {t('namespaceEntitlements.resume')}
                    </Button>
                    <Button type="button" size="sm" variant="ghost"
                      className="text-destructive hover:text-destructive" disabled={mutation.isPending}
                      onClick={() => {
                        mutation.reset()
                        setArchiveTarget(mapping)
                      }}>
                      <Trash2 className="size-4" aria-hidden="true" />
                      {t('namespaceEntitlements.remove')}
                    </Button>
                  </>
                ) : null}
              </div>
            </div>
          </Card>
        ))}
      </div>

      {editor && data?.manageable && (editor.mode === 'create' || mappings?.some((mapping) => mapping.id === editor.mapping.id && mapping.manageable)) ? (
        <MappingEditor
          editor={editor}
          data={data}
          organizationId={organizationId}
          pending={mutation.isPending}
          onClose={() => {
            mutation.reset()
            setEditor(undefined)
          }}
          onSaved={() => {
            void refresh(editor.mode === 'edit' ? editor.mapping.id : undefined)
            setEditor(undefined)
            toast.success(t(editor.mode === 'create'
              ? 'namespaceEntitlements.created'
              : 'namespaceEntitlements.updated'))
          }}
        />
      ) : null}
      {preview && currentPreviewMapping ? (
        <PreviewDialog
          key={preview.run.id}
          preview={preview}
          scope={scope}
          employeeMembershipId={employeeMembershipId}
          evidence={employeeProjection?.latestRunId === preview.run.id ? employeeProjection : undefined}
          canApply={data?.manageable === true && currentPreviewMapping.manageable && currentPreviewMapping.status === 'ACTIVE'
            && (!employeeMembershipId || employeeProjection?.canManage === true)}
          revisionChanged={preview.run.mappingRevision !== currentPreviewMapping.revision}
          pending={mutation.isPending || index.isFetching || employeeAccess.isFetching}
          onClose={() => {
            mutation.reset()
            setPreview(undefined)
          }}
          onRejected={() => { void refresh(currentPreviewMapping.id) }}
          restoreFocus={(event) => {
            event.preventDefault()
            if (previewTrigger.current?.isConnected) previewTrigger.current.focus()
            else heading.current?.focus()
          }}
          onApplied={() => {
            void refresh(currentPreviewMapping.id)
            setPreview(undefined)
            toast.success(t('namespaceEntitlements.applied'))
          }}
        />
      ) : null}
      {historyMapping ? (
        <HistoryDialog key={historyMapping.id} scope={scope} mapping={historyMapping} selectedRunId={selectedRunId}
          onClose={closeHistory} restoreFocus={(event) => {
            event.preventDefault()
            if (historyTrigger.current?.isConnected) historyTrigger.current.focus()
            else heading.current?.focus()
          }} />
      ) : null}
      {archiveTarget && data?.manageable && currentArchiveMapping?.manageable ? (
        <ConfirmDialog
          open
          variant="destructive"
          onOpenChange={(open) => {
            if (!open) {
              mutation.reset()
              setArchiveTarget(undefined)
            }
          }}
          title={t('namespaceEntitlements.removeTitle')}
          description={
            <>
              {t('namespaceEntitlements.removeDescription', {
                group: archiveTarget.groupDisplayName ?? archiveTarget.externalGroupId,
                namespace: archiveTarget.namespaceSlug,
              })}
              {mutation.error ? (
                <span role="alert" className="mt-2 block text-destructive">
                  {mutation.error.message}
                </span>
              ) : null}
            </>
          }
          confirmText={t('namespaceEntitlements.remove')}
          closeOnConfirm={false}
          onConfirm={async () => {
            try {
              await mutation.mutateAsync(
                { action: () => organizationNamespaceEntitlementApi.archive(organizationId, archiveTarget.id), mappingId: archiveTarget.id },
              )
              toast.success(t('namespaceEntitlements.removed'))
              setArchiveTarget(undefined)
            } catch {
              return false
            }
          }}
        />
      ) : null}
    </section>
  )
}

function MappingEditor({ editor, data, organizationId, pending, onClose, onSaved }: {
  editor: Editor
  data: IndexView
  organizationId: string
  pending: boolean
  onClose: () => void
  onSaved: () => void
}) {
  const { t } = useTranslation()
  const formId = useId()
  const [connectionId, setConnectionId] = useState(editor.mode === 'edit' ? editor.mapping.connectionId : editor.connectionId ?? '')
  const [group, setGroup] = useState(editor.mode === 'edit' ? editor.mapping.externalGroupId : '')
  const [namespaceId, setNamespaceId] = useState(editor.mode === 'edit' ? String(editor.mapping.namespaceId) : '')
  const [role, setRole] = useState<NamespaceRole>(
    editor.mode === 'edit' ? editor.mapping.namespaceRole as NamespaceRole : 'MEMBER')
  const connection = data.connections.find((item) => item.id === connectionId)
  const namespace = data.namespaces.find((item) => String(item.id) === namespaceId)
  const roleOptions = namespace?.canGrantOwner
    ? (['OWNER', 'ADMIN', 'MEMBER'] as const)
    : (['ADMIN', 'MEMBER'] as const)
  const save = useMutation({
    mutationFn: async () => {
      if (editor.mode === 'create') {
        return organizationNamespaceEntitlementApi.create(organizationId, {
          connectionId,
          externalGroupId: group,
          namespaceId: Number(namespaceId),
          namespaceRole: role,
        })
      }
      return organizationNamespaceEntitlementApi.update(organizationId, editor.mapping.id, {
        namespaceId: Number(namespaceId),
        namespaceRole: role,
      })
    },
    onSuccess: onSaved,
  })
  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (!namespaceId || (editor.mode === 'create' && (!connectionId || !group))) {
      return
    }
    save.mutate()
  }
  const disabled = pending || save.isPending
  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose() }}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>
            {t(editor.mode === 'create'
              ? 'namespaceEntitlements.createTitle'
              : 'namespaceEntitlements.editTitle')}
          </DialogTitle>
          <DialogDescription>{t('namespaceEntitlements.createDescription')}</DialogDescription>
        </DialogHeader>
        <form id={formId} className="space-y-4" onSubmit={submit}>
          {editor.mode === 'create' ? (
            <>
              <div className="space-y-1.5">
                <Label htmlFor={`${formId}-connection`}>{t('namespaceEntitlements.connection')}</Label>
                <Select value={connectionId} disabled={disabled}
                  onValueChange={(value) => { setConnectionId(value); setGroup('') }}>
                  <SelectTrigger id={`${formId}-connection`}>
                    <SelectValue placeholder={t('namespaceEntitlements.selectConnection')} />
                  </SelectTrigger>
                  <SelectContent>
                    {data.connections.map((item) => (
                      <SelectItem key={item.id} value={item.id}>{item.protocol}{item.protocol === 'LDAP' && ` · ${item.id}`}</SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </div>
              <div className="space-y-1.5">
                <Label htmlFor={`${formId}-group`}>{t('namespaceEntitlements.group')}</Label>
                <Select value={group} disabled={disabled || !connection}
                  onValueChange={setGroup}>
                  <SelectTrigger id={`${formId}-group`}>
                    <SelectValue placeholder={t('namespaceEntitlements.selectGroup')} />
                  </SelectTrigger>
                  <SelectContent className="max-w-[var(--radix-select-content-available-width)]">
                    {connection?.groups.map((item) => (
                      <SelectItem key={item.externalId} value={item.externalId}>
                        {item.displayName ?? item.externalId}
                      </SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </div>
            </>
          ) : null}
          <div className="space-y-1.5">
            <Label htmlFor={`${formId}-namespace`}>{t('namespaceEntitlements.namespace')}</Label>
            <Select
              value={namespaceId}
              disabled={disabled}
              onValueChange={(value) => {
                setNamespaceId(value)
                const selected = data.namespaces.find((item) => String(item.id) === value)
                if (!selected?.canGrantOwner && role === 'OWNER') {
                  setRole('MEMBER')
                }
              }}
            >
              <SelectTrigger id={`${formId}-namespace`}>
                <SelectValue placeholder={t('namespaceEntitlements.selectNamespace')} />
              </SelectTrigger>
              <SelectContent className="max-w-[var(--radix-select-content-available-width)]">
                {data.namespaces.map((item) => (
                  <SelectItem key={item.id} value={String(item.id)}>
                    {item.slug}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          </div>
          <div className="space-y-1.5">
            <Label htmlFor={`${formId}-role`}>{t('namespaceEntitlements.role')}</Label>
            <Select value={role} disabled={disabled} onValueChange={(value) => setRole(value as NamespaceRole)}>
              <SelectTrigger id={`${formId}-role`}>
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                {roleOptions.map((item) => (
                  <SelectItem key={item} value={item}>
                    {t(`namespaceEntitlements.roles.${item}`)}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          </div>
          {save.error ? (
            <p role="alert" className="break-words text-sm text-destructive">{save.error.message}</p>
          ) : null}
        </form>
        <DialogFooter>
          <Button type="button" variant="outline" disabled={disabled} onClick={onClose}>
            {t('dialog.cancel')}
          </Button>
          <Button type="submit" form={formId} disabled={disabled}>
            {t('namespaceEntitlements.save')}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

function PreviewDialog({ preview, scope, employeeMembershipId, evidence, canApply, revisionChanged, pending, onClose, onRejected, onApplied, restoreFocus }: {
  preview: { mapping: MappingView; run: RunView }
  scope: { viewerId: string; organizationId: string }
  employeeMembershipId?: string
  evidence?: NonNullable<NonNullable<OrganizationDirectoryEmployeeAccess['namespaces']>[number]['directory']>[number]
  canApply: boolean
  revisionChanged: boolean
  pending: boolean
  onClose: () => void
  onRejected: () => void
  onApplied: () => void
  restoreFocus: (event: Event) => void
}) {
  const { t } = useTranslation()
  const { mapping, run } = preview
  const expiresAt = Date.parse(run.expiresAt ?? '')
  const [expired, setExpired] = useState(() => expiresAt <= Date.now())
  useEffect(() => {
    if (Number.isNaN(expiresAt) || expired) return
    const timer = window.setTimeout(() => setExpired(true), Math.max(0, expiresAt - Date.now()))
    return () => window.clearTimeout(timer)
  }, [expiresAt, expired])

  const apply = useMutation({
    mutationFn: () => organizationNamespaceEntitlementApi.apply(scope.organizationId, mapping.id, run.id),
    meta: { skipGlobalErrorHandler: true },
    retry: false,
    onSuccess: onApplied,
    onError: (error) => {
      if (error instanceof ApiError && [400, 401, 403, 404, 409].includes(error.status)) onRejected()
    },
  })
  const noChanges = run.status === 'NO_CHANGES'
  const rejected = apply.error instanceof ApiError && [400, 404, 409].includes(apply.error.status)
  const forbidden = apply.error instanceof ApiError && [401, 403].includes(apply.error.status)
  const stale = !noChanges && (expired || rejected || revisionChanged || evidence?.previewExpired === true || !Number.isFinite(expiresAt))
  const ready = canApply && run.status === 'PREVIEWED' && !!run.id && run.mappingId === mapping.id && !stale && !forbidden
  return (
    <Dialog open onOpenChange={(open) => { if (!open && !apply.isPending) onClose() }}>
      <DialogContent className="max-w-2xl" hideClose={apply.isPending} onCloseAutoFocus={restoreFocus}>
        <DialogHeader>
          <DialogTitle>{t('namespaceEntitlements.previewTitle')}</DialogTitle>
          <DialogDescription>
            {noChanges
              ? t('namespaceEntitlements.noChanges')
              : t('namespaceEntitlements.previewDescription', { count: run.changes.length })}
          </DialogDescription>
        </DialogHeader>
        <p className="break-words text-sm font-medium">{mapping.groupDisplayName ?? mapping.externalGroupId}{' → '}{mapping.namespaceSlug}</p>
        {employeeMembershipId && !noChanges ? (
          <div className="text-sm">
            {evidence && !stale ? (
              <p>{t('organizationDirectoryEmployees.employeeImpact', {
                action: evidence.pendingAction ? t(`namespaceEntitlements.change.${evidence.pendingAction}`)
                  : t('organizationDirectoryEmployees.noImpact'),
              })}</p>
            ) : pending ? <p role="status">{t('organizations.loading')}</p>
              : !stale ? <p>{t('organizationDirectoryEmployees.impactUnavailable')}</p> : null}
          </div>
        ) : null}
        {run.changes.length > 0 ? <EntitlementChanges changes={run.changes} /> : null}
        {stale ? <p role="alert" className="text-sm text-destructive">{t('organizationDirectoryEmployees.previewExpired')}</p> : null}
        {!stale && (apply.error || (!canApply && !pending)) ? (
          <p role="alert" className="break-words text-sm text-destructive">
            {t(forbidden || !canApply ? 'apiError.forbidden' : 'organizationDirectoryEmployees.mappingActionFailed')}
          </p>
        ) : null}
        <DialogFooter>
          <Button type="button" variant="outline" disabled={apply.isPending} onClick={onClose}>
            {t('dialog.cancel')}
          </Button>
          {ready ? (
            <Button type="button" disabled={pending || apply.isPending} onClick={() => {
              if (Date.now() >= expiresAt) setExpired(true)
              else apply.mutate()
            }}>
              {t(apply.isPending ? 'dialog.processing' : 'namespaceEntitlements.apply')}
            </Button>
          ) : null}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

function EntitlementChanges({ changes }: { changes: ChangeView[] }) {
  const { t } = useTranslation()
  return (
    <div className="max-h-80 overflow-auto rounded-lg border">
      <table className="w-full text-sm">
        <thead className="sticky top-0 bg-muted text-left">
          <tr>
            <th scope="col" className="px-3 py-2 font-medium">{t('namespaceEntitlements.action')}</th>
            <th scope="col" className="px-3 py-2 font-medium">{t('namespaceEntitlements.member')}</th>
            <th scope="col" className="px-3 py-2 font-medium">{t('namespaceEntitlements.role')}</th>
          </tr>
        </thead>
        <tbody>
          {changes.map((change) => (
            <tr key={JSON.stringify([change.action, change.userId, change.membershipId])} className="border-t">
              <td className="px-3 py-2">{t(change.membershipId && !change.userId && change.action === 'REMOVE'
                ? 'namespaceEntitlements.cancelFirstLoginApproval' : `namespaceEntitlements.change.${change.action}`)}</td>
              <td className="max-w-64 break-words px-3 py-2">
                {change.displayName || change.userId || change.membershipId}
                {change.membershipId && !change.userId && change.action !== 'REMOVE' ? (
                  <span className="block text-xs text-muted-foreground">{t('namespaceEntitlements.pendingFirstLogin')}</span>
                ) : null}
              </td>
              <td className="px-3 py-2">{t(`namespaceEntitlements.roles.${change.namespaceRole}`)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function HistoryDialog({ scope, mapping, selectedRunId, onClose, restoreFocus }: {
  scope: { viewerId: string; organizationId: string }
  mapping: MappingView
  selectedRunId?: string
  onClose: () => void
  restoreFocus: (event: Event) => void
}) {
  const { t, i18n } = useTranslation()
  const [expandedRunId, setExpandedRunId] = useState(selectedRunId)
  const history = useQuery({
    queryKey: [...entitlementKey(scope.viewerId, scope.organizationId), 'runs', mapping.id],
    queryFn: async ({ signal }) => (await organizationNamespaceEntitlementApi.history(scope.organizationId, mapping.id, signal)).map(normalizeRun),
    refetchOnMount: 'always',
    refetchOnWindowFocus: true,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const runs = !history.error && history.isFetchedAfterMount ? history.data : undefined
  const selected = selectedRunId ? runs?.find((run) => run.id === selectedRunId) : undefined
  const displayed = selected ? [selected, ...(runs?.filter((run) => run.id !== selectedRunId) ?? [])] : runs
  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose() }}>
      <DialogContent className="max-w-2xl" onCloseAutoFocus={restoreFocus}>
        <DialogHeader>
          <DialogTitle>{t('namespaceEntitlements.historyTitle')}</DialogTitle>
          <DialogDescription>
            {mapping.groupDisplayName ?? mapping.externalGroupId}
            {' → '}
            {mapping.namespaceSlug}
          </DialogDescription>
        </DialogHeader>
        {!runs && !history.error ? <p role="status" className="text-sm text-muted-foreground">{t('namespaceEntitlements.loading')}</p> : null}
        {history.error ? <DirectoryReadFailure label={t(history.error instanceof ApiError && [401, 403].includes(history.error.status)
          ? 'apiError.forbidden' : 'organizationDirectoryEmployees.historyFailed')} retry={() => void history.refetch()} /> : null}
        {runs && selectedRunId && !selected ? <p role="status" className="text-sm text-muted-foreground">
          {t('organizationDirectoryEmployees.runUnavailable')}
        </p> : null}
        {displayed?.length === 0 ? (
          <p className="text-sm text-muted-foreground">{t('namespaceEntitlements.historyEmpty')}</p>
        ) : displayed?.length ? (
          <ul className="max-h-80 space-y-2 overflow-auto">
            {displayed.map((run) => (
              <li key={run.id} className="rounded-lg border px-3 py-2 text-sm">
                {run === selected ? <p className="mb-1 font-medium">{t('organizationDirectoryEmployees.selectedRun')}</p> : null}
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <StatusLabel
                    tone={runTone(run.status)}
                    text={t(`namespaceEntitlements.runStatus.${run.status}`, { defaultValue: t('organizationDirectoryEmployees.unknown') })}
                  />
                  <time dateTime={run.createdAt} className="text-xs text-muted-foreground">
                    {formatLocalDateTime(run.createdAt, i18n.language)}
                  </time>
                </div>
                {run.changes.length > 0 ? (
                  <div className="mt-1">
                    <Button type="button" variant="link" size="sm" aria-expanded={expandedRunId === run.id}
                      onClick={() => setExpandedRunId(expandedRunId === run.id ? undefined : run.id)}>
                      {t('namespaceEntitlements.changeCount', { count: run.changes.length })}
                    </Button>
                    {expandedRunId === run.id ? <EntitlementChanges changes={run.changes} /> : null}
                  </div>
                ) : <p className="mt-1 text-muted-foreground">{t('namespaceEntitlements.changeCount', { count: 0 })}</p>}
                {run.errorCode ? <p className="mt-1 text-muted-foreground">{run.errorCode}</p> : null}
                {run.appliedAt ? <p className="mt-1 text-muted-foreground">
                  {t('organizationOnboardingOverview.lastApplied')}{' · '}
                  <time dateTime={run.appliedAt}>{formatLocalDateTime(run.appliedAt, i18n.language)}</time>
                </p> : null}
              </li>
            ))}
          </ul>
        ) : null}
        <DialogFooter>
          <Button type="button" variant="outline" onClick={onClose}>{t('dialog.close')}</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

function StatusLabel({ tone, text }: { tone: 'success' | 'warning' | 'muted' | 'danger'; text: string }) {
  const styles = {
    success: 'bg-emerald-50 text-emerald-700 dark:bg-emerald-950 dark:text-emerald-300',
    warning: 'bg-amber-50 text-amber-700 dark:bg-amber-950 dark:text-amber-300',
    muted: 'bg-muted text-muted-foreground',
    danger: 'bg-destructive/10 text-destructive',
  }
  return <span className={`rounded-full px-2 py-0.5 ${styles[tone]}`}>{text}</span>
}

function runTone(status: string): 'success' | 'warning' | 'muted' | 'danger' {
  if (status === 'APPLIED') return 'success'
  if (status === 'PREVIEWED') return 'warning'
  if (status === 'CONFLICT') return 'danger'
  return 'muted'
}
