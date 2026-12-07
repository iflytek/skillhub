import { useMutation, useQuery } from '@tanstack/react-query'
import { useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { EnrollmentBackfillItem, EnrollmentBackfillPreview } from '@/api/client'
import { Pagination } from '@/shared/components/pagination'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { cn } from '@/shared/lib/utils'
import { Button } from '@/shared/ui/button'
import { DialogFooter } from '@/shared/ui/dialog'
import { EnrollmentChoice, EnrollmentDialog, EnrollmentError, EnrollmentLoading, EnrollmentStatus, ENROLLMENT_META, ENROLLMENT_PAGE_SIZE, usePreviewExpired } from './enrollment-ui'
import type { EnrollmentScope, ManagedEnrollmentPolicy } from './namespace-enrollment'

const MAX_REAPPROVAL_USERS = 100
const SELECTED_PREVIEW_FETCH_SIZE = 100
type PreviewMode = 'ALL' | 'REPLACEMENT'

export function BackfillDialog({ scope, policy, mode, canIssue, onClose, returnFocus, onConfirmed }: {
  scope: EnrollmentScope
  policy: ManagedEnrollmentPolicy
  mode: PreviewMode
  canIssue: boolean
  onClose: () => void
  returnFocus: () => void
  onConfirmed: (runId: string) => void
}) {
  const { t, i18n } = useTranslation()
  const resultsHeading = useRef<HTMLHeadingElement>(null)
  const details = useRef<HTMLDivElement>(null)
  const detailsHeadingId = useId()
  const [version] = useState(policy.version)
  const [snapshot, setSnapshot] = useState<EnrollmentBackfillPreview | null>(null)
  const [page, setPage] = useState(0)
  const [selected, setSelected] = useState(() => new Map<string, string>())
  const [reviewed, setReviewed] = useState(false)
  const selection = snapshot?.selection
  const reapproving = selection === 'SELECTED'
  const replacing = mode === 'REPLACEMENT' && !reapproving
  const selectedIds = Array.from(selected.keys())
  const snapshotId = snapshot?.id
  const snapshotExpired = usePreviewExpired(snapshot?.expiresAt)
  const obsolete = version !== policy.version || !canIssue
  const query = useQuery({
    queryKey: [...scope.queryKey, 'preview', policy.id, snapshotId, page],
    queryFn: ({ signal }) => snapshotId ? scope.api.preview(policy.id, snapshotId, page, ENROLLMENT_PAGE_SIZE, signal) : null,
    placeholderData: (previous, previousQuery) => {
      const previousKey = previousQuery?.queryKey
      return previousKey?.[previousKey.length - 2] === snapshotId ? previous : undefined
    },
    enabled: !!snapshotId && !reapproving && !obsolete,
    retry: false,
    meta: ENROLLMENT_META,
  })
  const selectedReview = useQuery({
    queryKey: [...scope.queryKey, 'selected-preview', policy.id, snapshotId],
    queryFn: async ({ signal }) => {
      if (!snapshotId) return null
      const first = await scope.api.preview(policy.id, snapshotId, 0, SELECTED_PREVIEW_FETCH_SIZE, signal)
      const items = [...(first.items ?? [])]
      for (let page = 1; page * SELECTED_PREVIEW_FETCH_SIZE < (first.total ?? 0); page++) {
        const next = await scope.api.preview(policy.id, snapshotId, page, SELECTED_PREVIEW_FETCH_SIZE, signal)
        items.push(...(next.items ?? []))
      }
      const shownUserIds = new Set<string>()
      const reapprovedUserIds = new Set<string>()
      const grantableUserIds = new Set<string>()
      for (const { userId, status } of items) {
        if (!userId) continue
        shownUserIds.add(userId)
        if (status === 'REAPPROVAL_REQUIRED') reapprovedUserIds.add(userId)
        if (status === 'REAPPROVAL_REQUIRED' || status === 'PENDING') grantableUserIds.add(userId)
      }
      return { ...first, items, shownUserIds, reapprovedUserIds, grantableUserIds }
    },
    enabled: !!snapshotId && reapproving && !obsolete && !snapshotExpired,
    staleTime: Infinity,
    retry: false,
    meta: ENROLLMENT_META,
  })
  const preview = useMutation({
    mutationFn: (selection: PreviewMode | 'SELECTED') => scope.api.createPreview(policy.id, selection === 'REPLACEMENT'
      ? { version, selection }
      : { version, selection, userIds: selection === 'SELECTED' ? selectedIds : [] }),
    onSuccess: (data) => {
      setSnapshot(data)
      setPage(0)
      setReviewed(false)
      if (data.selection !== 'SELECTED') setSelected(new Map())
      requestAnimationFrame(() => resultsHeading.current?.focus())
    },
    meta: ENROLLMENT_META,
  })
  const confirm = useMutation({
    mutationFn: ({ previewId, reapprovedUserIds }: { previewId: string; reapprovedUserIds: string[] }) =>
      scope.api.confirm(policy.id, previewId, { confirmed: true, reapprovedUserIds }),
    onSuccess: async (run) => {
      await scope.refresh(true)
      if (run.id) onConfirmed(run.id)
    },
    meta: ENROLLMENT_META,
  })
  const busy = preview.isPending || confirm.isPending
  const error = preview.error || confirm.error
  const pendingSelection = !!snapshot && !reapproving && selected.size > 0
  const currentQuery = reapproving ? selectedReview : query
  const selectionReview = reapproving ? selectedReview.data : undefined
  const selectedPage = selectionReview && {
    ...selectionReview,
    items: selectionReview.items.slice(page * ENROLLMENT_PAGE_SIZE, (page + 1) * ENROLLMENT_PAGE_SIZE),
  }
  const pageData = reapproving ? selectedPage : query.isSuccess && !query.isPlaceholderData ? query.data : undefined
  const total = currentQuery.data?.total ?? snapshot?.total ?? 0
  const canReview = !!pageData && total > 0 && !pendingSelection && !currentQuery.error
    && (!reapproving || !!selectionReview?.grantableUserIds.size)
  const skippedAccounts = selectionReview ? Array.from(selected).filter(([id]) => !selectionReview.grantableUserIds.has(id)) : []
  const canConfirm = !!snapshotId && canReview && reviewed && !obsolete && !snapshotExpired

  function toggle(item: EnrollmentBackfillItem, checked: boolean) {
    const id = item.userId
    if (!id) return
    setReviewed(false)
    setSelected((previous) => {
      const next = new Map(previous)
      if (checked) next.set(id, item.username || id)
      else next.delete(id)
      return next
    })
  }
  function startPreview(mode: PreviewMode | 'SELECTED') {
    confirm.reset()
    preview.mutate(mode)
  }

  function changePage(nextPage: number) {
    if (nextPage === page) return
    setPage(nextPage)
    if (details.current) {
      details.current.scrollTop = 0
      details.current.focus({ preventScroll: true })
    }
  }

  const policyScope = replacing ? (
    <dl className="grid gap-x-4 gap-y-1 rounded-lg border px-3 py-2 text-sm sm:grid-cols-[minmax(7rem,auto)_minmax(0,1fr)]">
      <dt className="font-medium">{t('namespaceEnrollment.replacement.predecessor')}</dt>
      <dd>{t('namespaceEnrollment.ruleRevision', {
        id: snapshot?.predecessorPolicyId ?? policy.predecessorPolicyId,
        version: snapshot?.predecessorPolicyVersion ?? policy.predecessorPolicyVersion,
      })}</dd>
      <dt className="font-medium">{t('namespaceEnrollment.replacement.successor')}</dt>
      <dd>{t('namespaceEnrollment.ruleRevision', { id: policy.id, version: snapshot?.version ?? version })}</dd>
      <dt className="font-medium">{t('namespaceEnrollment.role')}</dt>
      <dd>{t('members.roleMember')}</dd>
    </dl>
  ) : (
    <dl className="grid gap-x-4 gap-y-1 rounded-lg border px-3 py-2 text-sm sm:grid-cols-[minmax(7rem,auto)_minmax(0,1fr)]">
      <dt className="font-medium">{t('namespaceEnrollment.audience.label')}</dt>
      <dd>{t('namespaceEnrollment.audience.' + policy.audience, { defaultValue: t('namespaceEnrollment.unknown') })}</dd>
      <dt className="font-medium">{t('namespaceEnrollment.targets')}</dt>
      <dd className="min-w-0 break-words">{(policy.targets ?? []).map((target) => target.displayName || target.slug || target.id).join(', ')}</dd>
      <dt className="font-medium">{t('namespaceEnrollment.role')}</dt>
      <dd>{t('members.roleMember')}</dd>
      {policy.audience === 'EXTERNAL_SOURCES' ? (
        <>
          <dt className="font-medium">{t('namespaceEnrollment.sources')}</dt>
          <dd className="min-w-0 break-words">{(policy.sources ?? []).map((source) => source.label || source.id).join(', ')}</dd>
        </>
      ) : null}
    </dl>
  )

  return (
    <EnrollmentDialog title={t(replacing ? 'namespaceEnrollment.replacement.backfillTitle' : 'namespaceEnrollment.backfill.title')}
      description={t(replacing ? 'namespaceEnrollment.replacement.backfillHelp' : 'namespaceEnrollment.backfill.help')}
      busy={busy} onClose={onClose} returnFocus={returnFocus} contentClassName="flex flex-col gap-3">
      {snapshot ? (
        <section className="grid min-h-0 min-w-0 grid-rows-[auto_minmax(3rem,1fr)_auto] gap-2" data-testid="enrollment-preview-results">
          <div className="flex min-w-0 flex-col gap-2">
            <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1">
              <h3 ref={resultsHeading} tabIndex={-1} className="font-semibold">
                {t(reapproving ? 'namespaceEnrollment.backfill.selectedTitle' : replacing
                  ? 'namespaceEnrollment.replacement.previewTitle' : 'namespaceEnrollment.backfill.previewTitle')}
              </h3>
              {snapshot.expiresAt ? <p className="text-xs text-muted-foreground">{t('namespaceEnrollment.expires', { time: formatLocalDateTime(snapshot.expiresAt, i18n.language) })}</p> : null}
            </div>
            {!obsolete && !currentQuery.error ? (
              <BackfillSummary total={total} statusCounts={currentQuery.data?.statusCounts ?? snapshot.statusCounts} pageData={pageData ?? undefined}
                page={page} reapproving={reapproving} />
            ) : null}
          </div>
          <div key={snapshotId} ref={details} role="region" aria-labelledby={detailsHeadingId} tabIndex={0}
            aria-busy={currentQuery.isFetching}
            className="min-w-0 overflow-y-auto overscroll-contain px-1 pr-2 focus-visible:outline focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring">
            <h4 id={detailsHeadingId} className="mb-2 text-sm font-semibold">{t('namespaceEnrollment.backfill.previewDetails')}</h4>
            {replacing ? <div className="mb-2">{policyScope}</div> : (
              <details className="mb-2 text-sm">
                <summary className="cursor-pointer rounded-sm py-1 text-muted-foreground focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring">
                  {t('namespaceEnrollment.backfill.scopeSummary')}
                </summary>
                {policyScope}
              </details>
            )}
            {mode === 'REPLACEMENT' && reapproving ? (
              <p className="mb-2 text-sm text-muted-foreground">{t('namespaceEnrollment.replacement.selectedScopeHelp')}</p>
            ) : null}
            {selected.size > 0 ? (
              <div className="mb-2 rounded-lg border px-3 py-2 text-sm">
                <details>
                  <summary className="cursor-pointer rounded-sm font-medium focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring">
                    {t('namespaceEnrollment.backfill.selectedCount', { count: selected.size })}
                  </summary>
                  <ul className="mt-1 flex flex-wrap gap-x-4 gap-y-1 break-all text-muted-foreground">
                    {Array.from(selected, ([id, name]) => <li key={id}>{id === name ? id : t('namespaceEnrollment.accountIdentity', { name, id })}</li>)}
                  </ul>
                </details>
                {pendingSelection ? <p className="mt-1 text-muted-foreground">{t('namespaceEnrollment.backfill.separatePreview')}</p> : null}
                {pendingSelection && selected.size >= MAX_REAPPROVAL_USERS ? <p role="status" className="mt-1">{t('namespaceEnrollment.backfill.selectionLimit', { count: MAX_REAPPROVAL_USERS })}</p> : null}
              </div>
            ) : null}
            {skippedAccounts.length > 0 ? (
              <details className="mb-2 rounded-lg border px-3 py-2 text-sm" data-testid="enrollment-reapproval-skipped">
                <summary className="cursor-pointer rounded-sm font-medium focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring">
                  {t('namespaceEnrollment.backfill.skippedAccounts', { count: skippedAccounts.length })}
                </summary>
                <ul className="mt-1 space-y-1 break-all text-muted-foreground">
                  {skippedAccounts.map(([id, name]) => (
                    <li key={id}>
                      {id === name ? id : t('namespaceEnrollment.accountIdentity', { name, id })}
                      {' · '}{t(selectionReview?.shownUserIds.has(id) ? 'namespaceEnrollment.backfill.noEligibleGrants' : 'namespaceEnrollment.backfill.accountMissing')}
                    </li>
                  ))}
                </ul>
              </details>
            ) : null}
            {(currentQuery.isPending || (!reapproving && query.isPlaceholderData)) && !obsolete && (!reapproving || !snapshotExpired) ? <EnrollmentLoading /> : null}
            {currentQuery.error ? <EnrollmentError error={currentQuery.error} onRetry={() => void currentQuery.refetch()} /> : null}
            {pageData && !obsolete ? (
              <BackfillPreviewItems items={pageData.items ?? []} policy={policy} replacing={replacing} renderAction={(item) => {
                const id = item.userId
                if (reapproving || !id) return null
                return (
                  <EnrollmentChoice data-testid={'enrollment-select-reapproval-' + id + '-' + item.namespaceId}
                    checked={selected.has(id)} disabled={busy || snapshotExpired || (!selected.has(id) && selected.size >= MAX_REAPPROVAL_USERS)}
                    onChange={(event) => toggle(item, event.target.checked)}>
                    {t('namespaceEnrollment.backfill.selectUser', { user: item.username || id })}
                  </EnrollmentChoice>
                )
              }} />
            ) : null}
          </div>
          {!obsolete && total > ENROLLMENT_PAGE_SIZE && (!reapproving || selectedPage) ? (
            <Pagination page={page} totalPages={Math.ceil(total / ENROLLMENT_PAGE_SIZE)}
              onPageChange={changePage} disabled={busy} compact mobileCompact />
          ) : null}
        </section>
      ) : (
        <div className="flex min-w-0 flex-col gap-3">
          {policyScope}
          <p className="text-sm text-muted-foreground">{t(policy.audience === 'ALL_ACCOUNTS' ? 'namespaceEnrollment.allAccountsHelp' : 'namespaceEnrollment.backfill.previewHelp')}</p>
        </div>
      )}
      <div className="sticky bottom-0 flex shrink-0 flex-col gap-2 border-t bg-card pt-2">
        {snapshot && total > 0 && !pendingSelection ? (
          <EnrollmentChoice data-testid="enrollment-backfill-ack" checked={reviewed} disabled={busy || !canReview || obsolete || snapshotExpired}
            onChange={(event) => setReviewed(event.target.checked)}>
            {t(reapproving ? 'namespaceEnrollment.backfill.reapproveAck' : replacing
              ? 'namespaceEnrollment.replacement.confirmAck' : 'namespaceEnrollment.backfill.confirmAck')}
          </EnrollmentChoice>
        ) : null}
        {obsolete || snapshotExpired ? <p role="alert" className="text-sm text-destructive">{t(obsolete ? 'namespaceEnrollment.changed' : 'namespaceEnrollment.expired')}</p> : null}
        {error ? <EnrollmentError error={error} /> : null}
        <DialogFooter className="grid grid-cols-2 items-stretch sm:flex sm:flex-wrap sm:items-center sm:justify-end">
          <Button type="button" variant="outline" disabled={busy} onClick={onClose}>{t('dialog.cancel')}</Button>
          {snapshot ? (
            <Button type="button" variant="outline" disabled={busy || obsolete} onClick={() => startPreview(mode)}>
              {t('namespaceEnrollment.actions.newPreview')}
            </Button>
          ) : (
            <Button type="button" data-testid={replacing ? 'enrollment-replacement-preview' : 'enrollment-backfill-preview'}
              disabled={busy || obsolete} onClick={() => startPreview(mode)}>
              {busy ? t('dialog.processing') : t('namespaceEnrollment.actions.createPreview')}
            </Button>
          )}
          {pendingSelection && !snapshotExpired ? (
            <Button type="button" className="col-span-2" data-testid="enrollment-preview-selected" disabled={busy || obsolete} onClick={() => startPreview('SELECTED')}>
              {busy ? t('dialog.processing') : t('namespaceEnrollment.actions.previewSelected')}
            </Button>
          ) : snapshotId ? (
            <Button type="button" className="col-span-2" data-testid="enrollment-backfill-confirm" disabled={busy || !canConfirm}
              onClick={() => {
                if (canConfirm && (!snapshot.expiresAt || Date.parse(snapshot.expiresAt) > Date.now())) {
                  confirm.mutate({ previewId: snapshotId, reapprovedUserIds: selectedIds.filter((id) => selectionReview?.reapprovedUserIds.has(id)) })
                }
              }}>
              {busy ? t('dialog.processing') : t(reapproving ? 'namespaceEnrollment.actions.confirmReapproval' : replacing
                ? 'namespaceEnrollment.replacement.confirmAction' : 'namespaceEnrollment.actions.confirmBackfill')}
            </Button>
          ) : null}
        </DialogFooter>
      </div>
    </EnrollmentDialog>
  )
}

function BackfillSummary({ total, statusCounts, pageData, page, reapproving }: {
  total: number
  statusCounts?: EnrollmentBackfillPreview['statusCounts']
  pageData?: EnrollmentBackfillPreview
  page: number
  reapproving: boolean
}) {
  const { t, i18n } = useTranslation()
  const shownItems = pageData?.items ?? []
  const pageOnly = !statusCounts && (page !== 0 || shownItems.length !== total)
  const counts = statusCounts ?? countPreviewItems(shownItems)
  const reapproval = counts.REAPPROVAL_REQUIRED ?? 0
  const metrics = [
    { label: t('namespaceEnrollment.backfill.summaryGrants'), value: (counts.PENDING ?? 0) + (reapproving ? reapproval : 0) },
    { label: t('namespaceEnrollment.backfill.summaryExisting'), value: counts.EXISTING_ACCESS ?? 0 },
    { label: t('namespaceEnrollment.backfill.summarySkipped'), value: counts.SKIPPED ?? 0 },
  ]
  if (!reapproving && reapproval > 0) {
    metrics.push({ label: t('namespaceEnrollment.backfill.summaryReapproval'), value: reapproval })
  }
  const format = new Intl.NumberFormat(i18n.language)
  return (
    <div>
      <p role="status" className="text-xs text-muted-foreground">{t('namespaceEnrollment.backfill.itemCount', { count: total })}</p>
      {statusCounts || pageData ? (
        <>
          {pageOnly ? <p className="mt-1 text-xs font-medium">{t('namespaceEnrollment.backfill.pageSummary')}</p> : null}
          <dl className={cn('mt-1 grid gap-x-3 gap-y-2 rounded-lg bg-muted/50 px-3 py-2', metrics.length === 4 ? 'grid-cols-2 sm:grid-cols-4' : 'grid-cols-3')}>
            {metrics.map(({ label, value }) => (
              <div key={label} className="flex min-w-0 flex-col-reverse break-words">
                <dt className="text-xs leading-tight text-muted-foreground">{label}</dt>
                <dd className="text-lg font-semibold leading-tight tabular-nums">{format.format(value)}</dd>
              </div>
            ))}
          </dl>
        </>
      ) : null}
    </div>
  )
}

function countPreviewItems(items: EnrollmentBackfillItem[]) {
  const counts: Partial<Record<NonNullable<EnrollmentBackfillItem['status']>, number>> = {}
  for (const { status } of items) {
    if (status) counts[status] = (counts[status] ?? 0) + 1
  }
  return counts
}

function BackfillPreviewItems({ items, policy, replacing, renderAction }: {
  items: EnrollmentBackfillItem[]
  policy: ManagedEnrollmentPolicy
  replacing: boolean
  renderAction: (item: EnrollmentBackfillItem) => React.ReactNode
}) {
  const { t } = useTranslation()
  const groups = new Map<EnrollmentBackfillItem['userId'], EnrollmentBackfillItem[]>()
  for (const item of items) {
    const group = groups.get(item.userId)
    if (group) group.push(item)
    else groups.set(item.userId, [item])
  }
  if (groups.size === 0) {
    return <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.backfill.noItems')}</p>
  }
  return (
    <ul className="flex flex-col gap-2 pb-1">
      {Array.from(groups, ([userId, teams]) => {
        const username = teams[0]?.username
        const reapproval = teams.find((item) => item.status === 'REAPPROVAL_REQUIRED')
        return (
          <li key={userId} className="min-w-0 divide-y rounded-lg border text-sm">
            <div className="flex flex-wrap items-start justify-between gap-x-4 bg-muted/50 px-3 py-2">
              <div className="min-w-0 flex-1 basis-32 break-words">
                <p className="font-semibold">{username || userId}</p>
                {username && userId && username !== userId ? <p className="text-xs text-muted-foreground">{userId}</p> : null}
              </div>
              {reapproval ? renderAction(reapproval) : null}
            </div>
            <ul className="divide-y">
              {teams.map((item) => {
                const target = policy.targets?.find((target) => target.id === item.namespaceId)
                const reason = item.reason
                  ? t('namespaceEnrollment.reason.' + item.reason, { defaultValue: t('namespaceEnrollment.reason.unknown') })
                  : replacing && item.status === 'PENDING' ? t('namespaceEnrollment.replacement.eligible') : undefined
                return (
                  <li key={item.namespaceId} className="grid gap-x-4 gap-y-1 px-3 py-2 sm:grid-cols-2">
                    <p className="min-w-0 break-words">{target?.displayName || target?.slug || t('namespaceEnrollment.targetId', { id: item.namespaceId })}</p>
                    <div className="min-w-0 break-words">
                      <EnrollmentStatus status={item.status} />
                      {reason ? <p className="mt-1 text-xs text-muted-foreground">{reason}</p> : null}
                    </div>
                  </li>
                )
              })}
            </ul>
          </li>
        )
      })}
    </ul>
  )
}

export function BackfillItems({ items, policy, renderAction }: {
  items: EnrollmentBackfillItem[]
  policy: ManagedEnrollmentPolicy
  renderAction?: (item: EnrollmentBackfillItem) => React.ReactNode
}) {
  const { t } = useTranslation()
  return items.length === 0 ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.backfill.noItems')}</p> : (
    <ul className="divide-y rounded-lg border">
      {items.map((item) => {
        const target = policy.targets?.find((target) => target.id === item.namespaceId)
        return (
          <li key={item.userId + ':' + item.namespaceId} className="grid gap-1 px-3 py-2.5 text-sm sm:grid-cols-[minmax(0,1fr)_minmax(0,1fr)] sm:gap-x-4">
            <div className="min-w-0 break-words">
              <p className="font-medium">{item.username || item.userId}</p>
              {item.username && item.userId && item.username !== item.userId ? <p className="text-xs text-muted-foreground">{item.userId}</p> : null}
              <p>{target?.displayName || target?.slug || t('namespaceEnrollment.targetId', { id: item.namespaceId })}</p>
            </div>
            <div className="min-w-0">
              <EnrollmentStatus status={item.status} />
              {item.reason ? <p className="mt-1 break-words text-xs text-muted-foreground">
                {t('namespaceEnrollment.reason.' + item.reason, { defaultValue: t('namespaceEnrollment.reason.unknown') })}
              </p> : null}
              {renderAction?.(item)}
            </div>
          </li>
        )
      })}
    </ul>
  )
}
