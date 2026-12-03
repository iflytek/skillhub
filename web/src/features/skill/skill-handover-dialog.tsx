import { useEffect, useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from '@tanstack/react-router'
import { Search, UserRound } from 'lucide-react'
import { useDebounce } from '@/shared/hooks/use-debounce'
import { useHandoverCapabilities, useHandoverRecipients, useStartHandover } from '@/shared/hooks/use-handover-queries'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { Textarea } from '@/shared/ui/textarea'
import { toast } from '@/shared/lib/toast'
import type { HandoverKind, HandoverRecipient } from '@/api/handover'

const REASON_REQUIRED_KINDS: HandoverKind[] = ['RECOVERY', 'GOVERNANCE']

export interface HandoverDialogTarget {
  skillId: number
  skillName: string
}

/**
 * Starts a handover for one Skill (REQ-HO-01).
 *
 * The server decides which kinds this user may start and which members may receive the Skill; the
 * dialog only renders those answers. Eligibility is re-checked again when the request is created.
 */
export function SkillHandoverDialog({
  target,
  onClose,
  onCloseAutoFocus,
}: {
  target: HandoverDialogTarget | null
  onClose: () => void
  onCloseAutoFocus?: (event: Event) => void
}) {
  const { t } = useTranslation()
  const [keyword, setKeyword] = useState('')
  const [reason, setReason] = useState('')
  const [selected, setSelected] = useState<HandoverRecipient | null>(null)
  const [kind, setKind] = useState<HandoverKind | ''>('')
  const [error, setError] = useState('')
  const debouncedKeyword = useDebounce(keyword.trim(), 300)
  const capabilities = useHandoverCapabilities(target?.skillId, Boolean(target))
  const recipients = useHandoverRecipients(target?.skillId, debouncedKeyword, 0, Boolean(target))
  const mutation = useStartHandover()

  const kinds = useMemo(() => capabilities.data?.kinds ?? [], [capabilities.data])
  const effectiveKind = (kind || kinds[0] || '') as HandoverKind | ''
  const reasonRequired = effectiveKind !== '' && REASON_REQUIRED_KINDS.includes(effectiveKind)
  const options = useMemo(() => recipients.data?.items ?? [], [recipients.data])
  const canSubmit = Boolean(target && selected && effectiveKind && (!reasonRequired || reason.trim()))

  useEffect(() => {
    setKind('')
  }, [target?.skillId])

  const close = () => {
    setKeyword('')
    setReason('')
    setSelected(null)
    setKind('')
    setError('')
    onClose()
  }

  const submit = async () => {
    if (!target || !selected || !effectiveKind) return
    setError('')
    try {
      await mutation.mutateAsync({
        skillId: target.skillId,
        kind: effectiveKind,
        toUserId: selected.userId ?? '',
        reason: reason.trim() || undefined,
      })
      toast.success(t('handover.requestSentTitle'), t('handover.requestSentDescription', { skill: target.skillName }))
      close()
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : t('handover.requestFailed'))
    }
  }

  const unavailable = capabilities.isSuccess && kinds.length === 0
  // An existing pending request and a missing permission are different problems with different
  // next steps, so the server's pendingRequestId splits the merged message (REQ-HO-01).
  const hasPendingRequest = capabilities.isSuccess && capabilities.data?.pendingRequestId != null

  return (
    <Dialog open={Boolean(target)} onOpenChange={(open) => { if (!open && !mutation.isPending) close() }}>
      <DialogContent onCloseAutoFocus={onCloseAutoFocus} closeAnalyticsId="skill.handover.cancel">
        <DialogHeader>
          <DialogTitle>{t('handover.title')}</DialogTitle>
          <DialogDescription>{t('handover.dialogDescription', { skill: target?.skillName ?? '' })}</DialogDescription>
        </DialogHeader>

        {capabilities.isLoading ? (
          <p className="text-sm text-muted-foreground">{t('handover.capabilitiesLoading')}</p>
        ) : capabilities.isError ? (
          <div className="space-y-3">
            <p role="alert" className="text-sm text-destructive">{t('handover.capabilitiesFailed')}</p>
            <Button size="sm" variant="outline" data-analytics-id="skill.handover.capabilities.retry" disabled={capabilities.isFetching} onClick={() => void capabilities.refetch()}>
              {t('handover.retry')}
            </Button>
          </div>
        ) : unavailable ? (
          <div className="space-y-2">
            <p className="text-sm text-muted-foreground">
              {hasPendingRequest ? t('handover.unavailablePending') : t('handover.unavailableNoPermission')}
            </p>
            {hasPendingRequest && (
              <Link to="/dashboard/handover" data-analytics-id="skill.handover.view.requests" className="inline-block text-sm text-primary hover:underline">
                {t('handover.viewAllRequests')}
              </Link>
            )}
          </div>
        ) : (
          <div className="space-y-3">
            {kinds.length > 1 && (
              <div className="space-y-1 text-sm">
                <span className="font-medium">{t('handover.kindLabel')}</span>
                <Select value={effectiveKind} onValueChange={(value) => setKind(value as HandoverKind)}>
                  <SelectTrigger data-analytics-id="skill.handover.kind" aria-label={t('handover.kindLabel')}>
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    {kinds.map((option) => (
                      <SelectItem data-analytics-id="skill.handover.kind.option" key={option} value={option as string}>
                        {t(`handover.kind.${option}`)}
                      </SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </div>
            )}

            <label className="block space-y-1 text-sm">
              <span className="font-medium">{t('handover.recipientLabel')}</span>
              <span className="relative block">
                <Search aria-hidden="true" className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
                <Input
                  data-analytics-id="skill.handover.recipient.search"
                  type="search"
                  className="pl-9"
                  value={keyword}
                  onChange={(event) => setKeyword(event.target.value)}
                  placeholder={t('handover.recipientPlaceholder')}
                  aria-label={t('handover.recipientPlaceholder')}
                />
              </span>
            </label>

            <div role="listbox" aria-label={t('handover.recipientLabel')} className="max-h-56 overflow-y-auto rounded-lg border border-border/70">
              {recipients.isLoading ? <p className="p-3 text-sm text-muted-foreground">{t('handover.recipientsLoading')}</p>
                : recipients.isError ? (
                  <div className="space-y-2 p-3">
                    <p role="alert" className="text-sm text-destructive">{t('handover.recipientsFailed')}</p>
                    <Button size="sm" variant="outline" data-analytics-id="skill.handover.recipients.retry" disabled={recipients.isFetching} onClick={() => void recipients.refetch()}>
                      {t('handover.retry')}
                    </Button>
                  </div>
                )
                  : options.length === 0 ? <p className="p-3 text-sm text-muted-foreground">{t('handover.recipientsEmpty')}</p>
                    : options.map((option) => {
                      const active = selected?.userId === option.userId
                      return (
                        <button
                          key={option.userId}
                          type="button"
                          role="option"
                          aria-selected={active}
                          data-analytics-id="skill.handover.recipient"
                          onClick={() => setSelected(option)}
                          className={`flex w-full items-center gap-2 px-3 py-2 text-left text-sm hover:bg-muted/60 ${active ? 'bg-muted' : ''}`}
                        >
                          <UserRound aria-hidden="true" className="h-4 w-4 shrink-0 text-muted-foreground" />
                          <span className="min-w-0 flex-1 truncate">{option.displayName || option.userId}</span>
                          <span className="shrink-0 text-xs text-muted-foreground">
                            {t(`members.role${option.role === 'OWNER' ? 'Owner' : option.role === 'ADMIN' ? 'Admin' : 'Member'}`)}
                          </span>
                        </button>
                      )
                    })}
            </div>

            <label className="block space-y-1 text-sm">
              <span className="font-medium">
                {t('handover.reasonLabel')}{reasonRequired ? '' : ` (${t('handover.optional')})`}
              </span>
              <Textarea
                data-analytics-id="skill.handover.reason"
                value={reason}
                onChange={(event) => setReason(event.target.value)}
                maxLength={4000}
                placeholder={t('handover.reasonPlaceholder')}
                aria-required={reasonRequired}
              />
            </label>

            {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
            <p className="text-xs text-muted-foreground">{t('handover.acceptanceNote')}</p>
          </div>
        )}

        <DialogFooter>
          <Button type="button" variant="outline" onClick={close} disabled={mutation.isPending}>{t('dialog.cancel')}</Button>
          <Button type="button" data-analytics-id="skill.handover.submit" onClick={submit}
            disabled={unavailable || !canSubmit || mutation.isPending}>
            {mutation.isPending ? t('handover.sending') : t('handover.send')}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
