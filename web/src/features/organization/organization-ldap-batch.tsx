import { useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery } from '@tanstack/react-query'
import { organizationLdapDirectoryApi as api, type LdapSyncEmployee, type LdapSyncBatch } from '@/api/client'
import { ApiError } from '@/shared/lib/api-error'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { hasSourceId, ldapKey, ldapRead, localErrors, useExpired, useLdapIndex, useRefreshLdap, type DirectorySource, type LdapScope } from './organization-ldap-queries'
import { LdapError, LdapSelect, LdapSelection, type LdapRow } from './organization-ldap-selection'

export function EmployeeBatchEntry(scope: LdapScope) {
  const { t } = useTranslation()
  const { index, error, refetch } = useLdapIndex(scope)
  if (error) return <LdapError error={error} retry={() => void refetch()} />
  if (!index?.enabled || !index.canRegister || !index.sources?.length) return null
  const eligible = index.sources?.filter(hasSourceId).filter((item) => item.status === 'ACTIVE' && item.loginConnectionId) ?? []
  if (!eligible.length) return <p className="text-sm text-muted-foreground">{t('ldapSync.noPair')}</p>
  return <LdapBatchDialog scope={scope} sources={eligible} />
}

export function LdapBatchDialog({ scope, sources }: { scope: LdapScope; sources: DirectorySource[] }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const [sourceId, setSourceId] = useState<string>()
  const source = sourceId ? sources.find((item) => item.id === sourceId) : sources[0]
  return <Dialog open={open} onOpenChange={(next) => {
    if (busy) return
    if (next) setSourceId(sources[0]?.id)
    setOpen(next)
  }}>
    <DialogTrigger asChild><Button size="sm" className="h-auto min-h-8 max-w-full self-start whitespace-normal">{t('ldapSync.register')}</Button></DialogTrigger>
    <DialogContent className="w-[min(calc(100vw-2rem),56rem)] grid-cols-1 p-4 text-sm [overflow-wrap:anywhere] sm:p-6" hideClose>
      <DialogHeader>
        <DialogTitle>{t('ldapSync.register')}</DialogTitle>
        <DialogDescription>{t('ldapSync.batchHint')}</DialogDescription>
      </DialogHeader>
      <div className="grid items-end gap-3 sm:grid-cols-2">
        <LdapSelect label={t('organizationDirectoryEmployees.source')} value={source?.id ?? ''} onChange={setSourceId} disabled={busy || sources.length === 1}
          options={sources.map((item) => ({ value: item.id, label: item.config?.name || item.id }))} />
        <p>{t('ldapSync.destination', { org: scope.organizationName || scope.organizationId, login: source?.loginConnectionId })}</p>
      </div>
      {open && source?.loginConnectionId ? <BatchForm key={JSON.stringify([source.id, source.version, source.loginConnectionId])}
        source={source} scope={scope} onBusy={setBusy} onClose={() => setOpen(false)} />
        : <><p role="alert">{t('ldapSync.noPair')}</p><Button variant="outline" onClick={() => setOpen(false)}>{t('dialog.close')}</Button></>}
    </DialogContent>
  </Dialog>
}

function BatchForm({ scope, source, onBusy, onClose }: {
  scope: LdapScope; source: DirectorySource; onBusy: (value: boolean) => void; onClose: () => void
}) {
  const { t, i18n } = useTranslation()
  const [selected, setSelected] = useState(new Set<string>())
  const [review, setReview] = useState<LdapSyncBatch>()
  const refresh = useRefreshLdap(scope)
  const heading = useRef<HTMLHeadingElement>(null)
  const expired = useExpired(review?.expiresAt)
  const query = useQuery({
    ...ldapRead,
    queryKey: [...ldapKey(scope), source.id, 'candidates', source.version, source.loginConnectionId],
    queryFn: ({ signal }) => api.candidates(scope.organizationId, source.id, signal),
    enabled: !review,
  })
  const submit = useMutation({
    ...localErrors,
    mutationFn: (batchId?: string) => batchId ? api.confirmBatch(scope.organizationId, source.id, batchId)
      : api.checkBatch(scope.organizationId, source.id, Array.from(selected)),
    onSuccess: async (result) => {
      setReview(result)
      if (result.applied) await refresh(true)
    },
    onSettled: () => onBusy(false),
  })
  useEffect(() => {
    if (review) heading.current?.focus()
  }, [review])
  const busy = submit.isPending
  const rows: LdapRow[] = query.isSuccess ? query.data.flatMap((person) => person.membershipId ? [{
    id: person.membershipId, label: person.label || person.loginName || person.membershipId, search: person.loginName,
    category: 'PENDING', categoryLabel: t('ldapSync.person.PENDING'), groups: person.groups,
    detail: [person.loginName, ...(person.groups ?? [])].filter(Boolean).join(' · '), selectable: true,
  }] : []) : []
  const eligible = rows.filter((row) => selected.has(row.id)).length
  const changed = !review && query.isSuccess && eligible !== selected.size
  const outcomes: LdapRow[] = (review?.rows ?? []).flatMap((person) => person.membershipId ? [{
    id: person.membershipId, label: person.label || person.membershipId, category: person.status ?? 'UNAVAILABLE',
    categoryLabel: t(`ldapSync.batch.${review?.applied && person.status === 'READY' ? 'REGISTERED' : person.status}`, { defaultValue: t('ldapSync.batch.UNAVAILABLE') }),
    detail: person.membershipId,
  }] : [])
  const ready = outcomes.filter((row) => row.category === 'READY').length
  const existing = outcomes.filter((row) => row.category === 'REGISTERED').length
  const conflicts = outcomes.filter((row) => ['AMBIGUOUS', 'IDENTITY_CONFLICT', 'REVOKED', 'CONSUMED', 'BOUND'].includes(row.category)).length
  const rejected = submit.error instanceof ApiError && [400, 401, 403, 404, 409].includes(submit.error.status)
  const applied = !!review?.applied
  return <div className="flex min-w-0 flex-col gap-4" aria-busy={busy}>
    <h3 tabIndex={-1} className="font-semibold" ref={heading}>{t(applied ? 'ldapSync.registered' : review ? 'ldapSync.review' : 'ldapSync.pending')}</h3>
    {review ? <>
      <p role="status">{applied ? t('ldapSync.afterBatch') : t('ldapSync.totals', {
        ready, existing, conflicts, skipped: outcomes.length - ready - existing - conflicts,
      })}</p>
      {!applied && <p>{t(expired || rejected ? 'ldapSync.batchExpired' : 'ldapSync.expires', {
        time: review.expiresAt && formatLocalDateTime(review.expiresAt, i18n.language),
      })}</p>}
      <LdapSelection key={review.id} rows={outcomes} title={t('organizationDirectoryEmployees.employee')} />
    </> : <>
      {query.isPending && <p role="status">{t('organizations.loading')}</p>}
      <LdapError error={query.error} retry={() => void query.refetch()} />
      {query.isSuccess && (rows.length ? <LdapSelection rows={rows} title={t('organizationDirectoryEmployees.employee')}
        selection={{ ids: selected, update: setSelected }} disabled={busy} /> : <p>{t('organizationLdapRegistration.noCandidates')}</p>)}
      {changed && <p role="alert">{t('ldapSync.batchExpired')}</p>}
    </>}
    <LdapError error={submit.error} />
    <div className="flex flex-wrap justify-end gap-2">
      {review && !applied && <Button variant="outline" disabled={busy} onClick={() => {
        setReview(undefined)
        submit.reset()
        setSelected(new Set())
        heading.current?.focus()
      }}>{t('ldapSync.reselect')}</Button>}
      <Button variant="outline" disabled={busy} onClick={onClose}>{t(applied ? 'dialog.close' : 'dialog.cancel')}</Button>
      {!applied && <Button disabled={busy || (review ? !review.id || !ready || expired || rejected : !query.isSuccess || query.isFetching || !eligible || changed)}
        onClick={() => { onBusy(true); submit.mutate(review?.id) }}>
        {t(busy ? 'dialog.processing' : review ? 'ldapSync.confirmBatch' : 'ldapSync.checkBatch', { count: review ? ready : selected.size })}
      </Button>}
    </div>
  </div>
}

export function LdapEmployees({ scope, source }: { scope: LdapScope; source: DirectorySource }) {
  const { t } = useTranslation()
  const [target, setTarget] = useState<LdapSyncEmployee>()
  const refresh = useRefreshLdap(scope)
  const heading = useRef<HTMLHeadingElement>(null)
  const list = useQuery({
    ...ldapRead,
    queryKey: [...ldapKey(scope), source.id, 'employees', source.version],
    queryFn: ({ signal }) => api.employees(scope.organizationId, source.id, signal),
  })
  const unlink = useMutation({
    ...localErrors,
    mutationFn: ({ membershipId, referenceVersion }: { membershipId: string; referenceVersion: string }) =>
      api.unlink(scope.organizationId, source.id, source.version, membershipId, referenceVersion),
    onSettled: async () => { await refresh(true) },
  })
  const rows: LdapRow[] = list.isSuccess ? list.data.flatMap((person) => person.membershipId ? [{
    id: person.membershipId, label: person.label || person.membershipId, category: person.status || 'UNKNOWN',
    categoryLabel: t(`ldapSync.person.${person.status}`, { defaultValue: t('organizationDirectoryEmployees.unknown') }),
    detail: <div className="flex flex-wrap items-center gap-2">
      <span className="rounded-md border border-border px-2 py-1 text-xs">{t(person.managed ? 'ldapSync.managed' : 'ldapSync.referenced')}</span>
      {person.managed === false && person.referenceVersion && <Button size="sm" variant="outline" disabled={unlink.isPending}
        aria-haspopup="dialog" onClick={() => setTarget(person)}>{t('ldapSync.action.UNLINK')}</Button>}
    </div>,
  }] : []) : []
  return <div className="flex min-w-0 flex-col gap-3 text-sm">
    <h4 ref={heading} tabIndex={-1} className="font-semibold">{t('organizationDirectoryEmployees.title')}</h4>
    {list.isPending && <p role="status">{t('organizations.loading')}</p>}
    <LdapError error={list.error} retry={() => void list.refetch()} />
    <LdapError error={unlink.error} />
    {unlink.isSuccess && <p role="status">{t('ldapSync.unlinked')}</p>}
    {list.isSuccess && (rows.length ? <LdapSelection rows={rows} title={t('organizationDirectoryEmployees.employee')} /> : <p>{t('organizationDirectoryEmployees.empty')}</p>)}
    <ConfirmDialog open={!!target} title={t('ldapSync.action.UNLINK')} variant="destructive"
      description={t('ldapSync.confirmUnlink', { name: target?.label, source: source.config?.name })}
      onOpenChange={(next) => { if (!next) setTarget(undefined) }}
      onCloseAutoFocus={(event) => { event.preventDefault(); heading.current?.focus() }}
      onConfirm={() => {
        if (target?.membershipId && target.referenceVersion) unlink.mutate({ membershipId: target.membershipId, referenceVersion: target.referenceVersion })
      }} />
  </div>
}
