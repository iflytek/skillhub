import { useEffect, useId, useRef, useState } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { Network } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import type { TFunction } from 'i18next'
import { organizationLdapDirectoryApi as api, type LdapSyncIndex, type LdapSyncRun, type LdapSyncChange } from '@/api/client'
import { ApiError } from '@/shared/lib/api-error'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import { LdapBatchDialog, LdapEmployees } from './organization-ldap-batch'
import { ldapKey, ldapRead, localErrors, useExpired, useRefreshLdap, type DirectorySource, type LdapScope } from './organization-ldap-queries'
import { LdapError, LdapSelect, LdapSelection, type LdapRow } from './organization-ldap-selection'
import { LdapSchedule, LdapSettings } from './organization-ldap-settings'

type Props = {
  scope: LdapScope
  source: DirectorySource
  index: LdapSyncIndex
  onMappings: () => void
}

export function LdapDirectorySource({ scope, source, index, targeted, onMappings }: Props & { targeted: boolean }) {
  const { t, i18n } = useTranslation()
  const panel = useId()
  const heading = useRef<HTMLHeadingElement>(null)
  const [expanded, setExpanded] = useState(targeted)
  const active = source.status === 'ACTIVE'
  const template = index.templates?.find((item) => item.key === source.config?.template)
  const [tab, setTab] = useState(active ? 'runs' : 'settings')
  useEffect(() => {
    if (targeted) setExpanded(true)
  }, [targeted])
  const settings = { scope, source, index, template }
  return <section className="flex min-w-0 flex-col gap-4 px-4 py-4 text-sm [overflow-wrap:anywhere] sm:px-5">
    <div className="flex flex-wrap items-center justify-between gap-3">
      <div className="flex min-w-0 items-start gap-3">
        <span className="grid size-9 shrink-0 place-items-center rounded-lg bg-muted text-muted-foreground"><Network className="size-4" aria-hidden="true" /></span>
        <div className="min-w-0">
          <h3 ref={heading} id={`organization-directory-source-${source.id}`} tabIndex={-1} className="scroll-mt-24 font-semibold">
            {source.config?.name} · {t('ldapSync.title')}
          </h3>
          <p className="text-muted-foreground">{source.intervalMinutes ? t('ldapSync.every', { count: source.intervalMinutes }) : t('ldapSync.manual')}
            {source.autoSuspend && <> · {t('ldapSync.automatic')}</>}</p>
        </div>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <span className="rounded-full bg-muted px-2.5 py-1 text-xs font-medium">{t(`organizationConnections.status.${source.status}`)}</span>
        <Button variant="outline" size="sm" aria-controls={panel} aria-expanded={expanded} onClick={() => setExpanded(!expanded)}>
          {t(expanded ? 'dialog.close' : 'organizationConnections.details')}
        </Button>
      </div>
    </div>
    <div id={panel} hidden={!expanded}>
      {expanded && <div className="flex min-w-0 flex-col gap-3">
        <p className="text-muted-foreground">{t('ldapSync.times', { read: formatLocalDateTime(source.lastRead, i18n.language),
          applied: formatLocalDateTime(source.lastApplied, i18n.language) })}</p>
        {active && !source.verified && <p role="alert">{t('ldapSync.reason.DISABLED')}</p>}
        <Tabs value={tab === 'employees' && !index.canManage ? 'runs' : tab} onValueChange={setTab}>
          <TabsList aria-label={source.config?.name} className="mb-4 flex max-w-full flex-wrap justify-start gap-x-4 gap-y-0">
            <TabsTrigger value="settings">{t('organizationDirectoryWorkspace.sourceSettings')}</TabsTrigger>
            <TabsTrigger value="runs">{t('ldapSync.runs')}</TabsTrigger>
            <TabsTrigger value="schedule">{t('ldapSync.schedule')}</TabsTrigger>
            {index.canManage && <TabsTrigger value="employees">{t('organizationDirectoryEmployees.title')}</TabsTrigger>}
          </TabsList>
          <TabsContent value="settings"><LdapSettings {...settings} /></TabsContent>
          <TabsContent value="runs"><LdapRuns scope={scope} source={source} index={index} onMappings={onMappings}
            onSettings={() => { setTab('settings'); heading.current?.focus() }} /></TabsContent>
          <TabsContent value="schedule"><LdapSchedule key={source.version} {...settings} /></TabsContent>
          {index.canManage && <TabsContent value="employees"><LdapEmployees key={source.version} scope={scope} source={source} /></TabsContent>}
        </Tabs>
        {index.canRegister && active && source.loginConnectionId && tab !== 'runs' && <LdapBatchDialog scope={scope} sources={[source]} />}
      </div>}
    </div>
  </section>
}

function runStatus(t: TFunction, status?: string) {
  return t(`ldapSync.run.${status}`, { defaultValue: t(`organizationDirectoryReconciliation.runStatus.${status}`, { defaultValue: t('organizationDirectoryEmployees.unknown') }) })
}

function LdapRuns({ scope, source, index, onMappings, onSettings }: Props & { onSettings: () => void }) {
  const { t, i18n } = useTranslation()
  const [runId, setRunId] = useState<string>()
  const heading = useRef<HTMLHeadingElement>(null)
  const refresh = useRefreshLdap(scope)
  const query = useQuery({
    ...ldapRead,
    queryKey: [...ldapKey(scope), source.id, 'runs', !!index.canManage],
    queryFn: ({ signal }) => api.runs(scope.organizationId, source.id, signal),
    refetchInterval: (query) => query.state.data?.[0]?.status === 'RUNNING' ? 5000 : false,
  })
  const records = query.isSuccess ? query.data : []
  const latest = records[0]
  const run = records.find((item) => item.id === runId) ?? latest
  const preview = useMutation({
    ...localErrors,
    mutationFn: () => api.preview(scope.organizationId, source.id),
    onSettled: async () => {
      await refresh(true)
      setRunId(undefined)
      heading.current?.focus()
    },
  })
  const enabled = index.canManage && source.status === 'ACTIVE' && source.verified
  const busy = preview.isPending || latest?.status === 'RUNNING'
  return <div className="flex min-w-0 flex-col gap-4">
    <div className="flex flex-wrap items-center gap-2">
      {enabled && <Button disabled={busy} onClick={() => preview.mutate()}>{t(busy ? 'ldapSync.run.RUNNING' : 'ldapSync.preview')}</Button>}
      <Button size="sm" variant="outline" disabled={query.isFetching || preview.isPending} onClick={() => void refresh()}>{t('organizationConnections.refresh')}</Button>
      {index.canManage && <Button size="sm" variant="ghost" onClick={onSettings}>{t('ldapSync.reviewScope')}</Button>}
    </div>
    <LdapError error={preview.error} />
    <LdapError error={query.error} retry={() => void query.refetch()} />
    <h4 ref={heading} tabIndex={-1} className="font-semibold" aria-live="polite">
      {query.isPending ? t('organizations.loading') : latest ? t('ldapSync.lastResult', { result: runStatus(t, latest.status), time: formatLocalDateTime(latest.createdAt, i18n.language) })
        : query.isSuccess ? t('organizationDirectoryReconciliation.noRuns') : null}
    </h4>
    {run?.id && <>
      <LdapSelect label={t('organizationDirectoryReconciliation.history')} value={run.id} onChange={setRunId}
        options={records.flatMap((record) => record.id ? [{ value: record.id,
          label: `${formatLocalDateTime(record.createdAt, i18n.language)} · ${runStatus(t, record.status)} · ${record.id.slice(0, 8)}` }] : [])} />
      <RunReview key={run.id} scope={scope} source={source} index={index} run={{ ...run, id: run.id }} onMappings={onMappings}
        current={!!enabled && run.id === latest?.id && source.version === run.version && !busy} />
    </>}
  </div>
}

const protectedActions = new Set(['MISSING', 'SUSPEND', 'RESTORE'])
const permissions = new Set(['REFERENCE', 'UNLINK', 'JOIN', 'LEAVE', 'UPDATE_GROUP', 'REMOVE_GROUP', 'ADD_GROUP', 'MISSING', 'SUSPEND', 'RESTORE'])
function describe(t: TFunction, change: LdapSyncChange) {
  if (!change.detail) return ''
  if (change.detail === 'DISABLED') return t('ldapSync.reason.disabledMember')
  if (change.action === 'REFERENCE') return t('ldapSync.original', { source: t(`ldapSync.origin.${change.detail}`, { defaultValue: change.detail }) })
  if (['JOIN', 'LEAVE', 'ADD_USER', 'UPDATE_USER', 'UPDATE_GROUP'].includes(change.action ?? '')) return change.detail
  return t(`ldapSync.reason.${change.detail}`, { defaultValue: t('ldapSync.reviewScope') })
}

function RunReview({ scope, source, index, run, onMappings, current }: Props & { run: LdapSyncRun & { id: string }; current: boolean }) {
  const { t, i18n } = useTranslation()
  const refresh = useRefreshLdap(scope)
  const [selected, setSelected] = useState(new Set<string>())
  const [confirm, setConfirm] = useState<'scope' | 'apply'>()
  const heading = useRef<HTMLHeadingElement>(null)
  const expired = useExpired(run.expiresAt)
  const submit = useMutation({
    ...localErrors,
    mutationFn: async (kind: 'scope' | 'apply') => kind === 'scope'
      ? api.update(scope.organizationId, source.id, source.version, { action: 'approve-scope', body: { runId: run.id } })
      : api.apply(scope.organizationId, source.id, run.id, Array.from(selected)),
    onSettled: async () => { await refresh(true); heading.current?.focus() },
  })
  const invalid = submit.error instanceof ApiError && [400, 401, 403, 404, 409].includes(submit.error.status)
  const actionable = current && !expired && !invalid && !submit.isSuccess
  const ready = actionable && run.status === 'READY'
  const scopeChange = actionable && run.status === 'SCOPE_CHANGED'
  const applied = run.status === 'APPLIED'
  const stale = expired && ['READY', 'SCOPE_CHANGED'].includes(run.status ?? '')
  const changes = index.canManage && !expired && !invalid ? run.changes ?? [] : []
  const byId = new Map(changes.map((change) => [change.id, change]))
  const reviewed = new Set(run.selected)
  const chosen = changes.filter((change) => change.id && (applied ? reviewed : selected).has(change.id))
  const missing = new Set(chosen.flatMap((change) => change.requires ?? []).filter((id) => !selected.has(id)))
  const name = (id: string) => byId.get(id)?.label || t('organizationDirectoryEmployees.unknown')
  const groups = new Map<string, string>()
  const memberships = new Map<string, string[]>()
  const counts = new Map<string, number>()
  for (const item of changes) {
    if (item.action) counts.set(item.action, (counts.get(item.action) ?? 0) + 1)
    if (!item.groupId) continue
    const relation = item.action === 'JOIN' || item.action === 'LEAVE'
    groups.set(item.groupId, (relation ? item.detail : item.label) || item.groupId)
    if (relation) for (const required of item.requires ?? []) {
      const ids = memberships.get(required) ?? []
      ids.push(item.groupId)
      memberships.set(required, ids)
    }
  }
  const rows: LdapRow[] = changes.flatMap((item) => {
    if (!item.id || !item.action) return []
    const needsApproval = protectedActions.has(item.action) && !index.canSuspendMembers
    const requires = item.requires?.filter((id) => !selected.has(id))
    return [{ id: item.id, label: item.label || t('organizationDirectoryEmployees.unnamed'), category: item.action,
      categoryLabel: t(`ldapSync.action.${item.action}`), groups: item.groupId ? [item.groupId] : memberships.get(item.id),
      selectable: !!item.selectable && !needsApproval,
      detail: <>
        <p>{describe(t, item)}</p>
        {item.detail === 'OWNER_PROTECTED' && <Link to="/dashboard/organizations/$organizationId" params={{ organizationId: scope.organizationId }}
          search={{ section: 'members' }} className={buttonVariants({ variant: 'outline', size: 'sm' })}>{t('ldapSync.handover')}</Link>}
        {needsApproval && ready && <p>{t('ldapSync.handoff')}</p>}
        {ready && !!requires?.length && <p>{t('ldapSync.requires', { names: requires.map(name).join(', ') })}</p>}
        {applied && <p className="font-medium">{t(reviewed.has(item.id) ? 'organizationDirectoryReconciliation.runStatus.APPLIED' : 'ldapSync.remaining')}</p>}
      </>,
    }]
  })
  const affected = chosen.filter((item) => permissions.has(item.action ?? '')).length
  const pauses = chosen.filter((item) => item.action === 'SUSPEND' || item.action === 'MISSING').length
  const canApply = ready && selected.size > 0 && !missing.size && chosen.length === selected.size && !submit.isPending
  const warning = t('ldapSync.impact', { count: selected.size, affected, pauses })
  const appliedCount = run.appliedCount ?? reviewed.size
  const total = run.totalChanges ?? rows.length
  return <div className="flex min-w-0 flex-col gap-3">
    <h5 tabIndex={-1} ref={heading} className="font-semibold" role="status">{runStatus(t, stale ? 'STALE' : run.status)}</h5>
    <p className="text-muted-foreground">{t(run.trigger === 'SCHEDULED' ? 'ldapSync.scheduled' : 'ldapSync.manual')} · {run.actor} · {t('organizationLdapConnection.version', { revision: run.version })} · {t('ldapSync.trace', { trace: run.id })}</p>
    {run.scopeSummary && <p>{t('ldapSync.scope', { summary: run.scopeSummary })}</p>}
    <p>{t('ldapSync.stats', { total, auto: run.autoSuspended ?? 0, nested: run.skippedNested ?? 0, excluded: run.excluded ?? 0 })}</p>
    {run.status === 'NO_CHANGES' && run.peopleCount === 0 && <p>{t('ldapSync.noPeople')}</p>}
    {run.diagnostic && <p role="alert" className="text-destructive">{t(run.diagnostic.startsWith('LDAP_') ? `organizationLdapConnection.failure.${run.diagnostic}` : `ldapSync.reason.${run.diagnostic}`, { defaultValue: t('ldapSync.failed') })}</p>}
    {run.status === 'STALE' || stale || invalid ? <p role="alert">{t('ldapSync.reason.STALE')}</p> : null}
    {(ready || scopeChange) && <p>{t('ldapSync.expires', { time: formatLocalDateTime(run.expiresAt, i18n.language) })}</p>}
    {scopeChange && <Button className="self-start" variant="outline" disabled={submit.isPending} onClick={() => setConfirm('scope')}>{t('ldapSync.approve')}</Button>}
    {applied && <div className="flex flex-col gap-2 border-y py-3" role="status">
      <p className="font-medium">{t('ldapSync.result', { applied: appliedCount, remaining: Math.max(0, total - appliedCount) })}</p>
      {chosen.length > 0 && <p>{t('ldapSync.followup', { count: chosen.filter((item) => item.action === 'ADD_USER').length, affected })}</p>}
      <p>{t('ldapSync.independent')}</p>
      {index.canRegister && source.status === 'ACTIVE' && source.loginConnectionId ? <LdapBatchDialog scope={scope} sources={[source]} /> : <p>{t('ldapSync.noPair')}</p>}
    </div>}
    {(applied || (run.autoSuspended ?? 0) > 0) && <Button variant="outline" className="self-start" onClick={onMappings}>{t('organizationOnboardingOverview.viewMappings')}</Button>}
    <LdapError error={submit.error} />
    {submit.isPending && <p role="status">{t('dialog.processing')}</p>}
    {rows.length > 0 && <>
      <p>{Array.from(counts, ([action, count]) => `${t(`ldapSync.action.${action}`)} ${count}`).join(' · ')}</p>
      <LdapSelection rows={rows} title={t('ldapSync.object')} groupLabels={groups} disabled={submit.isPending}
        selection={ready ? { ids: selected, update: setSelected } : undefined}>
        {ready && <>
          <p role="status">{warning}</p>
          {missing.size > 0 && <p role="alert" className="text-destructive">{t('ldapSync.requires', { names: Array.from(missing, name).join(', ') })}</p>}
          <Button disabled={!canApply} className="self-start" aria-haspopup="dialog" onClick={() => setConfirm('apply')}>{t('organizationDirectoryReconciliation.reviewApply')}</Button>
        </>}
      </LdapSelection>
    </>}
    <ConfirmDialog open={confirm === 'scope' ? scopeChange : confirm === 'apply' && canApply}
      title={t(confirm === 'scope' ? 'ldapSync.approve' : 'organizationDirectoryReconciliation.confirmTitle')}
      description={<>{source.config?.name} · {confirm === 'scope' ? t('ldapSync.approveHint', { summary: run.scopeSummary })
        : <>{warning} {t('ldapSync.applyHint')}</>}</>}
      variant={pauses || chosen.some((item) => item.action === 'REMOVE_GROUP' || item.action === 'UNLINK') ? 'destructive' : 'default'}
      confirmText={t(confirm === 'scope' ? 'ldapSync.approve' : 'organizationDirectoryReconciliation.apply')}
      onOpenChange={(next) => { if (!next) setConfirm(undefined) }}
      onCloseAutoFocus={(event) => { event.preventDefault(); heading.current?.focus() }}
      onConfirm={() => { if (confirm && (confirm === 'scope' ? scopeChange : canApply)) submit.mutate(confirm) }} />
  </div>
}
