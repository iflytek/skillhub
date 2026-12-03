import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/ui/dialog'
import { Button } from '@/shared/ui/button'
import type { HandoverRequestItem } from '@/api/handover'

type HandoverDecision = 'accept' | 'reject' | 'cancel'

interface HandoverDecisionDialogProps {
  action: HandoverDecision | null
  item: HandoverRequestItem | null
  open: boolean
  onOpenChange: (open: boolean) => void
  onConfirm: (action: HandoverDecision, rejectNote?: string) => void | Promise<void>
}

/**
 * Confirms a handover decision before it changes responsibility (REQ-HO-01..04).
 *
 * Accepting transfers maintenance responsibility, so it shows who the request moves from and to,
 * the skill's current state, and what stays unchanged. Rejecting offers an optional note so the
 * initiator keeps context. Cancelling states plainly that the recipient will no longer see the
 * pending request.
 */
export function HandoverDecisionDialog({ action, item, open, onOpenChange, onConfirm }: HandoverDecisionDialogProps) {
  const { t } = useTranslation()
  const [rejectNote, setRejectNote] = useState('')
  const [pending, setPending] = useState(false)

  if (!item || !action) return null

  const coordinate = item.namespaceSlug && item.skillSlug ? `@${item.namespaceSlug}/${item.skillSlug}` : ''
  const skillLabel = item.skillName ?? coordinate

  const handleConfirm = async () => {
    if (pending) return
    setPending(true)
    try {
      await onConfirm(action, action === 'reject' ? rejectNote : undefined)
      if (action !== 'reject') setRejectNote('')
    } finally {
      setPending(false)
    }
  }

  const isAccept = action === 'accept'
  const isReject = action === 'reject'

  const title = isAccept
    ? t('handover.confirmAcceptTitle')
    : isReject
      ? t('handover.confirmRejectTitle')
      : t('handover.confirmCancelTitle')

  const description = isAccept ? (
    <div className="space-y-3 text-sm">
      <p className="text-muted-foreground">
        {t('handover.confirmAcceptIntro', { skill: skillLabel })}
      </p>
      <dl className="space-y-1.5">
        <div className="flex justify-between gap-4">
          <dt className="text-muted-foreground">{t('handover.fromPrefix')}</dt>
          <dd className="font-medium">{item.initiatedByName ?? item.initiatedBy ?? '—'}</dd>
        </div>
        <div className="flex justify-between gap-4">
          <dt className="text-muted-foreground">{t('handover.toPrefix')}</dt>
          <dd className="font-medium">{item.toUserDisplayName ?? item.toUserId ?? '—'}</dd>
        </div>
      </dl>
      <p className="text-muted-foreground">{t('handover.acceptanceNote')}</p>
      {item.skillStatus === 'ARCHIVED' && (
        <p className="text-xs text-amber-600 dark:text-amber-400">{t('handover.archivedNote')}</p>
      )}
      {item.skillHidden && (
        <p className="text-xs text-amber-600 dark:text-amber-400">{t('handover.hiddenNote')}</p>
      )}
    </div>
  ) : isReject ? (
    <div className="space-y-3 text-sm">
      <p className="text-muted-foreground">
        {t('handover.confirmRejectIntro', { skill: skillLabel })}
      </p>
      <label className="block space-y-1.5">
        <span className="text-muted-foreground">{t('handover.rejectNoteLabel')}</span>
        <textarea
          value={rejectNote}
          onChange={(e) => setRejectNote(e.target.value)}
          rows={3}
          placeholder={t('handover.rejectNotePlaceholder')}
          className="w-full resize-y rounded-md border border-border bg-background px-3 py-2 text-sm outline-none focus:border-ring"
        />
      </label>
    </div>
  ) : (
    <p className="text-sm text-muted-foreground">
      {t('handover.confirmCancelIntro', { skill: skillLabel })}
    </p>
  )

  const confirmText = isAccept
    ? t('handover.confirmAccept')
    : isReject
      ? t('handover.confirmReject')
      : t('handover.confirmCancel')

  return (
    <Dialog open={open} onOpenChange={(next) => { if (!pending) onOpenChange(next) }}>
      <DialogContent closeAnalyticsId="handover.decision.cancel" aria-label={title} hideClose={pending}>
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription>{description}</DialogDescription>
        </DialogHeader>
        <DialogFooter>
          <Button
            variant="outline"
            disabled={pending}
            data-analytics-id="handover.decision.dismiss"
            onClick={() => onOpenChange(false)}
          >
            {t('dialog.cancel')}
          </Button>
          <Button
            variant={isReject ? 'destructive' : 'default'}
            disabled={pending}
            // The manifest scanner rejects template literals, so each action carries its own
            // literal id: the three actions share one branch but not one identifier.
            data-analytics-id={isAccept ? 'handover.decision.confirm.accept' : isReject ? 'handover.decision.confirm.reject' : 'handover.decision.confirm.cancel'}
            onClick={handleConfirm}
          >
            {pending ? t('dialog.processing') : confirmText}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
