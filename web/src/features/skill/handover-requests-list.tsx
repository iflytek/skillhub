import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from '@tanstack/react-router'
import { Check, X } from 'lucide-react'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { toast } from '@/shared/lib/toast'
import { useAcceptHandover, useCancelHandover, useReceivedHandoverRequests, useRejectHandover, useSentHandoverRequests } from '@/shared/hooks/use-handover-queries'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Pagination } from '@/shared/components/pagination'
import { EmptyState } from '@/shared/components/empty-state'
import { HandoverDecisionDialog } from '@/features/skill/handover-decision-dialog'
import type { HandoverRequestItem } from '@/api/handover'

const PAGE_SIZE = 10

type HandoverDirection = 'received' | 'sent'
type HandoverDecision = 'accept' | 'reject' | 'cancel'

/**
 * Requests the viewer must decide on, and requests they started (REQ-HO-02, REQ-HO-03).
 *
 * Accepting is the only action that changes responsibility, so every decision opens a confirmation
 * dialog first. The server still re-checks every condition under lock.
 */
export function HandoverRequestsList({ direction }: { direction: HandoverDirection }) {
  const { t, i18n } = useTranslation()
  const [page, setPage] = useState(0)
  const received = useReceivedHandoverRequests({ page, size: PAGE_SIZE }, direction === 'received')
  const sent = useSentHandoverRequests({ page, size: PAGE_SIZE }, direction === 'sent')
  const active = direction === 'received' ? received : sent
  const refetch = active.refetch
  const accept = useAcceptHandover()
  const reject = useRejectHandover()
  const cancel = useCancelHandover()

  const items = active.data?.items ?? []
  const total = active.data?.total ?? 0
  const totalPages = active.data ? Math.max(Math.ceil(total / (active.data.size || PAGE_SIZE)), 1) : 1
  const pending = accept.isPending || reject.isPending || cancel.isPending

  const [pendingAction, setPendingAction] = useState<HandoverDecision | null>(null)
  const [pendingItem, setPendingItem] = useState<HandoverRequestItem | null>(null)

  const openDecision = (action: HandoverDecision, item: HandoverRequestItem) => {
    setPendingAction(action)
    setPendingItem(item)
  }

  const closeDecision = () => {
    setPendingAction(null)
    setPendingItem(null)
  }

  const decide = async (action: HandoverDecision, item: HandoverRequestItem, rejectNote?: string) => {
    if (!item.id) return
    try {
      if (action === 'accept') await accept.mutateAsync(item.id)
      else if (action === 'reject') await reject.mutateAsync({ id: item.id, note: rejectNote })
      else await cancel.mutateAsync(item.id)
      toast.success(t(`handover.${action}SuccessTitle`), t(`handover.${action}SuccessDescription`, { skill: item.skillName ?? '' }))
      closeDecision()
    } catch (cause) {
      toast.error(t(`handover.${action}FailedTitle`), cause instanceof Error ? cause.message : '')
    }
  }

  if (active.isLoading) {
    return <div className="space-y-3">{Array.from({ length: 2 }).map((_, index) => <div key={index} className="h-20 animate-shimmer rounded-xl" />)}</div>
  }

  if (active.isError) {
    return (
      <div className="rounded-xl border border-border/60 bg-card p-6 text-center space-y-3">
        <p role="alert" className="text-sm text-destructive">{t('handover.requestsFailed')}</p>
        <Button size="sm" variant="outline" data-analytics-id="handover.request.retry" disabled={active.isFetching} onClick={() => void refetch()}>
          {t('handover.retry')}
        </Button>
      </div>
    )
  }

  if (items.length === 0) {
    return <EmptyState title={t(`handover.empty.${direction}Title`)} description={t(`handover.empty.${direction}Description`)} />
  }

  return (
    <div className="space-y-3">
      {items.map((item, index) => {
        const coordinate = item.namespaceSlug && item.skillSlug ? `@${item.namespaceSlug}/${item.skillSlug}` : ''
        return (
          <Card
            key={item.id}
            data-analytics-id={direction === 'received' ? 'handover.request.received' : 'handover.request.sent'}
            className="p-4 animate-fade-up"
            style={{ animationDelay: `${Math.min(index * 50, 200)}ms` }}
          >
            <div className="flex flex-wrap items-start justify-between gap-3">
              <div className="min-w-0 space-y-1">
                {/* Skill name and coordinate link straight to the detail page: the recipient reads
                    the full skill context before deciding, without hunting for it. */}
                {coordinate ? (
                  <Link
                    to="/space/$namespace/$slug"
                    params={{ namespace: item.namespaceSlug!, slug: item.skillSlug! }}
                    data-analytics-id="handover.request.open.skill"
                    className="block truncate text-sm font-medium text-foreground hover:underline"
                  >
                    {item.skillName ?? coordinate}
                  </Link>
                ) : (
                  <p className="truncate text-sm font-medium">{item.skillName ?? coordinate}</p>
                )}
                {coordinate && (
                  <Link
                    to="/space/$namespace/$slug"
                    params={{ namespace: item.namespaceSlug!, slug: item.skillSlug! }}
                    className="block truncate font-mono text-xs text-muted-foreground hover:underline"
                  >
                    {coordinate}
                  </Link>
                )}
                {/* Direction and status, split so the reader never infers who handed to whom. */}
                <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs">
                  <span className="text-muted-foreground">
                    {direction === 'received'
                      ? t('handover.fromLabel', { name: item.initiatedByName ?? item.initiatedBy ?? '—' })
                      : t('handover.toLabel', { name: item.toUserDisplayName ?? item.toUserId ?? '—' })}
                  </span>
                  <span className={`rounded-full px-2 py-0.5 font-medium ${statusClass(item.status)}`}>
                    {t(`handover.status.${item.status ?? 'PENDING'}`)}
                  </span>
                </div>
                {item.reason && <p className="text-xs text-muted-foreground">{item.reason}</p>}
                {/* Asset constraints grouped together so they scan as one block. */}
                {(item.globalCopyNamespace || item.skillStatus === 'ARCHIVED' || item.skillHidden || (item.expiresAt && item.status === 'PENDING')) && (
                  <div className="space-y-1 rounded-md bg-muted/50 px-2.5 py-1.5">
                    {item.skillStatus === 'ARCHIVED' && <p className="text-xs text-warning">{t('handover.archivedNote')}</p>}
                    {item.skillHidden && <p className="text-xs text-warning">{t('handover.hiddenNote')}</p>}
                    {item.globalCopyNamespace && item.globalCopySlug && (
                      <p className="text-xs text-muted-foreground">{t('handover.globalCopyNote', { coordinate: `@${item.globalCopyNamespace}/${item.globalCopySlug}` })}</p>
                    )}
                    {item.expiresAt && item.status === 'PENDING' && (
                      <p className="text-xs text-muted-foreground">{t('handover.expiresAt', { date: formatLocalDateTime(item.expiresAt, i18n.language) })}</p>
                    )}
                  </div>
                )}
              </div>
              <div className="flex shrink-0 flex-wrap gap-2">
                {item.canDecide && (
                  <>
                    <Button size="sm" data-analytics-id="handover.request.accept" disabled={pending} onClick={() => openDecision('accept', item)}>
                      <Check aria-hidden="true" className="mr-1 h-4 w-4" />{t('handover.accept')}
                    </Button>
                    <Button size="sm" variant="outline" data-analytics-id="handover.request.reject" disabled={pending} onClick={() => openDecision('reject', item)}>
                      <X aria-hidden="true" className="mr-1 h-4 w-4" />{t('handover.reject')}
                    </Button>
                  </>
                )}
                {item.canCancel && (
                  <Button size="sm" variant="ghost" data-analytics-id="handover.request.cancel" disabled={pending} onClick={() => openDecision('cancel', item)}>
                    {t('handover.cancel')}
                  </Button>
                )}
              </div>
            </div>
          </Card>
        )
      })}
      {totalPages > 1 && <Pagination analyticsId="handover.request.paginate" page={page} totalPages={totalPages} onPageChange={setPage} />}
      <HandoverDecisionDialog
        action={pendingAction}
        item={pendingItem}
        open={pendingAction !== null}
        onOpenChange={(open) => { if (!open) closeDecision() }}
        onConfirm={(action, rejectNote) => decide(action, pendingItem!, rejectNote)}
      />
    </div>
  )
}

function statusClass(status: string | undefined): string {
  switch (status) {
    case 'ACCEPTED':
      return 'bg-success/10 text-success'
    case 'REJECTED':
      return 'bg-destructive/10 text-destructive'
    case 'CANCELLED':
    case 'EXPIRED':
    case 'INVALIDATED':
      return 'bg-muted text-muted-foreground'
    default:
      return 'bg-primary/10 text-primary'
  }
}
