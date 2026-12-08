import { useRef } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Link, useSearch } from '@tanstack/react-router'
import { ArrowRight, Loader2 } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import { authApi, type EnterpriseLoginConfirmationAction } from '@/api/client'
import { AuthShell } from '@/features/auth/auth-shell'
import { isSafeAuthReturnTo } from '@/shared/lib/auth-route'
import { withBasePath } from '@/shared/lib/base-path'
import { Button, buttonVariants } from '@/shared/ui/button'

export function OrganizationLoginConfirmationPage() {
  const { attempt } = useSearch({ from: '/login/organization-confirmation' })

  return (
    <AuthShell>
      <OrganizationLoginConfirmation key={attempt} attempt={attempt} />
    </AuthShell>
  )
}

function OrganizationLoginConfirmation({ attempt }: { attempt?: string }) {
  const { t } = useTranslation()
  const submitted = useRef(false)
  const confirmation = useQuery({
    queryKey: ['auth', 'organizationLoginConfirmation', attempt],
    queryFn: ({ signal }) => authApi.getEnterpriseLoginConfirmation(attempt ?? '', signal),
    enabled: Boolean(attempt),
    gcTime: 0,
    staleTime: 0,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const action = useMutation({
    mutationFn: async (choice: EnterpriseLoginConfirmationAction) => {
      const result = await authApi.completeEnterpriseLoginConfirmation(attempt ?? '', choice)
      if (!isSafeAuthReturnTo(result?.redirectTo)) {
        throw new Error('Invalid organization login destination')
      }
      return result.redirectTo
    },
    gcTime: 0,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })

  function submit(choice: EnterpriseLoginConfirmationAction) {
    if (!attempt || submitted.current) return
    submitted.current = true
    action.mutate(choice, {
      onSuccess: (destination) => window.location.replace(withBasePath(destination)),
    })
  }

  const unavailable = !attempt || confirmation.isError || action.isError
    || (confirmation.isSuccess && !confirmation.data?.organizationName)
  const linking = confirmation.data?.linking === true
  const isCas = confirmation.data?.protocol === 'CAS' || (unavailable && /^[cl]/.test(attempt ?? ''))
  const linkUnavailable = unavailable && (linking || /^[bl]/.test(attempt ?? ''))
  const linkMode = linking || linkUnavailable
  const busy = action.isPending || action.isSuccess

  return (
    <div className="space-y-5">
      <h1 className="text-3xl font-bold tracking-tight text-foreground sm:text-4xl">
        {t(isCas ? (linkMode ? 'organizationCas.linkTitle' : 'organizationCas.signInTitle')
          : linkMode ? 'organizationOidcLink.confirmTitle' : 'login.organizationConfirmation.title')}
      </h1>

      {unavailable ? (
        <>
          <p role="alert" className="rounded-lg border border-border bg-muted/40 p-3 text-sm text-foreground">
            {t(linkUnavailable ? (isCas ? 'organizationCas.linkUnavailable' : 'organizationOidcLink.confirmUnavailable')
              : 'login.organizationConfirmation.unavailable')}
          </p>
          {linkUnavailable ? (
            <Link to="/dashboard/organizations" replace className={buttonVariants({ variant: 'outline', size: 'lg' })}>
              {t('organizationOidcLink.backToOrganizations')}
            </Link>
          ) : (
            <Link to="/login" search={{ enterpriseError: 'unavailable' }} replace className={buttonVariants({ variant: 'outline', size: 'lg' })}>
              {t('login.organizationConfirmation.backToLogin')}
            </Link>
          )}
        </>
      ) : confirmation.isPending ? (
        <p role="status" className="text-sm text-muted-foreground">{t('common.loading')}</p>
      ) : (
        <>
          <p className="text-sm text-muted-foreground">
            {t(isCas ? (linking ? 'organizationCas.linkDescription' : 'organizationCas.signInDescription')
              : linking ? 'organizationOidcLink.confirmDescription' : 'login.organizationConfirmation.description')}
          </p>
          <dl className="divide-y divide-border rounded-lg border border-border bg-muted/30 px-4">
            <div className="space-y-1 py-3">
              <dt className="text-xs text-muted-foreground">{t('login.organizationConfirmation.organization')}</dt>
              <dd dir="auto" className="text-sm font-medium text-foreground [overflow-wrap:anywhere]">{confirmation.data?.organizationName}</dd>
            </div>
            <div className="space-y-1 py-3">
              <dt className="text-xs text-muted-foreground">{t(isCas ? 'organizationCas.account' : 'login.organizationConfirmation.account')}</dt>
              <dd dir="auto" className="text-sm font-medium text-foreground [overflow-wrap:anywhere]">
                {confirmation.data?.accountName || t('login.organizationConfirmation.unknownAccount')}
              </dd>
            </div>
            {isCas && linking ? (
              <div className="space-y-1 py-3">
                <dt className="text-xs text-muted-foreground">{t('organizationCas.platformAccount')}</dt>
                <dd dir="auto" className="text-sm font-medium text-foreground [overflow-wrap:anywhere]">
                  {confirmation.data?.platformAccountName || t('login.organizationConfirmation.unknownAccount')}
                </dd>
              </div>
            ) : null}
          </dl>
          {isCas ? <p className="text-sm text-muted-foreground">{t('organizationCas.changeAccountHint')}</p> : null}
          <div aria-busy={busy} className="space-y-2">
            <Button size="lg" className="h-11 w-full xl:h-10" type="button" disabled={busy} onClick={() => submit('continue')}>
              {busy && action.variables === 'continue' ? <Loader2 aria-hidden="true" className="h-4 w-4 motion-safe:animate-spin" /> : null}
              {t(isCas ? (linking ? 'organizationCas.linkAction' : 'organizationCas.signInAction')
                : linking ? 'organizationOidcLink.confirmAction' : 'login.organizationConfirmation.continue')}
              {!(busy && action.variables === 'continue') ? <ArrowRight aria-hidden="true" className="h-4 w-4" /> : null}
            </Button>
            <div className={isCas ? 'grid gap-2' : 'grid gap-2 sm:grid-cols-2'}>
              {!isCas ? (
                <Button variant="outline" size="lg" className="h-11 xl:h-10" type="button" disabled={busy} onClick={() => submit('switch-account')}>
                  {busy && action.variables === 'switch-account' ? <Loader2 aria-hidden="true" className="h-4 w-4 motion-safe:animate-spin" /> : null}
                  {t('login.organizationConfirmation.switchAccount')}
                </Button>
              ) : null}
              <Button variant="ghost" size="lg" className="h-11 xl:h-10" type="button" disabled={busy} onClick={() => submit('cancel')}>
                {busy && action.variables === 'cancel' ? <Loader2 aria-hidden="true" className="h-4 w-4 motion-safe:animate-spin" /> : null}
                {t('login.organizationConfirmation.cancel')}
              </Button>
            </div>
          </div>
          {busy ? <p role="status" className="sr-only">{t('login.organizationConfirmation.processing')}</p> : null}
        </>
      )}
    </div>
  )
}
