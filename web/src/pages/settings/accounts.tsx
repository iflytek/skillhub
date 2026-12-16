import { useState } from 'react'
import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { useAuth } from '@/features/auth/use-auth'
import {
  useAccountMergeOverview, useCancelAccountMerge, useConfirmAccountMerge,
  useInitiateAccountMerge, useInspectAccountMerge, useVerifyAccountMerge,
} from '@/features/auth/use-account-merge'
import { ApiError } from '@/shared/lib/api-error'
import { DashboardPageHeader } from '@/shared/components/dashboard-page-header'
import { Button } from '@/shared/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'

export function AccountSettingsPage() {
  const { t } = useTranslation()
  const { user, isLoading } = useAuth()
  if (!user) return <p role="status">{isLoading ? t('common.loading') : t('apiError.unauthorized')}</p>
  return <AccountMergeSettings key={user.userId} userId={user.userId} provider={user.oauthProvider} />
}

function AccountMergeSettings({ userId, provider }: { userId: string; provider?: string }) {
  const { t, i18n } = useTranslation()
  const overview = useAccountMergeOverview(userId)
  const initiate = useInitiateAccountMerge()
  const inspect = useInspectAccountMerge()
  const verify = useVerifyAccountMerge()
  const cancel = useCancelAccountMerge()
  const confirm = useConfirmAccountMerge()
  const [identifier, setIdentifier] = useState('')
  const [feedback, setFeedback] = useState<{ message: string; error?: boolean; field?: boolean }>()
  const [confirmId, setConfirmId] = useState<number>()
  const busy = overview.isFetching || [initiate, inspect, verify, cancel, confirm].some(m => m.isPending)
  const account = overview.data

  function failure(error: unknown, fallback: string, field = false) {
    const message = error instanceof ApiError && error.status < 500 && error.serverMessage
      ? error.serverMessage : fallback
    setFeedback({ message, error: true, field })
    setConfirmId(undefined)
    inspect.reset()
  }

  function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy || !identifier.trim()) return
    setFeedback(undefined)
    initiate.mutate({ secondaryIdentifier: identifier.trim() }, {
      onSuccess: result => {
        setIdentifier('')
        setFeedback({ message: t('accounts.initiateSuccess', { secondaryUserId: result.secondaryUserId }) })
      },
      onError: error => failure(error, t('accounts.initiateError'), true),
    })
  }

  function act(action: 'verify' | 'cancel' | 'confirm', mergeRequestId: number) {
    if (busy) return
    setFeedback(undefined)
    const mutation = { verify, cancel, confirm }[action]
    mutation.mutate({ mergeRequestId }, {
      onSuccess: () => {
        inspect.reset()
        setConfirmId(undefined)
        setFeedback({ message: t(`accounts.${action}Success`) })
      },
      onError: error => failure(error, t(`accounts.${action}Error`)),
    })
  }

  const impact = (
    <div className="flex flex-col gap-2 text-sm text-muted-foreground">
      <p>{t('accounts.impact')}</p>
      <p>{t('accounts.revocation')}</p>
    </div>
  )
  const refresh = (
    <Button type="button" variant="outline" disabled={busy} onClick={() => {
      inspect.reset()
      setConfirmId(undefined)
      setFeedback(undefined)
      void overview.refetch()
    }}>{overview.isFetching ? t('common.loading') : t('accounts.refresh')}</Button>
  )

  if (overview.isPending) return <p role="status">{t('common.loading')}</p>
  if (overview.isError || !account || account.userId !== userId || account.restricted == null) {
    return <div className="flex flex-wrap items-center gap-3"><p role="alert">{t('accounts.loadError')}</p>{refresh}</div>
  }

  return (
    <div className="flex min-w-0 max-w-3xl flex-col gap-6 text-sm [overflow-wrap:anywhere]">
      <DashboardPageHeader title={t('sidebar.accounts')} actions={refresh} />
      <section aria-labelledby="sign-in-methods" className="flex flex-col gap-2">
        <h2 id="sign-in-methods" className="text-lg font-semibold">{t('accounts.methods')}</h2>
        <p>{account.displayName} ({userId})</p>
        {provider?.startsWith('enterprise-') ? (
          <p>{t('accounts.current', { provider: `${t('login.tabEnterprise')} (${provider.slice('enterprise-'.length).split(':', 1)[0].toUpperCase()})` })}</p>
        ) : provider && (
          <p>{t('accounts.current', { provider: provider === 'local' ? t('login.tabPassword') : provider })}</p>
        )}
        {!!account.identifiers?.length && (
          <ul className="flex flex-col gap-1">
            {account.identifiers.map(identifier => <li key={identifier}><code>{identifier}</code></li>)}
          </ul>
        )}
        <p>{account.restricted ? t('accounts.restricted') : t('accounts.linkHelp')}{' '}
          <Link className="font-medium underline underline-offset-4" to="/dashboard/organizations">{t('sidebar.organizations')}</Link>
        </p>
      </section>

      {!account.restricted && (
        <Card>
          <CardHeader>
            <CardTitle>{t('accounts.initiateTitle')}</CardTitle>
            <CardDescription>{t('accounts.initiateDesc')}</CardDescription>
          </CardHeader>
          <CardContent className="flex flex-col gap-4">
            {impact}
            <form className="flex flex-col gap-2" onSubmit={submit}>
              <label className="text-sm font-medium" htmlFor="secondary-identifier">{t('accounts.secondaryLabel')}</label>
              <div className="flex flex-col items-start gap-2 sm:flex-row">
                <Input id="secondary-identifier" value={identifier} required autoComplete="off" disabled={busy}
                  placeholder={t('accounts.secondaryPlaceholder')} aria-invalid={!!feedback?.field}
                  aria-describedby={feedback?.field ? 'identifier-error' : undefined}
                  onChange={event => { setIdentifier(event.target.value); setFeedback(undefined) }} />
                <Button type="submit" disabled={busy || !identifier.trim()}>
                  {initiate.isPending ? t('accounts.initiating') : t('accounts.initiate')}
                </Button>
              </div>
              {feedback?.field && <p id="identifier-error" role="alert" className="text-destructive">{feedback.message}</p>}
            </form>
          </CardContent>
        </Card>
      )}

      {feedback && !feedback.field && <p role={feedback.error ? 'alert' : 'status'}>{feedback.message}</p>}
      {!!account.requests?.length && (
        <section className="flex flex-col gap-3">
          <h2 className="text-lg font-semibold">{t('accounts.requests')}</h2>
          <ul className="divide-y">
            {account.requests.map(request => {
              const id = request.mergeRequestId
              if (!id || !request.expiresAt) return null
              const restricted = account.restricted || request.restricted !== false
              const destination = inspect.data?.mergeRequestId === id ? inspect.data : null
              const ready = request.primary ? confirmId === id : !!destination && destination.primaryUserId === request.otherUserId
              const canReview = !restricted && !!request.otherUserId && (request.primary === true
                ? request.verified === true : request.primary === false && request.verified === false)
              return (
                <li className="flex flex-col gap-3 py-4" key={id}>
                  <h3 className="font-medium">{t('accounts.mergeRequestId')} {id}</h3>
                  <p className="text-muted-foreground">{t('accounts.expires', { time: new Date(request.expiresAt).toLocaleString(i18n.language) })}</p>
                  {restricted ? <p>{t('accounts.restricted')}</p> : (
                    <>
                      <p>{t('accounts.direction', { from: request.primary ? request.otherUserId : userId, to: request.primary ? userId : request.otherUserId })}</p>
                      {!canReview && <p>{request.verified ? t('accounts.confirmDesc') : t('accounts.awaiting')}</p>}
                      {canReview && ready && (
                        <div role="status" className="flex flex-col gap-2">
                          <p className="font-medium">{t('accounts.destinationWarning', { name: request.primary ? account.displayName : destination?.primaryDisplayName, id: request.primary ? userId : destination?.primaryUserId })}</p>
                          {impact}
                        </div>
                      )}
                    </>
                  )}
                  <div className="flex flex-wrap gap-2">
                    {canReview && !ready && (
                      <Button type="button" disabled={busy} onClick={() => {
                        setFeedback(undefined)
                        if (request.primary) setConfirmId(id)
                        else inspect.mutate(id, {
                          onSuccess: result => {
                            if (result.mergeRequestId !== id || result.primaryUserId !== request.otherUserId) {
                              failure(null, t('accounts.inspectError'))
                            }
                          },
                          onError: error => failure(error, t('accounts.inspectError')),
                        })
                      }}>{inspect.isPending && inspect.variables === id ? t('common.loading') : t('accounts.inspect')}</Button>
                    )}
                    {canReview && ready && (request.primary ? (
                      <Button type="button" variant="destructive" disabled={busy} onClick={() => act('confirm', id)}>
                        {confirm.isPending ? t('accounts.confirming') : t('accounts.confirm')}
                      </Button>
                    ) : (
                      <Button type="button" disabled={busy} onClick={() => act('verify', id)}>
                        {verify.isPending ? t('accounts.verifying') : t('accounts.verify')}
                      </Button>
                    ))}
                    <Button type="button" variant="outline" disabled={busy} onClick={() => act('cancel', id)}>
                      {cancel.isPending && cancel.variables?.mergeRequestId === id ? t('accounts.cancelling') : t('accounts.cancel')}
                    </Button>
                  </div>
                </li>
              )
            })}
          </ul>
        </section>
      )}
    </div>
  )
}
