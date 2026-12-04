import { History, Pause, Play, Plus, RefreshCw, ShieldCheck, Trash2 } from 'lucide-react'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'
import { useId, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  organizationNamespaceEntitlementApi,
  type EntitlementIndex,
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

type Props = {
  viewerId: string
  organizationId: string
}

type Editor =
  | { mode: 'create' }
  | { mode: 'edit'; mapping: MappingView }

type NamespaceRole = 'OWNER' | 'ADMIN' | 'MEMBER'
type MappingStatus = 'ACTIVE' | 'SUSPENDED' | 'ARCHIVED'
type ChangeView = {
  action: 'ADD' | 'UPDATE' | 'REMOVE'
  userId: string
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
      userId: change.userId ?? '',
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
  return ['organization-namespace-entitlements', viewerId, organizationId] as const
}

export function OrganizationNamespaceEntitlements({ viewerId, organizationId }: Props) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [editor, setEditor] = useState<Editor>()
  const [preview, setPreview] = useState<{ mapping: MappingView; run: RunView }>()
  const [history, setHistory] = useState<{ mapping: MappingView; runs: RunView[] }>()
  const [archiveTarget, setArchiveTarget] = useState<MappingView>()
  const key = entitlementKey(viewerId, organizationId)
  const index = useQuery({
    queryKey: key,
    queryFn: async () => normalizeIndex(await organizationNamespaceEntitlementApi.list(organizationId)),
    refetchOnWindowFocus: true,
    meta: { skipGlobalErrorHandler: true },
  })
  const refresh = () => Promise.all([
    queryClient.invalidateQueries({ queryKey: key }),
    queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId) }),
  ])
  const mutation = useMutation({
    mutationFn: ({ action }: { action: () => Promise<unknown>; readOnly?: boolean }) => action(),
    onSuccess: async (_, { readOnly }) => {
      if (readOnly) await queryClient.invalidateQueries({ queryKey: key })
      else await refresh()
    },
  })
  const data = index.data

  const runAction = (action: () => Promise<unknown>, successKey: string) => {
    mutation.mutate({ action }, {
      onSuccess: () => toast.success(t(successKey)),
    })
  }

  const previewMapping = (mapping: MappingView) => {
    mutation.mutate(
      { action: () => organizationNamespaceEntitlementApi.preview(organizationId, mapping.id) },
      {
        onSuccess: (run) => {
          setPreview({ mapping, run: normalizeRun(run as Awaited<ReturnType<typeof organizationNamespaceEntitlementApi.preview>>) })
        },
      },
    )
  }

  const openHistory = (mapping: MappingView) => {
    mutation.mutate(
      { action: () => organizationNamespaceEntitlementApi.history(organizationId, mapping.id), readOnly: true },
      {
        onSuccess: (runs) => setHistory({
          mapping,
          runs: (runs as Awaited<ReturnType<typeof organizationNamespaceEntitlementApi.history>>)
            .map((run) => normalizeRun(run)),
        }),
      },
    )
  }

  return (
    <section className="space-y-4 border-t pt-6" aria-labelledby="namespace-entitlements-heading">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <h3 id="namespace-entitlements-heading" tabIndex={-1} className="flex scroll-mt-24 items-center gap-2 text-base font-semibold">
            <ShieldCheck className="size-4" aria-hidden="true" />
            {t('namespaceEntitlements.title')}
          </h3>
          <p className="max-w-2xl text-sm text-muted-foreground">{t('namespaceEntitlements.description')}</p>
          <p className="max-w-2xl text-xs text-muted-foreground">{t('namespaceEntitlements.manualBoundary')}</p>
          <p className="max-w-2xl text-xs text-muted-foreground">{t('namespaceEntitlements.suspensionBoundary')}</p>
        </div>
        {data?.manageable && data.connections.length > 0 && data.namespaces.length > 0 ? (
          <Button type="button" size="sm" onClick={() => setEditor({ mode: 'create' })}>
            <Plus className="size-4" aria-hidden="true" />
            {t('namespaceEntitlements.add')}
          </Button>
        ) : data && !data.manageable ? (
          <span className="rounded-full bg-muted px-3 py-1 text-xs text-muted-foreground">
            {t('namespaceEntitlements.readOnly')}
          </span>
        ) : null}
      </div>
      {data?.manageable && (data.connections.length === 0 || data.namespaces.length === 0) ? (
        <p className="text-sm text-muted-foreground">{t('namespaceEntitlements.noCandidates')}</p>
      ) : null}
      {data?.groupCandidatesTruncated || data?.namespaceCandidatesTruncated ? (
        <p role="status" className="rounded-lg border border-amber-300/60 bg-amber-50 px-3 py-2 text-sm text-amber-900 dark:border-amber-900 dark:bg-amber-950/40 dark:text-amber-200">
          {t('namespaceEntitlements.candidateLimitReached', { limit: data.candidateLimit })}
        </p>
      ) : null}

      {index.error ? (
        <div role="alert" className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive">
          <span className="break-words">{index.error.message}</span>
          <Button type="button" size="sm" variant="outline" onClick={() => void index.refetch()}>
            {t('namespaceEntitlements.retry')}
          </Button>
        </div>
      ) : null}
      {mutation.error ? (
        <p role="alert" className="break-words text-sm text-destructive">{mutation.error.message}</p>
      ) : null}
      {index.isLoading ? (
        <p role="status" className="text-sm text-muted-foreground">{t('namespaceEntitlements.loading')}</p>
      ) : null}
      {data && data.mappings.length === 0 ? (
        <div className="rounded-lg border border-dashed px-4 py-6 text-center">
          <p className="text-sm font-medium">{t('namespaceEntitlements.empty')}</p>
          <p className="mt-1 text-sm text-muted-foreground">{t('namespaceEntitlements.emptyHint')}</p>
        </div>
      ) : null}
      <div className="space-y-3">
        {data?.mappings.map((mapping) => (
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
                  onClick={() => openHistory(mapping)}>
                  <History className="size-4" aria-hidden="true" />
                  {t('namespaceEntitlements.history')}
                </Button>
                {data.manageable && mapping.manageable && mapping.status === 'ACTIVE' ? (
                  <>
                    <Button type="button" size="sm" variant="outline" disabled={mutation.isPending}
                      onClick={() => setEditor({ mode: 'edit', mapping })}>
                      {t('namespaceEntitlements.edit')}
                    </Button>
                    <Button type="button" size="sm" disabled={mutation.isPending}
                      onClick={() => previewMapping(mapping)}>
                      <RefreshCw className="size-4" aria-hidden="true" />
                      {t('namespaceEntitlements.preview')}
                    </Button>
                    <Button type="button" size="sm" variant="ghost" disabled={mutation.isPending}
                      onClick={() => runAction(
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

      {editor && data ? (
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
            void refresh()
            setEditor(undefined)
            toast.success(t(editor.mode === 'create'
              ? 'namespaceEntitlements.created'
              : 'namespaceEntitlements.updated'))
          }}
        />
      ) : null}
      {preview ? (
        <PreviewDialog
          preview={preview}
          organizationId={organizationId}
          pending={mutation.isPending}
          onClose={() => {
            mutation.reset()
            setPreview(undefined)
          }}
          onApplied={() => {
            void refresh()
            setPreview(undefined)
            toast.success(t('namespaceEntitlements.applied'))
          }}
        />
      ) : null}
      {history ? (
        <HistoryDialog history={history} onClose={() => setHistory(undefined)} />
      ) : null}
      {archiveTarget ? (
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
                { action: () => organizationNamespaceEntitlementApi.archive(organizationId, archiveTarget.id) },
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
  const [connectionId, setConnectionId] = useState(editor.mode === 'edit' ? editor.mapping.connectionId : '')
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
                      <SelectItem key={item.id} value={item.id}>{item.protocol}</SelectItem>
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

function PreviewDialog({ preview, organizationId, pending, onClose, onApplied }: {
  preview: { mapping: MappingView; run: RunView }
  organizationId: string
  pending: boolean
  onClose: () => void
  onApplied: () => void
}) {
  const { t } = useTranslation()
  const { mapping, run } = preview
  const apply = useMutation({
    mutationFn: () => organizationNamespaceEntitlementApi.apply(organizationId, mapping.id, run.id),
    onSuccess: onApplied,
  })
  const noChanges = run.status === 'NO_CHANGES'
  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose() }}>
      <DialogContent className="max-w-2xl">
        <DialogHeader>
          <DialogTitle>{t('namespaceEntitlements.previewTitle')}</DialogTitle>
          <DialogDescription>
            {noChanges
              ? t('namespaceEntitlements.noChanges')
              : t('namespaceEntitlements.previewDescription', { count: run.changes.length })}
          </DialogDescription>
        </DialogHeader>
        {run.changes.length > 0 ? (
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
                {run.changes.map((change) => (
                  <tr key={`${change.action}-${change.userId}`} className="border-t">
                    <td className="px-3 py-2">{t(`namespaceEntitlements.change.${change.action}`)}</td>
                    <td className="max-w-64 truncate px-3 py-2">{change.displayName ?? change.userId}</td>
                    <td className="px-3 py-2">
                      {t(`namespaceEntitlements.roles.${change.namespaceRole}`)}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : null}
        {apply.error ? (
          <p role="alert" className="break-words text-sm text-destructive">{apply.error.message}</p>
        ) : null}
        <DialogFooter>
          <Button type="button" variant="outline" disabled={pending || apply.isPending} onClick={onClose}>
            {t('dialog.cancel')}
          </Button>
          {!noChanges ? (
            <Button type="button" disabled={pending || apply.isPending} onClick={() => apply.mutate()}>
              {t('namespaceEntitlements.apply')}
            </Button>
          ) : null}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

function HistoryDialog({ history, onClose }: {
  history: { mapping: MappingView; runs: RunView[] }
  onClose: () => void
}) {
  const { t } = useTranslation()
  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose() }}>
      <DialogContent className="max-w-2xl">
        <DialogHeader>
          <DialogTitle>{t('namespaceEntitlements.historyTitle')}</DialogTitle>
          <DialogDescription>
            {history.mapping.groupDisplayName ?? history.mapping.externalGroupId}
            {' → '}
            {history.mapping.namespaceSlug}
          </DialogDescription>
        </DialogHeader>
        {history.runs.length === 0 ? (
          <p className="text-sm text-muted-foreground">{t('namespaceEntitlements.historyEmpty')}</p>
        ) : (
          <ul className="max-h-80 space-y-2 overflow-auto">
            {history.runs.map((run) => (
              <li key={run.id} className="rounded-lg border px-3 py-2 text-sm">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <StatusLabel
                    tone={runTone(run.status)}
                    text={t(`namespaceEntitlements.runStatus.${run.status}`)}
                  />
                  <time className="text-xs text-muted-foreground">
                    {new Date(run.createdAt).toLocaleString()}
                  </time>
                </div>
                <p className="mt-1 text-muted-foreground">
                  {t('namespaceEntitlements.changeCount', { count: run.changes.length })}
                  {run.errorCode ? ` · ${run.errorCode}` : ''}
                </p>
              </li>
            ))}
          </ul>
        )}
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
