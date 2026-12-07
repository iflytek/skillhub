import { useMutation, useQuery } from '@tanstack/react-query'
import { useEffect, useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { EnrollmentAuditEvent, EnrollmentAuditFilters, EnrollmentGrant } from '@/api/client'
import { Pagination } from '@/shared/components/pagination'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'
import { DialogFooter } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectGroup, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { BackfillItems } from './enrollment-backfill'
import { EnrollmentDialog, EnrollmentError, EnrollmentLoading, EnrollmentStatus, ENROLLMENT_META, ENROLLMENT_PAGE_SIZE } from './enrollment-ui'
import type { EnrollmentScope, ManagedEnrollmentPolicy } from './namespace-enrollment'

export type EnrollmentHistoryView = 'runs' | 'grants' | 'work' | 'audit'

type HistoryProps = {
  scope: EnrollmentScope
  policy: ManagedEnrollmentPolicy
  canIssue: boolean
}

export function EnrollmentHistory({ view, initialRunId, ...props }: HistoryProps & {
  view: EnrollmentHistoryView
  initialRunId?: string
}) {
  const { t } = useTranslation()
  const titleId = useId()
  const title = useRef<HTMLHeadingElement>(null)
  useEffect(() => { title.current?.focus() }, [])
  return (
    <section aria-labelledby={titleId} data-testid={'enrollment-history-' + view} className="flex min-w-0 flex-col gap-3 border-t pt-4">
      <h4 ref={title} tabIndex={-1} id={titleId} className="font-semibold">{t('namespaceEnrollment.history.' + view)}</h4>
      {view === 'runs' ? <RunHistory {...props} initialRunId={initialRunId} /> : null}
      {view === 'grants' ? <GrantHistory {...props} /> : null}
      {view === 'work' ? <AutomaticWork {...props} /> : null}
      {view === 'audit' ? <EnrollmentAudit {...props} /> : null}
    </section>
  )
}

function RunHistory({ scope, policy, canIssue, initialRunId }: HistoryProps & { initialRunId?: string }) {
  const { t, i18n } = useTranslation()
  const [runId, setRunId] = useState(initialRunId)
  const [page, setPage] = useState(0)
  const runs = useQuery({
    queryKey: [...scope.queryKey, 'runs', policy.id, page],
    queryFn: ({ signal }) => scope.api.runs(policy.id, page, ENROLLMENT_PAGE_SIZE, signal),
    enabled: !runId,
    refetchInterval: (query) => query.state.data?.items?.some((run) => run.status === 'PENDING' || run.status === 'RUNNING') ? 2000 : false,
    retry: false,
    meta: ENROLLMENT_META,
  })
  if (runId) return <RunDetails key={runId} scope={scope} policy={policy} canIssue={canIssue} runId={runId} onBack={() => setRunId(undefined)} />
  if (runs.isPending) return <EnrollmentLoading />
  if (runs.error) return <EnrollmentError error={runs.error} onRetry={() => void runs.refetch()} />
  const items = runs.data.items ?? []
  return (
    <>
      {items.length === 0 ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.history.noRuns')}</p> : (
        <ul className="divide-y rounded-lg border">
          {items.map((run) => {
            const id = run.id
            return id ? (
              <li key={id} className="flex flex-wrap items-start justify-between gap-3 px-3 py-2.5 text-sm">
                <div className="min-w-0 break-words">
                  <p className="font-medium">{formatLocalDateTime(run.createdAt, i18n.language)}</p>
                  <p className="text-muted-foreground">{t('namespaceEnrollment.version', { version: run.version })} · {run.actorId}</p>
                  {(run.failedItems ?? 0) > 0 ? <p className="text-destructive">{t('namespaceEnrollment.history.failureCount', { count: run.failedItems })}</p> : null}
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  <EnrollmentStatus status={run.status} />
                  <Button variant="outline" data-testid={'enrollment-open-run-' + id} onClick={() => setRunId(id)}>
                    {t('namespaceEnrollment.actions.viewOutcomes')}
                  </Button>
                </div>
              </li>
            ) : null
          })}
        </ul>
      )}
      <Pagination page={page} totalPages={Math.ceil((runs.data.total ?? 0) / ENROLLMENT_PAGE_SIZE)} onPageChange={setPage} mobileCompact />
    </>
  )
}

function RunDetails({ scope, policy, canIssue, runId, onBack }: HistoryProps & { runId: string; onBack: () => void }) {
  const { t } = useTranslation()
  const [page, setPage] = useState(0)
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => { heading.current?.focus() }, [])
  const run = useQuery({
    queryKey: [...scope.queryKey, 'run', policy.id, runId, page],
    queryFn: ({ signal }) => scope.api.run(policy.id, runId, page, ENROLLMENT_PAGE_SIZE, signal),
    refetchInterval: (query) => query.state.data?.status === 'PENDING' || query.state.data?.status === 'RUNNING' ? 1500 : false,
    retry: false,
    meta: ENROLLMENT_META,
  })
  const retry = useMutation({
    mutationFn: () => scope.api.retry(policy.id, runId),
    onSuccess: () => scope.refresh(true),
    meta: ENROLLMENT_META,
  })
  const data = run.data
  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h5 ref={heading} tabIndex={-1} className="text-sm font-semibold">{t('namespaceEnrollment.history.outcomes')}</h5>
        <Button variant="ghost" disabled={retry.isPending} onClick={onBack}>{t('namespaceEnrollment.actions.backToRuns')}</Button>
      </div>
      {run.isPending ? <EnrollmentLoading /> : null}
      {run.error ? <EnrollmentError error={run.error} onRetry={() => void run.refetch()} /> : null}
      {data && !run.error ? (
        <>
          <div className="flex flex-wrap items-center justify-between gap-3 text-sm">
            <div className="flex flex-wrap items-center gap-2">
              <EnrollmentStatus status={data.status} />
              <span>{t('namespaceEnrollment.version', { version: data.version })}</span>
              <span>{t('namespaceEnrollment.backfill.itemCount', { count: data.total ?? 0 })}</span>
              {(data.failedItems ?? 0) > 0 ? <span className="text-destructive">{t('namespaceEnrollment.history.failureCount', { count: data.failedItems })}</span> : null}
            </div>
            {data.retryable ? (
              <Button variant="outline" data-testid="enrollment-backfill-retry" disabled={!canIssue || retry.isPending} onClick={() => retry.mutate()}>
                {retry.isPending ? t('dialog.processing') : t('namespaceEnrollment.actions.retryFailures')}
              </Button>
            ) : null}
          </div>
          {data.retryable ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.history.retryHelp')}</p> : null}
          {retry.error ? <EnrollmentError error={retry.error} /> : null}
          <BackfillItems items={data.items ?? []} policy={policy} />
          <Pagination page={page} totalPages={Math.ceil((data.total ?? 0) / ENROLLMENT_PAGE_SIZE)} onPageChange={setPage} disabled={retry.isPending} mobileCompact />
        </>
      ) : null}
    </>
  )
}

function GrantHistory({ scope, policy }: HistoryProps) {
  const { t } = useTranslation()
  const [page, setPage] = useState(0)
  const grants = useQuery({
    queryKey: [...scope.queryKey, 'grants', policy.id, page],
    queryFn: ({ signal }) => scope.api.grants(policy.id, page, ENROLLMENT_PAGE_SIZE, signal),
    retry: false,
    meta: ENROLLMENT_META,
  })
  if (grants.isPending) return <EnrollmentLoading />
  if (grants.error) return <EnrollmentError error={grants.error} onRetry={() => void grants.refetch()} />
  return (
    <>
      <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.history.grantsHelp')}</p>
      <EnrollmentGrantList grants={grants.data.items ?? []}
        targetName={(id) => policy.targets?.find((target) => target.id === id)?.slug}
        revoke={(grantId, policyId, policyVersion) => scope.api.revoke(policyId, grantId, { version: policyVersion }).then(() => scope.refresh(true))} />
      <Pagination page={page} totalPages={Math.ceil((grants.data.total ?? 0) / ENROLLMENT_PAGE_SIZE)} onPageChange={setPage} mobileCompact />
    </>
  )
}

export function EnrollmentGrantList({ grants, targetName, revoke }: {
  grants: EnrollmentGrant[]
  targetName: (id?: number) => string | undefined
  revoke?: (grantId: number, policyId: number, policyVersion: number) => Promise<void>
}) {
  const { t, i18n } = useTranslation()
  const [selected, setSelected] = useState<EnrollmentGrant | null>(null)
  const heading = useRef<HTMLHeadingElement>(null)
  const opener = useRef<HTMLButtonElement>(null)
  const remove = useMutation({
    mutationFn: (grant: EnrollmentGrant) => {
      if (!revoke || grant.id === undefined || grant.policyId === undefined || grant.policyVersion === undefined) {
        throw new Error('Revocation needs a current enrollment grant')
      }
      return revoke(grant.id, grant.policyId, grant.policyVersion)
    },
    onSuccess: () => setSelected(null),
    meta: ENROLLMENT_META,
  })
  const label = (id?: number) => {
    const slug = targetName(id)
    return slug ? '@' + slug : t('namespaceEnrollment.targetId', { id })
  }
  return (
    <>
      <h5 ref={heading} tabIndex={-1} className="sr-only">{t('namespaceEnrollment.history.grants')}</h5>
      {grants.length === 0 ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.history.noGrants')}</p> : (
        <ul className="divide-y rounded-lg border" data-testid="enrollment-grant-list">
          {grants.map((grant) => (
            <li key={grant.id} className="flex flex-wrap items-start justify-between gap-3 px-3 py-2.5 text-sm">
              <div className="min-w-0 break-words">
                <p className="font-medium">{grant.userId} · {label(grant.namespaceId)}</p>
                <p>{t('namespaceEnrollment.accessSource.DEFAULT_ENROLLMENT')} · {t('namespaceEnrollment.origin.' + grant.origin, { defaultValue: t('namespaceEnrollment.unknown') })}</p>
                <p className="text-xs text-muted-foreground">
                  {t('namespaceEnrollment.version', { version: grant.version })}{grant.createdAt ? ' · ' + formatLocalDateTime(grant.createdAt, i18n.language) : ''}
                </p>
                {grant.revokedAt ? <p className="text-xs text-muted-foreground">{t('namespaceEnrollment.history.revokedOn', { time: formatLocalDateTime(grant.revokedAt, i18n.language) })}</p> : null}
              </div>
              <div className="flex flex-wrap items-center gap-2">
                <EnrollmentStatus status={grant.status} />
                {revoke && (grant.status === 'EFFECTIVE' || grant.status === 'SUSPENDED') && grant.id !== undefined && grant.policyId !== undefined && grant.policyVersion !== undefined ? (
                  <Button variant="outline" data-testid={'enrollment-revoke-' + grant.id} onClick={(event) => {
                    opener.current = event.currentTarget
                    remove.reset()
                    setSelected(grant)
                  }}>
                    {t('namespaceEnrollment.actions.revoke')}
                  </Button>
                ) : null}
              </div>
            </li>
          ))}
        </ul>
      )}
      {selected ? (
        <EnrollmentDialog title={t('namespaceEnrollment.history.revokeTitle')} description={t('namespaceEnrollment.history.revokeHelp', { user: selected.userId, target: label(selected.namespaceId) })}
          busy={remove.isPending} onClose={() => setSelected(null)} returnFocus={() => {
            if (opener.current?.isConnected) opener.current.focus({ preventScroll: true })
            else heading.current?.focus({ preventScroll: true })
          }}>
          {remove.error ? <EnrollmentError error={remove.error} /> : null}
          <DialogFooter className="items-stretch sm:items-center sm:justify-end">
            <Button variant="outline" disabled={remove.isPending} onClick={() => setSelected(null)}>{t('dialog.cancel')}</Button>
            <Button variant="destructive" data-testid="enrollment-revoke-confirm" disabled={remove.isPending} onClick={() => remove.mutate(selected)}>
              {remove.isPending ? t('dialog.processing') : t('namespaceEnrollment.actions.revoke')}
            </Button>
          </DialogFooter>
        </EnrollmentDialog>
      ) : null}
    </>
  )
}

function AutomaticWork({ scope, policy, canIssue }: HistoryProps) {
  const { t } = useTranslation()
  const [page, setPage] = useState(0)
  const work = useQuery({
    queryKey: [...scope.queryKey, 'work', policy.id, page],
    queryFn: ({ signal }) => scope.api.work(policy.id, page, ENROLLMENT_PAGE_SIZE, signal),
    retry: false,
    meta: ENROLLMENT_META,
  })
  const retry = useMutation({
    mutationFn: (workId: number) => scope.api.retryWork(policy.id, workId),
    onSuccess: () => scope.refresh(true),
    meta: ENROLLMENT_META,
  })
  if (work.isPending) return <EnrollmentLoading />
  if (work.error) return <EnrollmentError error={work.error} onRetry={() => void work.refetch()} />
  const items = work.data.items ?? []
  return (
    <>
      {retry.error ? <EnrollmentError error={retry.error} /> : null}
      {items.length === 0 ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.history.noWork')}</p> : (
        <ul className="divide-y rounded-lg border">
          {items.map((item) => {
            const id = item.id
            const target = policy.targets?.find((target) => target.id === item.namespaceId)
            return (
              <li key={id} className="flex flex-wrap items-start justify-between gap-3 px-3 py-2.5 text-sm">
                <div className="min-w-0 break-words">
                  <p className="font-medium">{item.userId} · {target?.displayName || target?.slug || t('namespaceEnrollment.targetId', { id: item.namespaceId })}</p>
                  <p className="text-muted-foreground">{t('namespaceEnrollment.version', { version: item.version })} · {t('namespaceEnrollment.history.attempts', { count: item.attempts })}</p>
                  {item.reason ? <p className="text-xs text-muted-foreground">
                    {t('namespaceEnrollment.reason.' + item.reason, { defaultValue: t('namespaceEnrollment.reason.unknown') })}
                  </p> : null}
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  <EnrollmentStatus status={item.status} />
                  {canIssue && item.retryable && id !== undefined ? (
                    <Button variant="outline" data-testid={'enrollment-work-retry-' + id} disabled={retry.isPending} onClick={() => retry.mutate(id)}>
                      {retry.isPending && retry.variables === id ? t('dialog.processing') : t('namespaceEnrollment.actions.retry')}
                    </Button>
                  ) : null}
                </div>
              </li>
            )
          })}
        </ul>
      )}
      <Pagination page={page} totalPages={Math.ceil((work.data.total ?? 0) / ENROLLMENT_PAGE_SIZE)} onPageChange={setPage} disabled={retry.isPending} mobileCompact />
    </>
  )
}

const AUDIT_ACTIONS = ['POLICY_CREATED', 'POLICY_ENABLED', 'POLICY_PAUSED', 'POLICY_UPDATED', 'POLICY_ARCHIVED',
  'BACKFILL_CONFIRMED', 'BACKFILL_RETRIED', 'WORK_RETRIED', 'GRANTED', 'REVOKED']
const AUDIT_RESULT_LABELS = {
  SUCCESS: 'toast.success',
  DENIED: 'namespaceEnrollment.auditFilter.denied',
  FAILED: 'namespaceEnrollment.status.FAILED',
} as const

function isAuditResult(value?: string): value is keyof typeof AUDIT_RESULT_LABELS {
  return value !== undefined && Object.prototype.hasOwnProperty.call(AUDIT_RESULT_LABELS, value)
}

function EnrollmentAudit({ scope, policy }: HistoryProps) {
  const { t } = useTranslation()
  const fieldId = useId()
  const [page, setPage] = useState(0)
  const [filters, setFilters] = useState<EnrollmentAuditFilters>({})
  const [draftAction, setDraftAction] = useState('all')
  const [draftResult, setDraftResult] = useState('all')
  const audit = useQuery({
    queryKey: [...scope.queryKey, 'audit', policy.id, filters, page],
    queryFn: ({ signal }) => scope.api.audit(policy.id, page, ENROLLMENT_PAGE_SIZE, filters, signal),
    retry: false,
    meta: ENROLLMENT_META,
  })
  return (
    <>
      <form data-testid="enrollment-audit-filters" className="flex flex-col gap-3"
        onSubmit={(event) => {
          event.preventDefault()
          const form = new FormData(event.currentTarget)
          const userId = String(form.get('userId') ?? '').trim()
          const namespaceId = String(form.get('namespaceId') ?? '').trim()
          const sourceKey = String(form.get('sourceKey') ?? '').trim()
          const revision = String(form.get('revision') ?? '').trim()
          setFilters({ userId: userId || undefined, namespaceId: namespaceId ? Number(namespaceId) : undefined,
            sourceKey: sourceKey || undefined, action: draftAction === 'all' ? undefined : draftAction,
            revision: revision ? Number(revision) : undefined, result: isAuditResult(draftResult) ? draftResult : undefined })
          setPage(0)
        }}
        onReset={() => { setDraftAction('all'); setDraftResult('all'); setFilters({}); setPage(0) }}>
        <div className="grid items-end gap-3 sm:grid-cols-2 lg:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)_auto]">
          <div className="flex min-w-0 flex-col gap-1.5">
            <Label htmlFor={fieldId + '-action'}>{t('namespaceEnrollment.auditFilter.action')}</Label>
            <Select value={draftAction} onValueChange={setDraftAction}>
              <SelectTrigger id={fieldId + '-action'} data-testid="enrollment-audit-action"><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectGroup>
                  <SelectItem value="all">{t('namespaceEnrollment.auditFilter.allActions')}</SelectItem>
                  {AUDIT_ACTIONS.map((value) => {
                    const action = 'NAMESPACE_ENROLLMENT_' + value
                    return <SelectItem key={action} value={action} className="break-words">{t('namespaceEnrollment.audit.' + action)}</SelectItem>
                  })}
                </SelectGroup>
              </SelectContent>
            </Select>
          </div>
          <div className="flex min-w-0 flex-col gap-1.5">
            <Label htmlFor={fieldId + '-result'}>{t('namespaceEnrollment.auditFilter.result')}</Label>
            <Select value={draftResult} onValueChange={setDraftResult}>
              <SelectTrigger id={fieldId + '-result'} data-testid="enrollment-audit-result"><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectGroup>
                  <SelectItem value="all">{t('namespaceEnrollment.auditFilter.allResults')}</SelectItem>
                  {Object.entries(AUDIT_RESULT_LABELS).map(([result, label]) => <SelectItem key={result} value={result}>{t(label)}</SelectItem>)}
                </SelectGroup>
              </SelectContent>
            </Select>
          </div>
          <div className="flex flex-wrap gap-2">
            <Button type="submit" variant="outline" data-testid="enrollment-audit-apply">{t('namespaceEnrollment.auditFilter.apply')}</Button>
            <Button type="reset" variant="ghost" data-testid="enrollment-audit-clear">{t('namespaceEnrollment.auditFilter.clear')}</Button>
          </div>
        </div>
        <details className="rounded-md border px-3 py-2 text-sm"
          onInvalidCapture={(event) => { event.currentTarget.open = true }}>
          <summary data-testid="enrollment-audit-advanced" className="cursor-pointer font-medium">
            {t('namespaceEnrollment.auditFilter.advanced')}
          </summary>
          <div className="mt-3 grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
            <div className="flex min-w-0 flex-col gap-1.5">
              <Label htmlFor={fieldId + '-user'}>{t('namespaceEnrollment.auditFilter.beneficiary')}</Label>
              <Input id={fieldId + '-user'} data-testid="enrollment-audit-user" name="userId" maxLength={128} />
            </div>
            <div className="flex min-w-0 flex-col gap-1.5">
              <Label htmlFor={fieldId + '-namespace'}>{t('namespaceEnrollment.auditField.namespaceId')}</Label>
              <Input id={fieldId + '-namespace'} data-testid="enrollment-audit-namespace" name="namespaceId" type="number"
                min={1} max={Number.MAX_SAFE_INTEGER} step={1} list={fieldId + '-namespaces'} />
              <datalist id={fieldId + '-namespaces'}>
                {policy.targets?.map((target) => <option key={target.id} value={target.id} label={target.displayName || target.slug} />)}
              </datalist>
            </div>
            <div className="flex min-w-0 flex-col gap-1.5">
              <Label htmlFor={fieldId + '-source'}>{t('namespaceEnrollment.auditFilter.source')}</Label>
              <Input id={fieldId + '-source'} data-testid="enrollment-audit-source" name="sourceKey" maxLength={256}
                list={fieldId + '-sources'} />
              <datalist id={fieldId + '-sources'}>
                {policy.sources?.map((source) => <option key={source.id} value={source.id} label={source.label} />)}
              </datalist>
            </div>
            <div className="flex min-w-0 flex-col gap-1.5">
              <Label htmlFor={fieldId + '-revision'}>{t('namespaceEnrollment.auditField.revision')}</Label>
              <Input id={fieldId + '-revision'} data-testid="enrollment-audit-revision" name="revision" type="number"
                min={1} max={Number.MAX_SAFE_INTEGER} step={1} />
            </div>
          </div>
        </details>
      </form>
      {audit.isPending ? <EnrollmentLoading /> : null}
      {audit.error ? <EnrollmentError error={audit.error} onRetry={() => void audit.refetch()} /> : null}
      {audit.isSuccess ? (
        <>
          <p role="status" className="text-sm text-muted-foreground">
            {t('namespaceEnrollment.auditFilter.eventCount', { count: audit.data.total ?? 0 })}
            {Object.values(filters).some(Boolean) ? ` · ${t('namespaceEnrollment.auditFilter.active')}` : null}
          </p>
          <AuditEvents events={audit.data.items ?? []} filtered={Object.values(filters).some(Boolean)} policy={policy} />
          <Pagination page={page} totalPages={Math.ceil((audit.data.total ?? 0) / ENROLLMENT_PAGE_SIZE)} onPageChange={setPage} mobileCompact />
        </>
      ) : null}
    </>
  )
}

function AuditEvents({ events, filtered, policy }: { events: EnrollmentAuditEvent[]; filtered: boolean; policy: ManagedEnrollmentPolicy }) {
  const { t, i18n } = useTranslation()
  return events.length === 0 ? (
    <p className="text-sm text-muted-foreground">{t(filtered ? 'namespaceEnrollment.auditFilter.noMatches' : 'namespaceEnrollment.history.noAudit')}</p>
  ) : (
    <ul className="divide-y rounded-lg border">
      {events.map((event) => {
        const entries = auditEntries(event.detail)
        const namespaceId = entries.find(([key]) => key === 'namespaceId')?.[1]
        const target = policy.targets?.find(({ id }) => String(id) === namespaceId)
        const targetName = target?.displayName || target?.slug
        const actor = t('namespaceEnrollment.history.actor', { actor: event.actorId || t('namespaceEnrollment.auditFilter.systemActor') })
        const result = t(isAuditResult(event.result) ? AUDIT_RESULT_LABELS[event.result] : 'namespaceEnrollment.unknown')
        return (
          <li key={event.id} className="flex min-w-0 flex-col gap-2 px-3 py-3 text-sm">
            <div className="flex min-w-0 flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
              <p className="min-w-0 break-words font-medium">{t('namespaceEnrollment.audit.' + event.action, { defaultValue: t('namespaceEnrollment.audit.unknown') })}</p>
              <span className="rounded-full bg-muted px-2 py-0.5 text-xs font-medium">
                {t('namespaceEnrollment.auditFilter.result')}{' · '}{result}
              </span>
            </div>
            <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 text-sm text-muted-foreground">
              <p className="min-w-0 break-words">
                {targetName || actor}
              </p>
              <time className="text-xs" dateTime={event.createdAt}>{formatLocalDateTime(event.createdAt, i18n.language)}</time>
            </div>
            {entries.length > 0 ? (
              <details>
                <summary className="w-fit cursor-pointer text-sm text-muted-foreground">{t('namespaceEnrollment.auditFilter.eventDetails')}</summary>
                {targetName ? <p className="mt-2 break-words text-xs text-muted-foreground">{actor}</p> : null}
                <AuditDetails entries={entries} />
              </details>
            ) : null}
          </li>
        )
      })}
    </ul>
  )
}

const auditFields = ['revision', 'namespaceId', 'namespaceIds', 'userId', 'sourceKey', 'sourceIds', 'runId', 'workId', 'origin', 'reason',
  'predecessorPolicyId', 'predecessorPolicyVersion', 'predecessorGrantId',
  'affectedAccounts', 'affectedGrants', 'removedNamespaceIds', 'removedSourceIds']

function AuditDetails({ entries }: { entries: Array<[string, string]> }) {
  const { t } = useTranslation()
  return (
    <dl className="mt-2 grid gap-x-3 gap-y-1 text-xs sm:grid-cols-[auto_minmax(0,1fr)]">
      {entries.map(([key, value]) => (
        <div key={key} className="contents">
          <dt className="text-muted-foreground">{t('namespaceEnrollment.auditField.' + key)}</dt>
          <dd className="min-w-0 break-words">
            {key === 'reason' || key === 'origin'
              ? t('namespaceEnrollment.' + key + '.' + value, {
                defaultValue: t(key === 'reason' ? 'namespaceEnrollment.reason.unknown' : 'namespaceEnrollment.unknown'),
              })
              : value}
          </dd>
        </div>
      ))}
    </dl>
  )
}

function auditEntries(detail?: string | null): Array<[string, string]> {
  if (!detail) return []
  let data: unknown
  try { data = JSON.parse(detail) } catch { return [] }
  if (!data || typeof data !== 'object') return []
  const scalar = (value: unknown): value is string | number => typeof value === 'string' || typeof value === 'number'
  const entries = new Map<string, unknown>(Object.entries(data))
  return auditFields.flatMap<[string, string]>((key) => {
    const value = entries.get(key)
    if (scalar(value)) return [[key, String(value)]]
    if (Array.isArray(value) && value.length && value.every(scalar)) return [[key, value.join(', ')]]
    return []
  })
}
