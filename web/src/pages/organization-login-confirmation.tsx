import { useRef } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Link, useSearch } from '@tanstack/react-router'
import { ArrowRight, Loader2 } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import { ApiError, authApi, type EnterpriseLoginConfirmationAction } from '@/api/client'
import { AuthShell } from '@/features/auth/auth-shell'
import { SamlConfirmation } from '@/features/auth/saml-confirmation'
import { clearEnterpriseLoginRecovery, validateEnterpriseReturnTo } from '@/features/auth/enterprise-login-recovery'
import { isSafeAuthReturnTo } from '@/shared/lib/auth-route'
import { withBasePath } from '@/shared/lib/base-path'
import { Button, buttonVariants } from '@/shared/ui/button'

const OIDC_REAUTHENTICATION = /^\/api\/v1\/auth\/enterprise\/[A-Za-z0-9_-]+\/start\?[^#]+$/
const ORDINARY_RECOVERY_URL = '/login?enterpriseError=unavailable'

export function OrganizationLoginConfirmationPage() {
  const { attempt } = useSearch({ from: '/login/organization-confirmation' })

  return (
    <AuthShell>
      {attempt?.startsWith('saml_') || attempt?.startsWith('gateway_') ? <SamlConfirmation key={attempt} attempt={attempt} />
        : <OrganizationLoginConfirmation key={attempt} attempt={attempt} />}
    </AuthShell>
  )
}

function OrganizationLoginConfirmation({ attempt }: { attempt?: string }) {
  const { t } = useTranslation()
  const submitted = useRef(false)
  const cancelingForRecovery = useRef(false)
  const confirmation = useQuery({
    queryKey: ['auth', 'organizationLoginConfirmation', attempt],
    queryFn: ({ signal }) => authApi.getEnterpriseLoginConfirmation(attempt ?? '', signal),
    enabled: Boolean(attempt),
    gcTime: 0,
    staleTime: 0,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const linking = confirmation.data?.linking === true
  const isLdap = confirmation.data?.protocol === 'LDAP' || attempt?.startsWith('d')
  const action = useMutation({
    mutationFn: async (choice: EnterpriseLoginConfirmationAction) => {
      const result = await authApi.completeEnterpriseLoginConfirmation(attempt ?? '', choice)
      if (!linking && choice === 'continue') clearEnterpriseLoginRecovery()
      const destination = result?.redirectTo
      if (!isSafeAuthReturnTo(destination)) throw new Error('Invalid organization login destination')
      if (linking) return destination
      if (choice === 'cancel') return '/login?enterpriseResume=cancelled'
      if (isLdap && choice === 'switch-account' && destination === '/login') return '/login?enterpriseResume=cancelled'
      if (choice === 'switch-account' && OIDC_REAUTHENTICATION.test(destination)) return destination
      const returnTo = validateEnterpriseReturnTo(destination)
      if (choice === 'continue' && returnTo) return returnTo
      throw new Error('Invalid organization login destination')
    },
    gcTime: 0,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const recovery = useMutation({
    mutationFn: async (previousAttempt: string) => {
      try {
        await authApi.completeEnterpriseLoginConfirmation(previousAttempt, 'cancel')
      } catch (error) {
        // The cancel endpoint returns 400 when the exact proof cannot be used again.
        if (!(error instanceof ApiError) || error.status !== 400) throw error
      }
    },
    gcTime: 0,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })

  function restart(previousAttempt: string) {
    if (cancelingForRecovery.current) return
    cancelingForRecovery.current = true
    recovery.mutate(previousAttempt, {
      onSuccess: () => window.location.replace(withBasePath(ORDINARY_RECOVERY_URL)),
      onError: () => { cancelingForRecovery.current = false },
    })
  }

  function submit(choice: EnterpriseLoginConfirmationAction) {
    if (!attempt || submitted.current || cancelingForRecovery.current) return
    submitted.current = true
    action.mutate(choice, {
      onSuccess: (destination) => window.location.replace(withBasePath(destination)),
    })
  }

  const unavailable = !attempt || confirmation.isError || action.isError || !recovery.isIdle
    || (confirmation.isSuccess && !confirmation.data?.organizationName)
  const isCas = confirmation.data?.protocol === 'CAS' || (unavailable && /^[cl]/.test(attempt ?? ''))
  const protocol = confirmation.data?.protocol
  const isFeishu = protocol === 'FEISHU'
  const isDingtalk = protocol === 'DINGTALK'
  const corporate = protocol === 'WECOM'
  const app = isFeishu ? 'organizationFeishu' : isDingtalk ? 'organizationDingtalk' : corporate ? 'organizationWorkplace.wecom' : undefined
  const destination = !linking && corporate && validateEnterpriseReturnTo(confirmation.data?.destination)
  const linkUnavailable = unavailable && (linking || /^[bl]/.test(attempt ?? ''))
  const linkMode = linking || linkUnavailable
  const busy = action.isPending || action.isSuccess
  const recovering = recovery.isPending || recovery.isSuccess

  return (
    <div className="space-y-5">
      <h1 className="text-3xl font-bold tracking-tight text-foreground sm:text-4xl">
        {t(isLdap ? 'ldapSync.confirmLogin' : isCas ? (linkMode ? 'organizationCas.linkTitle' : 'organizationCas.signInTitle')
          : app ? `${app}.${linkMode ? 'linkTitle' : 'signInTitle'}`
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
          ) : attempt ? (
            <div className="flex flex-col items-start gap-2">
              {recovery.isError ? (
                <p role="alert" className="text-sm text-destructive">{t('login.organizationConfirmation.restartUnavailable')}</p>
              ) : null}
              <Button type="button" variant="outline" size="lg" disabled={recovering}
                onClick={() => restart(attempt)}>
                {t(recovering ? 'login.organizationConfirmation.processing' : 'login.organizationConfirmation.backToLogin')}
              </Button>
              {recovering ? <p role="status" className="sr-only">{t('login.organizationConfirmation.processing')}</p> : null}
            </div>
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
            {t(isLdap ? 'ldapSync.confirmLoginHint' : isCas ? (linking ? 'organizationCas.linkDescription' : 'organizationCas.signInDescription')
              : app ? `${app}.${linking ? 'linkDescription' : 'signInDescription'}`
                : linking ? 'organizationOidcLink.confirmDescription' : 'login.organizationConfirmation.description')}
          </p>
          <dl className="divide-y divide-border rounded-lg border border-border bg-muted/30 px-4">
            <div className="space-y-1 py-3">
              <dt className="text-xs text-muted-foreground">{t('login.organizationConfirmation.organization')}</dt>
              <dd dir="auto" className="text-sm font-medium text-foreground [overflow-wrap:anywhere]">{confirmation.data?.organizationName}</dd>
            </div>
            <div className="space-y-1 py-3">
              <dt className="text-xs text-muted-foreground">{t(isLdap ? 'login.ldapUsername' : isCas ? 'organizationCas.account'
                : app ? `${app}.account` : 'login.organizationConfirmation.account')}</dt>
              <dd dir="auto" className="text-sm font-medium text-foreground [overflow-wrap:anywhere]">
                {confirmation.data?.accountName || t('login.organizationConfirmation.unknownAccount')}
              </dd>
            </div>
            {destination ? (
              <div className="space-y-1 py-3">
                <dt className="text-xs text-muted-foreground">{t('organizationWorkplace.destination')}</dt>
                <dd dir="ltr" className="break-all text-sm font-medium">{destination}</dd>
              </div>
            ) : null}
            {(isCas || (corporate && confirmation.data?.platformAccountName)) && linking ? (
              <div className="space-y-1 py-3">
                <dt className="text-xs text-muted-foreground">{t('organizationCas.platformAccount')}</dt>
                <dd dir="auto" className="text-sm font-medium text-foreground [overflow-wrap:anywhere]">
                  {confirmation.data?.platformAccountName || t('login.organizationConfirmation.unknownAccount')}
                </dd>
              </div>
            ) : null}
          </dl>
          {isCas || app ? <p className="text-sm text-muted-foreground">{t(isCas ? 'organizationCas.changeAccountHint' : `${app}.changeAccountHint`)}</p> : null}
          <div aria-busy={busy} className="space-y-2">
            <Button size="lg" className="h-11 w-full xl:h-10" type="button" disabled={busy} onClick={() => submit('continue')}>
              {busy && action.variables === 'continue' ? <Loader2 aria-hidden="true" className="h-4 w-4 motion-safe:animate-spin" /> : null}
              {t(isCas ? (linking ? 'organizationCas.linkAction' : 'organizationCas.signInAction')
                : app ? `${app}.${linking ? 'linkAction' : 'signInAction'}`
                  : linking ? 'organizationOidcLink.confirmAction' : 'login.organizationConfirmation.continue')}
              {!(busy && action.variables === 'continue') ? <ArrowRight aria-hidden="true" className="h-4 w-4" /> : null}
            </Button>
            <div className={isCas || corporate ? 'grid gap-2' : 'grid gap-2 sm:grid-cols-2'}>
              {!isCas && !corporate ? (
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
