import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'
import { ListChecks, UsersRound } from 'lucide-react'
import { useRef, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationDirectoryReconciliationApi as api, type FeishuDirectoryRun, type FeishuDirectorySource } from '@/api/client'
import { ApiError } from '@/shared/lib/api-error'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { directoryEmployeeAccessKey, invalidateDirectorySourceEmployees } from './organization-directory-employee-queries'

type Scope = {
  viewerId: string
  organizationId: string
}

type SourceAction = 'test' | 'activate' | 'suspend'
type Change = NonNullable<FeishuDirectoryRun['changes']>[number]
type RejectedPreview = { runId: string; reason: 'stale' | 'forbidden' }

const labels = 'organizationDirectoryReconciliation'
const workspace = 'organizationDirectoryWorkspace'

export function feishuDirectoryKey(viewerId: string, organizationId: string) {
  return ['organizations', viewerId, 'detail', organizationId, 'directory-reconciliation'] as const
}

export function safeDirectoryMessage(error: unknown, fallback: string) {
  return error instanceof ApiError && error.status >= 400 && error.status < 500
    ? error.serverMessage || fallback
    : fallback
}

function feishuRunsKey({ viewerId, organizationId }: Scope, connectionId: string) {
  return [...feishuDirectoryKey(viewerId, organizationId), 'runs', connectionId] as const
}

function useFeishuRuns(scope: Scope, connectionId: string, enabled: boolean) {
  return useQuery({
    queryKey: feishuRunsKey(scope, connectionId),
    queryFn: () => api.runs(scope.organizationId, connectionId),
    enabled,
    refetchOnWindowFocus: true,
    meta: { skipGlobalErrorHandler: true },
  })
}

export function OrganizationDirectoryReconciliation({ viewerId, organizationId, canManage, source, historyLink, children }: Scope & {
  canManage: boolean
  source: FeishuDirectorySource & { id: string }
  historyLink: ReactNode
  children: ReactNode
}) {
  const { t, i18n } = useTranslation()
  const queryClient = useQueryClient()
  const heading = useRef<HTMLHeadingElement>(null)
  const reviewTrigger = useRef<HTMLButtonElement>(null)
  const settingsTrigger = useRef<HTMLButtonElement>(null)
  const applyLock = useRef(false)
  const [pendingRunId, setPendingRunId] = useState<string>()
  const [settingsOpen, setSettingsOpen] = useState(false)
  const queryKey = feishuDirectoryKey(viewerId, organizationId)
  const runs = useFeishuRuns({ viewerId, organizationId }, source.id, source.status !== 'DRAFT')
  const runsKey = feishuRunsKey({ viewerId, organizationId }, source.id)
  // A conflict can follow an upstream change the history endpoint has not read yet.
  const rejectedKey = [...runsKey, 'rejected-preview'] as const
  const latest = runs.error ? undefined : runs.data?.[0]
  const rejectedPreview = queryClient.getQueryData<RejectedPreview>(rejectedKey)
  const rejectedReason = latest?.status === 'READY' && latest.id === rejectedPreview?.runId
    ? rejectedPreview?.reason : undefined
  const canPreview = canManage && source.status === 'ACTIVE'
  const ready = canPreview && latest?.status === 'READY' && !!latest.id && !!latest.changes?.length && !rejectedReason
  const currentRunId = ready && latest.id === pendingRunId ? pendingRunId : undefined
  const refresh = () => Promise.all([
    queryClient.invalidateQueries({ queryKey }),
    queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId) }),
  ])
  const cacheRun = (run: FeishuDirectoryRun) => queryClient.setQueryData<FeishuDirectoryRun[]>(runsKey,
    (current) => [run, ...(current ?? []).filter((entry) => entry.id !== run.id)])

  const sourceAction = useMutation({
    meta: { skipGlobalErrorHandler: true },
    mutationFn: (action: SourceAction) => api.changeSource(organizationId, source.id, action),
    onSuccess: async (result, action) => {
      const updated = { ...result, id: source.id }
      if (action !== 'test' && latest?.id) queryClient.setQueryData<RejectedPreview>(rejectedKey, { runId: latest.id, reason: 'stale' })
      queryClient.setQueryData(queryKey, { enabled: true, sources: [updated] })
      await Promise.all([refresh(), ...(action !== 'test' ? [queryClient.invalidateQueries({
        queryKey: directoryEmployeeAccessKey({ viewerId, organizationId }),
      })] : [])])
    },
  })
  const preview = useMutation({
    meta: { skipGlobalErrorHandler: true },
    mutationFn: () => api.preview(organizationId, source.id),
    onSuccess: async (run) => {
      cacheRun(run)
      await refresh()
    },
  })
  const apply = useMutation({
    mutationFn: (runId: string) => api.apply(organizationId, source.id, runId),
    onSuccess: async (run) => {
      cacheRun(run)
      setPendingRunId(undefined)
      const scope = { viewerId, organizationId }
      const organizationKey = ['organizations', viewerId, 'detail', organizationId] as const
      await Promise.all([
        refresh(),
        queryClient.invalidateQueries({ queryKey: organizationKey, exact: true }),
        queryClient.invalidateQueries({ queryKey: [...organizationKey, 'members'] }),
        queryClient.invalidateQueries({ queryKey: directoryEmployeeAccessKey(scope) }),
        invalidateDirectorySourceEmployees(queryClient, scope, source.id),
      ])
    },
    onError: async (error, runId) => {
      if (error instanceof ApiError && (error.status === 409 || error.status === 403)) {
        queryClient.setQueryData<RejectedPreview>(rejectedKey, {
          runId,
          reason: error.status === 403 ? 'forbidden' : 'stale',
        })
        setPendingRunId(undefined)
        await refresh()
      }
    },
  })
  const busy = sourceAction.isPending || preview.isPending || apply.isPending
  const statusLabel = source.status
    ? t(`organizationDirectoryConnections.status.${source.status}`)
    : undefined
  const rejectionMessage = rejectedReason === 'forbidden' ? t('apiError.forbidden')
    : rejectedReason === 'stale' ? t(`${labels}.error.STALE_PREVIEW`) : undefined
  const message = sourceAction.error
    ? safeDirectoryMessage(sourceAction.error, t(`${labels}.sourceActionFailed`))
    : preview.error ? safeDirectoryMessage(preview.error, t(`${labels}.previewFailed`))
      : rejectionMessage

  function changeSource(action: SourceAction) {
    preview.reset()
    apply.reset()
    setPendingRunId(undefined)
    sourceAction.mutate(action)
  }

  function startPreview() {
    sourceAction.reset()
    apply.reset()
    setPendingRunId(undefined)
    preview.mutate()
  }

  function focusAfterClose(event: Event, trigger: HTMLButtonElement | null) {
    event.preventDefault()
    if (trigger?.isConnected && !trigger.disabled) trigger.focus()
    else heading.current?.focus()
  }

  function closeReview() {
    if (!applyLock.current) {
      setPendingRunId(undefined)
      apply.reset()
    }
  }

  async function applyPreview() {
    if (!currentRunId || busy || runs.isFetching || applyLock.current) return
    applyLock.current = true
    try {
      await apply.mutateAsync(currentRunId)
    } catch {
      // Keep the review and its inline error available for a retryable failure.
    } finally {
      applyLock.current = false
    }
  }

  return (
    <>
      {ready ? (
        <section className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-warning/40 bg-warning/10 px-4 py-3 sm:px-5">
          <div className="flex min-w-0 items-start gap-3">
            <ListChecks className="mt-0.5 size-5 shrink-0" aria-hidden="true" />
            <div className="min-w-0 space-y-1">
              <h3 className="text-sm font-semibold">{t(`${workspace}.pendingTitle`)}</h3>
              <p className="break-words text-sm text-muted-foreground">
                {latest.groupName || t(`${workspace}.feishu`)} · {t(`${labels}.showChanges`, { count: latest.changes?.length })}
              </p>
            </div>
          </div>
          <Button ref={reviewTrigger} size="sm" aria-haspopup="dialog" disabled={busy || runs.isFetching} onClick={() => {
            apply.reset()
            setPendingRunId(latest.id)
          }}>
            {t(`${labels}.reviewApply`)}
          </Button>
        </section>
      ) : null}

      <Card className="divide-y divide-border">
        <div className="space-y-2 px-4 py-4 sm:px-5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex min-w-0 items-start gap-3">
              <span className="grid size-9 shrink-0 place-items-center rounded-lg bg-muted text-muted-foreground">
                <UsersRound className="size-4" aria-hidden="true" />
              </span>
              <div className="min-w-0 space-y-1">
                <h3 ref={heading} id={`organization-directory-source-${source.id}`} tabIndex={-1} className="scroll-mt-24 break-words text-sm font-semibold">
                  {t(`${workspace}.feishu`)}
                </h3>
                <p className="break-words text-xs text-muted-foreground">
                  {t(`${workspace}.feishuMode`)}{latest?.groupName ? ` · ${latest.groupName}` : null}
                </p>
              </div>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              {statusLabel ? <span className="rounded-full bg-muted px-2.5 py-1 text-xs font-medium">{statusLabel}</span> : null}
              {canManage && (source.status === 'DRAFT' || source.status === 'SUSPENDED') ? (
                <Button size="sm" variant="outline" disabled={busy} onClick={() => changeSource('activate')}>
                  {t(source.status === 'DRAFT' ? 'organizationDirectoryConnections.activate' : 'organizationDirectoryConnections.resume')}
                </Button>
              ) : null}
              {canPreview ? (
                <Button size="sm" variant="outline" disabled={busy} onClick={startPreview}>
                  {t(preview.isPending ? `${labels}.reading` : `${labels}.preview`)}
                </Button>
              ) : null}
              {historyLink}
              <Button ref={settingsTrigger} size="sm" variant="ghost" aria-haspopup="dialog" disabled={busy}
                onClick={() => { sourceAction.reset(); setSettingsOpen(true) }}>
                {t(`${workspace}.sourceSettings`)}
              </Button>
            </div>
          </div>
          {message && !settingsOpen ? <p role="alert" className="break-words text-sm text-destructive">{message}</p> : null}
          {sourceAction.isPending && !settingsOpen ? <p role="status" className="text-sm">{t('dialog.processing')}</p> : null}
          {runs.error ? <DirectoryReadFailure label={t(`${labels}.historyLoadFailed`)} retry={() => void runs.refetch()} /> : null}
          {latest && latest.status !== 'READY'
            && (source.status !== 'SUSPENDED' || latest.errorCode !== 'STALE_PREVIEW') ? (
            <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1 text-xs text-muted-foreground" role="status">
              <span><DirectoryRunStatus run={latest} /></span>
              {latest.createdAt ? <time dateTime={latest.createdAt}>{formatLocalDateTime(latest.createdAt, i18n.language)}</time> : null}
            </div>
          ) : null}
        </div>
        {children}
      </Card>

      <Dialog open={settingsOpen} onOpenChange={(open) => { if (!busy) setSettingsOpen(open) }}>
        <DialogContent hideClose={busy} onCloseAutoFocus={(event) => focusAfterClose(event, settingsTrigger.current)}>
          <DialogHeader>
            <DialogTitle>{t(`${workspace}.feishu`)}</DialogTitle>
            <DialogDescription>{t(`${labels}.description`)}</DialogDescription>
          </DialogHeader>
          <div className="space-y-2">
            <p className="break-all font-mono text-sm">{t(`${labels}.group`, { groupId: source.groupId })}</p>
            {sourceAction.isSuccess && sourceAction.variables === 'test'
              ? <p role="status" className="text-sm">{t(`${labels}.tested`)}</p> : null}
            {message ? <p role="alert" className="break-words text-sm text-destructive">{message}</p> : null}
          </div>
          <DialogFooter className="sm:justify-end">
            {canManage && source.status === 'ACTIVE' ? (
              <Button variant="ghost" disabled={busy} onClick={() => changeSource('suspend')}>
                {t('organizationDirectoryConnections.suspend')}
              </Button>
            ) : null}
            {canManage && (source.status === 'DRAFT' || source.status === 'ACTIVE') ? (
              <Button variant="outline" disabled={busy} onClick={() => changeSource('test')}>
                {t(sourceAction.isPending ? 'dialog.processing' : `${labels}.test`)}
              </Button>
            ) : null}
            <Button disabled={busy} onClick={() => setSettingsOpen(false)}>{t('dialog.close')}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={!!currentRunId} onOpenChange={(open) => { if (!open) closeReview() }}>
        <DialogContent hideClose={apply.isPending} className="sm:max-w-xl sm:w-[min(calc(100vw-2rem),36rem)]"
          onCloseAutoFocus={(event) => focusAfterClose(event, reviewTrigger.current)}>
          <DialogHeader>
            <DialogTitle>{t(`${labels}.confirmTitle`)}</DialogTitle>
            <DialogDescription>{t(`${labels}.confirmDescription`, { count: latest?.changes?.length ?? 0 })}</DialogDescription>
          </DialogHeader>
          {latest?.groupName ? <p className="break-words text-sm font-medium">{latest.groupName}</p> : null}
          <DirectoryChangeGroups changes={latest?.changes ?? []} />
          {apply.error ? <p role="alert" className="break-words text-sm text-destructive">
            {safeDirectoryMessage(apply.error, t(`${labels}.applyFailed`))}
          </p> : null}
          <DialogFooter className="sm:justify-end">
            <Button variant="outline" disabled={apply.isPending} onClick={closeReview}>{t('dialog.cancel')}</Button>
            <Button disabled={busy || runs.isFetching} onClick={() => void applyPreview()}>
              {t(apply.isPending ? 'dialog.processing' : `${labels}.apply`)}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}

export function OrganizationDirectoryRunHistory({ viewerId, organizationId, source }: Scope & {
  source: FeishuDirectorySource & { id: string }
}) {
  const { t, i18n } = useTranslation()
  const queryClient = useQueryClient()
  const scope = { viewerId, organizationId }
  const runs = useFeishuRuns(scope, source.id, source.status !== 'DRAFT')
  const rejectedPreview = queryClient.getQueryData<RejectedPreview>([...feishuRunsKey(scope, source.id), 'rejected-preview'])
  if (source.status === 'DRAFT') {
    return <p className="text-sm text-muted-foreground">{t(`${labels}.noRuns`)}</p>
  }
  if (runs.isPending) return <p role="status" className="text-sm">{t('organizations.loading')}</p>
  if (runs.error) return <DirectoryReadFailure label={t(`${labels}.historyLoadFailed`)} retry={() => void runs.refetch()} />
  if (!runs.data?.length) return <p className="text-sm text-muted-foreground">{t(`${labels}.noRuns`)}</p>

  return (
    <Card>
      <ul className="divide-y divide-border">
        {runs.data.map((run, index) => (
          <li key={run.id ?? index} className="space-y-2 px-4 py-4 sm:px-5">
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <p className="min-w-0 break-words text-sm font-medium">{run.groupName || t(`${workspace}.feishu`)}</p>
              {run.createdAt ? <time className="text-xs text-muted-foreground" dateTime={run.createdAt}>
                {formatLocalDateTime(run.createdAt, i18n.language)}
              </time> : null}
            </div>
            <div className="text-sm"><DirectoryRunStatus run={run.status === 'READY' && rejectedPreview?.reason === 'stale' && run.id === rejectedPreview.runId
              ? { ...run, status: 'FAILED', errorCode: 'STALE_PREVIEW' } : run} /></div>
            {run.changes?.length ? <DirectoryRunDetails changes={run.changes} /> : null}
          </li>
        ))}
      </ul>
    </Card>
  )
}

function DirectoryRunDetails({ changes }: { changes: Change[] }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  return (
    <details className="space-y-3 text-sm" onToggle={(event) => setOpen(event.currentTarget.open)}>
      <summary className="w-fit cursor-pointer rounded-sm text-muted-foreground focus-visible:outline focus-visible:outline-2 focus-visible:outline-ring">
        {t(`${labels}.showChanges`, { count: changes.length })}
      </summary>
      {open ? <DirectoryChangeGroups changes={changes} /> : null}
    </details>
  )
}

function DirectoryRunStatus({ run }: { run: FeishuDirectoryRun }) {
  const { t } = useTranslation()
  return <>
    {run.status ? <span>{t(`${labels}.runStatus.${run.status}`)}</span> : null}
    {run.status === 'FAILED' ? <span className="block break-words text-sm text-destructive">
      {t(`${labels}.error.${run.errorCode}`, { defaultValue: t(`${labels}.previewFailed`) })}
    </span> : null}
  </>
}

function DirectoryChangeGroups({ changes }: { changes: Change[] }) {
  const { t } = useTranslation()
  return (
    <div className="grid gap-3">
      {(['ADD', 'UPDATE', 'REMOVE'] as const).map((action) => {
        const entries = changes.filter((change) => change.action === action)
        if (!entries.length) return null
        return (
          <div key={action} className="overflow-hidden rounded-lg border border-border">
            <p className="border-b border-border bg-muted/50 px-3 py-2 text-sm font-semibold">
              {t(`${labels}.changeAction.${action}`)} · {entries.length}
            </p>
            {action === 'REMOVE' ? <p className="px-3 pt-2 text-sm text-muted-foreground">{t(`${workspace}.removeImpact`)}</p> : null}
            <ul className="divide-y divide-border">
              {entries.map((change, index) => (
                <li key={index} className="flex flex-wrap gap-x-2 gap-y-1 px-3 py-2 text-sm">
                  {change.resource ? <span className="text-muted-foreground">{t(`${labels}.resource.${change.resource}`)}</span> : null}
                  <span className="min-w-0 [overflow-wrap:anywhere]">{change.label}</span>
                </li>
              ))}
            </ul>
          </div>
        )
      })}
    </div>
  )
}

export function DirectoryReadFailure({ label, retry }: { label: string; retry: () => void }) {
  const { t } = useTranslation()
  return (
    <div className="flex flex-wrap items-center gap-3 text-sm">
      <p role="alert" className="break-words text-destructive">{label}</p>
      <Button size="sm" variant="outline" onClick={retry}>{t('organizations.retry')}</Button>
    </div>
  )
}
