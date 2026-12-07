import { useMutation, useQuery } from '@tanstack/react-query'
import { useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { EnrollmentBackfillItem, EnrollmentBackfillPreview } from '@/api/client'
import { Pagination } from '@/shared/components/pagination'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'
import { DialogFooter } from '@/shared/ui/dialog'
import { EnrollmentChoice, EnrollmentDialog, EnrollmentError, EnrollmentLoading, EnrollmentStatus, ENROLLMENT_META, ENROLLMENT_PAGE_SIZE, usePreviewExpired } from './enrollment-ui'
import type { EnrollmentScope, ManagedEnrollmentPolicy } from './namespace-enrollment'

const MAX_REAPPROVAL_USERS = 100

export function BackfillDialog({ scope, policy, canIssue, onClose, returnFocus, onConfirmed }: {
  scope: EnrollmentScope
  policy: ManagedEnrollmentPolicy
  canIssue: boolean
  onClose: () => void
  returnFocus: () => void
  onConfirmed: (runId: string) => void
}) {
  const { t, i18n } = useTranslation()
  const resultsHeading = useRef<HTMLHeadingElement>(null)
  const [version] = useState(policy.version)
  const [snapshot, setSnapshot] = useState<EnrollmentBackfillPreview | null>(null)
  const [page, setPage] = useState(0)
  const [selected, setSelected] = useState(() => new Map<string, string>())
  const [reviewed, setReviewed] = useState(false)
  const selection = snapshot?.selection
  const selectedIds = Array.from(selected.keys())
  const snapshotId = snapshot?.id
  const snapshotExpired = usePreviewExpired(snapshot?.expiresAt)
  const obsolete = version !== policy.version || !canIssue
  const query = useQuery({
    queryKey: [...scope.queryKey, 'preview', policy.id, snapshotId, page],
    queryFn: ({ signal }) => snapshotId ? scope.api.preview(policy.id, snapshotId, page, ENROLLMENT_PAGE_SIZE, signal) : null,
    enabled: !!snapshotId && !obsolete,
    retry: false,
    meta: ENROLLMENT_META,
  })
  const preview = useMutation({
    mutationFn: (selection: 'ALL' | 'SELECTED') => scope.api.createPreview(policy.id, {
      version, selection, userIds: selection === 'SELECTED' ? selectedIds : [],
    }),
    onSuccess: (data) => {
      setSnapshot(data)
      setPage(0)
      setReviewed(false)
      if (data.selection === 'ALL') setSelected(new Map())
      requestAnimationFrame(() => resultsHeading.current?.focus())
    },
    meta: ENROLLMENT_META,
  })
  const confirm = useMutation({
    mutationFn: (previewId: string) => scope.api.confirm(policy.id, previewId, {
      confirmed: true,
      reapprovedUserIds: selection === 'SELECTED' ? selectedIds : [],
    }),
    onSuccess: async (run) => {
      await scope.refresh(true)
      if (run.id) onConfirmed(run.id)
    },
    meta: ENROLLMENT_META,
  })
  const busy = preview.isPending || confirm.isPending
  const error = preview.error || confirm.error
  const pendingSelection = selection === 'ALL' && selectedIds.length > 0
  const canConfirm = !!snapshotId && query.isSuccess && (query.data?.total ?? 0) > 0 && reviewed && !pendingSelection && !obsolete && !snapshotExpired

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
  function startPreview(mode: 'ALL' | 'SELECTED') {
    confirm.reset()
    preview.mutate(mode)
  }

  return (
    <EnrollmentDialog title={t('namespaceEnrollment.backfill.title')} description={t('namespaceEnrollment.backfill.help')}
      busy={busy} onClose={onClose} returnFocus={returnFocus}>
      <div className="flex min-w-0 flex-col gap-4">
        <dl className="grid gap-x-4 gap-y-1 rounded-lg border px-4 py-3 text-sm sm:grid-cols-[minmax(7rem,auto)_minmax(0,1fr)]">
          <dt className="font-medium">{t('namespaceEnrollment.audience.label')}</dt>
          <dd>{t('namespaceEnrollment.audience.' + policy.audience, { defaultValue: t('namespaceEnrollment.unknown') })}</dd>
          <dt className="font-medium">{t('namespaceEnrollment.targets')}</dt>
          <dd className="min-w-0 break-words">{(policy.targets ?? []).map((target) => target.displayName || target.slug || target.id).join(', ')}</dd>
          <dt className="font-medium">{t('namespaceEnrollment.role')}</dt><dd>{t('members.roleMember')}</dd>
          {policy.audience === 'EXTERNAL_SOURCES' ? (
            <><dt className="font-medium">{t('namespaceEnrollment.sources')}</dt>
              <dd className="min-w-0 break-words">{(policy.sources ?? []).map((source) => source.label || source.id).join(', ')}</dd></>
          ) : null}
        </dl>
        {snapshot ? (
          <section aria-busy={query.isFetching} className="flex min-w-0 flex-col gap-3" data-testid="enrollment-preview-results">
            <div>
              <h3 ref={resultsHeading} tabIndex={-1} className="font-semibold">
                {t(selection === 'SELECTED' ? 'namespaceEnrollment.backfill.selectedTitle' : 'namespaceEnrollment.backfill.previewTitle')}
              </h3>
              {snapshot.expiresAt ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.expires', { time: formatLocalDateTime(snapshot.expiresAt, i18n.language) })}</p> : null}
            </div>
            {query.isPending && !obsolete ? <EnrollmentLoading /> : null}
            {query.error ? <EnrollmentError error={query.error} onRetry={() => void query.refetch()} /> : null}
            {query.data && !query.error && !obsolete ? (
              <>
                <p role="status" className="text-sm text-muted-foreground">{t('namespaceEnrollment.backfill.itemCount', { count: query.data.total ?? 0 })}</p>
                <BackfillItems items={query.data.items ?? []} policy={policy} renderAction={(item) =>
                  selection === 'ALL' && item.status === 'REAPPROVAL_REQUIRED' && item.userId ? (
                    <EnrollmentChoice data-testid={'enrollment-select-reapproval-' + item.userId + '-' + item.namespaceId}
                      checked={selected.has(item.userId)} disabled={busy || obsolete || snapshotExpired
                        || (!selected.has(item.userId) && selected.size >= MAX_REAPPROVAL_USERS)}
                      onChange={(event) => toggle(item, event.target.checked)}>
                      {t('namespaceEnrollment.backfill.selectUser', { user: item.username || item.userId })}
                    </EnrollmentChoice>
                  ) : null} />
                <Pagination page={page} totalPages={Math.ceil((query.data.total ?? 0) / ENROLLMENT_PAGE_SIZE)}
                  onPageChange={setPage} disabled={busy || obsolete} mobileCompact />
              </>
            ) : null}
            {selectedIds.length > 0 ? (
              <div className="rounded-lg border px-3 py-2 text-sm">
                <p className="font-medium">{t('namespaceEnrollment.backfill.selectedCount', { count: selectedIds.length })}</p>
                <ul className="mt-1 flex flex-wrap gap-x-4 gap-y-1 break-all text-muted-foreground">
                  {Array.from(selected, ([id, name]) => <li key={id}>{id === name ? id : t('namespaceEnrollment.accountIdentity', { name, id })}</li>)}
                </ul>
                {pendingSelection ? <p className="mt-1 text-muted-foreground">{t('namespaceEnrollment.backfill.separatePreview')}</p> : null}
                {pendingSelection && selected.size >= MAX_REAPPROVAL_USERS ? <p role="status" className="mt-1">{t('namespaceEnrollment.backfill.selectionLimit', { count: MAX_REAPPROVAL_USERS })}</p> : null}
              </div>
            ) : null}
            {query.isSuccess && (query.data?.total ?? 0) > 0 && !pendingSelection ? (
              <EnrollmentChoice data-testid="enrollment-backfill-ack" checked={reviewed} disabled={busy || obsolete || snapshotExpired}
                onChange={(event) => setReviewed(event.target.checked)}>
                {t(selection === 'SELECTED' ? 'namespaceEnrollment.backfill.reapproveAck' : 'namespaceEnrollment.backfill.confirmAck')}
              </EnrollmentChoice>
            ) : null}
          </section>
        ) : (
          <p className="text-sm text-muted-foreground">{t(policy.audience === 'ALL_ACCOUNTS' ? 'namespaceEnrollment.allAccountsHelp' : 'namespaceEnrollment.backfill.previewHelp')}</p>
        )}
        {obsolete || snapshotExpired ? <p role="alert" className="text-sm text-destructive">{t(obsolete ? 'namespaceEnrollment.changed' : 'namespaceEnrollment.expired')}</p> : null}
        {error ? <EnrollmentError error={error} /> : null}
        <DialogFooter className="items-stretch sm:flex-wrap sm:items-center sm:justify-end">
          <Button type="button" variant="outline" disabled={busy} onClick={onClose}>{t('dialog.cancel')}</Button>
          {snapshot ? (
            <Button type="button" variant="outline" disabled={busy || obsolete} onClick={() => startPreview('ALL')}>
              {t('namespaceEnrollment.actions.newPreview')}
            </Button>
          ) : (
            <Button type="button" data-testid="enrollment-backfill-preview" disabled={busy || obsolete} onClick={() => startPreview('ALL')}>
              {busy ? t('dialog.processing') : t('namespaceEnrollment.actions.createPreview')}
            </Button>
          )}
          {pendingSelection && !snapshotExpired ? (
            <Button type="button" data-testid="enrollment-preview-selected" disabled={busy || obsolete} onClick={() => startPreview('SELECTED')}>
              {busy ? t('dialog.processing') : t('namespaceEnrollment.actions.previewSelected')}
            </Button>
          ) : snapshotId ? (
            <Button type="button" data-testid="enrollment-backfill-confirm" disabled={busy || !canConfirm}
              onClick={() => { if (canConfirm && (!snapshot.expiresAt || Date.parse(snapshot.expiresAt) > Date.now())) confirm.mutate(snapshotId) }}>
              {busy ? t('dialog.processing') : t(selection === 'SELECTED' ? 'namespaceEnrollment.actions.confirmReapproval' : 'namespaceEnrollment.actions.confirmBackfill')}
            </Button>
          ) : null}
        </DialogFooter>
      </div>
    </EnrollmentDialog>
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
