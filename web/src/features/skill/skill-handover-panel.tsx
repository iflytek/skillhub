import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from '@tanstack/react-router'
import { UserRound } from 'lucide-react'
import {
  useAcceptHandover,
  useCancelHandover,
  useHandoverCapabilities,
  useRejectHandover,
  useSkillHandoverRequest,
} from '@/shared/hooks/use-handover-queries'
import { SkillHandoverDialog } from '@/features/skill/skill-handover-dialog'
import { HandoverDecisionDialog } from '@/features/skill/handover-decision-dialog'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'

/**
 * Handover state and actions on the Skill detail page (REQ-HO-01 to REQ-HO-03).
 *
 * Everything shown here is decided by the server: which kinds the viewer may start, whether a
 * pending request exists, and whether the viewer may decide or cancel it. The Skill's visibility,
 * archived or hidden state and linked global copy are already shown on this page, which is where
 * the recipient reads them before accepting.
 */
export function SkillHandoverPanel({
  skillId,
  skillName,
  enabled,
  onCloseAutoFocus,
}: {
  skillId: number | undefined
  skillName: string
  enabled: boolean
  onCloseAutoFocus?: (event: Event) => void
}) {
  const { t, i18n } = useTranslation()
  const [dialogOpen, setDialogOpen] = useState(false)
  const [pendingAction, setPendingAction] = useState<'accept' | 'reject' | 'cancel' | null>(null)
  const capabilities = useHandoverCapabilities(skillId, enabled)
  const pending = useSkillHandoverRequest(skillId, enabled)
  const accept = useAcceptHandover()
  const reject = useRejectHandover()
  const cancel = useCancelHandover()

  if (!enabled || skillId == null) {
    return null
  }
  const kinds = capabilities.data?.kinds ?? []
  const request = pending.data ?? null
  // Nothing to show until the server has answered, so the card never flashes an empty state.
  if (!capabilities.isSuccess && !request) {
    return null
  }
  if (kinds.length === 0 && !request) {
    return null
  }
  const busy = accept.isPending || reject.isPending || cancel.isPending
  const openDecision = (action: 'accept' | 'reject' | 'cancel') => {
    if (!request?.id) return
    setPendingAction(action)
  }
  const decide = async (action: 'accept' | 'reject' | 'cancel', rejectNote?: string) => {
    if (!request?.id) return
    try {
      if (action === 'accept') await accept.mutateAsync(request.id)
      else if (action === 'reject') await reject.mutateAsync({ id: request.id, note: rejectNote })
      else await cancel.mutateAsync(request.id)
      toast.success(t(`handover.${action}SuccessTitle`), t(`handover.${action}SuccessDescription`, { skill: skillName }))
      setPendingAction(null)
    } catch (cause) {
      toast.error(t(`handover.${action}FailedTitle`), cause instanceof Error ? cause.message : '')
    }
  }

  return (
    <Card className="p-5 space-y-3" data-analytics-id="skill.handover.panel">
      <div className="flex items-center gap-2">
        <UserRound aria-hidden="true" className="w-4 h-4 text-muted-foreground" />
        <span className="text-sm font-semibold font-heading text-foreground">{t('handover.title')}</span>
      </div>

      {request ? (
        <div className="space-y-3 text-sm">
          <div className="space-y-2">
            <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
              <span className="text-muted-foreground">
                {t(`handover.kind.${request.kind ?? 'VOLUNTARY'}`)}
              </span>
              <span className={`rounded-full px-2 py-0.5 text-xs font-medium ${statusClass(request.status)}`}>
                {t(`handover.status.${request.status ?? 'PENDING'}`)}
              </span>
            </div>
            <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-muted-foreground">
              <span>{t('handover.fromLabel', { name: request.initiatedByName ?? request.initiatedBy ?? '—' })}</span>
              <span aria-hidden="true">→</span>
              <span>{t('handover.toLabel', { name: request.toUserDisplayName ?? request.toUserId ?? '—' })}</span>
            </div>
            {request.reason && <p className="text-muted-foreground">{request.reason}</p>}
            {request.expiresAt && request.status === 'PENDING' && (
              <p className="text-xs text-muted-foreground">{t('handover.expiresAt', { date: formatLocalDateTime(request.expiresAt, i18n.language) })}</p>
            )}
          </div>
          <div className="flex flex-wrap gap-2 pt-1">
            {request.canDecide && (
              <>
                <Button size="sm" data-analytics-id="handover.request.accept" disabled={busy} onClick={() => openDecision('accept')}>
                  {t('handover.accept')}
                </Button>
                <Button size="sm" variant="outline" data-analytics-id="handover.request.reject" disabled={busy} onClick={() => openDecision('reject')}>
                  {t('handover.reject')}
                </Button>
              </>
            )}
            {request.canCancel && (
              <Button size="sm" variant="ghost" data-analytics-id="handover.request.cancel" disabled={busy} onClick={() => openDecision('cancel')}>
                {t('handover.cancel')}
              </Button>
            )}
          </div>
          <Link to="/dashboard/handover" data-analytics-id="skill.handover.view.all.requests" className="inline-block text-xs text-muted-foreground hover:text-foreground hover:underline">
            {t('handover.viewAllRequests')}
          </Link>
        </div>
      ) : (
        <>
          <p className="text-sm text-muted-foreground">{t('handover.detailHint')}</p>
          <div className="flex flex-wrap gap-2">
            <Button size="sm" variant="outline" data-analytics-id="skill.handover.open" onClick={() => setDialogOpen(true)}>
              {t('handover.startAction')}
            </Button>
          </div>
          <Link to="/dashboard/handover" data-analytics-id="skill.handover.view.all.requests" className="inline-block text-xs text-muted-foreground hover:text-foreground hover:underline">
            {t('handover.viewAllRequests')}
          </Link>
        </>
      )}

      {dialogOpen && (
        <SkillHandoverDialog
          target={{ skillId, skillName }}
          onClose={() => setDialogOpen(false)}
          onCloseAutoFocus={onCloseAutoFocus}
        />
      )}
      <HandoverDecisionDialog
        action={pendingAction}
        item={request ?? null}
        open={pendingAction !== null}
        onOpenChange={(open) => { if (!open) setPendingAction(null) }}
        onConfirm={(action, rejectNote) => decide(action, rejectNote)}
      />
    </Card>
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
