import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { ShieldCheck, ShieldOff } from 'lucide-react'
import { toast } from '@/shared/lib/toast'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Textarea } from '@/shared/ui/textarea'
import { useGithubSyncTrust, useUpdateGithubSyncTrust } from './use-github-sync-admin'

export function GithubSourceTrustButton({ sourceId, visible }: { sourceId: number; visible: boolean }) {
  const { t, i18n } = useTranslation()
  const [open, setOpen] = useState(false)
  const [reason, setReason] = useState('')
  const trust = useGithubSyncTrust(visible ? sourceId : null, visible)
  const save = useUpdateGithubSyncTrust(sourceId)
  const trusted = trust.data?.trusted === true
  const policyScope = trust.data?.policy?.scope

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    try {
      if (trusted) {
        await save.mutateAsync({ granted: false })
      } else if (reason.trim().length < 1) {
        return
      } else {
        await save.mutateAsync({ granted: true, reason: reason.trim() })
      }
      setOpen(false)
      setReason('')
      toast.success(t(trusted ? 'githubSync.trustRevoked' : 'githubSync.trustGranted'))
    } catch (error) {
      console.error('github.source.trust.update failed', error)
      toast.error(t('githubSync.trustFailed'))
    }
  }

  if (trust.error) {
    return <p role="alert" className="text-sm text-destructive">{t('githubSync.trustError')}: {trust.error.message}</p>
  }

  return (
    <>
      <Button
        data-analytics-id="github.source.trust.toggle"
        size="sm"
        className="sync-action"
        variant={trusted ? 'secondary' : 'outline'}
        disabled={save.isPending || trust.isLoading}
        onClick={() => { setReason(''); setOpen(true) }}
      >
        {trusted ? <ShieldCheck className="h-4 w-4" /> : <ShieldOff className="h-4 w-4" />}
        {t(trusted ? 'githubSync.trustedBadge' : 'githubSync.grantTrust')}
      </Button>
      {trusted && trust.data?.trustedAt ? (
        <p className="text-xs text-muted-foreground">
          {t('githubSync.trustedSince', { actor: trust.data.trustedBy ?? '—', time: formatLocalDateTime(trust.data.trustedAt, i18n.language) })}
        </p>
      ) : null}
      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent closeAnalyticsId="github.source.trust.cancel" className="github-sync-surface rounded-md">
          <DialogHeader>
            <DialogTitle>{t(trusted ? 'githubSync.revokeTrustTitle' : 'githubSync.grantTrustTitle')}</DialogTitle>
            <DialogDescription>{t(trusted ? 'githubSync.revokeTrustHelp' : 'githubSync.grantTrustHelp')}</DialogDescription>
          </DialogHeader>
          <form data-analytics-id="github.source.trust.confirm" onSubmit={submit} className="space-y-4">
            {trusted ? (
              <>
                <p className="text-sm text-muted-foreground">{t('githubSync.revokeTrustEffect')}</p>
                {trust.data?.trustReason ? (
                  <dl className="space-y-1 rounded border p-3 text-sm">
                    <dt className="text-xs text-muted-foreground">{t('githubSync.trustReason')}</dt>
                    <dd className="break-words">{trust.data.trustReason}</dd>
                    {policyScope ? (
                      <>
                        <dt className="text-xs text-muted-foreground">{t('githubSync.trustPolicy')}</dt>
                        <dd>{t(`githubSync.trustPolicy.${policyScope}`, { defaultValue: policyScope })}</dd>
                      </>
                    ) : null}
                  </dl>
                ) : null}
              </>
            ) : (
              <label className="block space-y-1 text-sm">{t('githubSync.trustReason')}
                <Textarea required minLength={1} maxLength={2000} value={reason} onChange={(event) => setReason(event.target.value)} />
              </label>
            )}
            <DialogFooter>
              <Button data-analytics-id="github.source.trust.cancel" type="button" size="sm" className="sync-action" variant="outline" onClick={() => setOpen(false)}>{t('githubSync.cancel')}</Button>
              <Button type="submit" size="sm" className="sync-action" disabled={save.isPending || (!trusted && reason.trim().length < 1)}>
                {t(trusted ? 'githubSync.confirmRevoke' : 'githubSync.confirmGrant')}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </>
  )
}
