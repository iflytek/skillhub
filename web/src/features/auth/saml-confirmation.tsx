import { useRef } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { employeeGatewayApi, employeeSamlApi } from '@/api/client'
import { clearEnterpriseLoginRecovery, validateEnterpriseReturnTo } from './enterprise-login-recovery'
import { isSafeAuthReturnTo } from '@/shared/lib/auth-route'
import { withBasePath } from '@/shared/lib/base-path'
import { Button, buttonVariants } from '@/shared/ui/button'

export function SamlConfirmation({ attempt }: { attempt: string }) {
  const { t } = useTranslation()
  const gateway = attempt.startsWith('gateway_')
  const api = gateway ? employeeGatewayApi : employeeSamlApi
  const submitted = useRef(false)
  const confirmation = useQuery({
    queryKey: ['auth', gateway ? 'gatewayConfirmation' : 'samlConfirmation', attempt],
    queryFn: ({ signal }) => api.confirmation(attempt, signal),
    retry: false, gcTime: 0, refetchOnWindowFocus: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const preview = confirmation.data
  const purpose = preview?.purpose
  const action = useMutation({
    mutationFn: async (choice: 'accept' | 'cancel') => {
      const response = await api.complete(attempt, choice)
      if (!isSafeAuthReturnTo(response?.returnTo)) throw new Error('Invalid enterprise return target')
      if (purpose === 'LOGIN' && choice === 'accept') {
        if (!validateEnterpriseReturnTo(response.returnTo)) throw new Error('Invalid login destination')
        clearEnterpriseLoginRecovery()
      }
      window.location.replace(withBasePath(response.returnTo))
    },
    retry: false, gcTime: 0, meta: { skipGlobalErrorHandler: true },
  })
  if (confirmation.isPending) return <p role="status">{t('common.loading')}</p>
  if (!preview?.organizationName || !preview.connectionName || !preview.subjectSummary || action.isError
    || (purpose !== 'LOGIN' && purpose !== 'SELF_LINK' && purpose !== 'TRIAL') || (purpose === 'SELF_LINK' && !preview.currentUserId)) {
    return <div className="space-y-4">
      <h1 className="text-2xl font-bold">{t('employeeSaml.unavailableTitle')}</h1>
      <p role="alert" className="text-sm text-muted-foreground">{t('employeeSaml.unavailable')}</p>
      <Link to={purpose === 'LOGIN' || !purpose ? '/login' : '/dashboard/organizations'} className={buttonVariants({ variant: 'outline' })}>
        {t(purpose === 'LOGIN' || !purpose ? 'login.organizationConfirmation.backToLogin' : 'organizationOidcLink.backToOrganizations')}
      </Link>
    </div>
  }
  const fields = [
    [t('login.organizationConfirmation.organization'), preview.organizationName],
    [t('employeeSaml.connection'), preview.connectionName],
    [t('employeeSaml.identity'), preview.subjectSummary],
  ]
  if (purpose === 'SELF_LINK' && preview.currentUserId) fields.push([t('organizationCas.platformAccount'), preview.currentAccountName || preview.currentUserId])
  const busy = action.isPending || action.isSuccess
  function submit(choice: 'accept' | 'cancel') {
    if (submitted.current) return
    submitted.current = true
    action.mutate(choice)
  }
  return <div className="space-y-5">
    <h1 className="text-3xl font-bold tracking-tight sm:text-4xl">{t(`employeeSaml.title.${purpose}`)}</h1>
    <p className="text-sm text-muted-foreground">{t(`employeeSaml.description.${purpose}`)}</p>
    <dl className="divide-y divide-border rounded-lg border border-border px-4">
      {fields.map(([label, value]) => <div key={label} className="space-y-1 py-3">
        <dt className="text-xs text-muted-foreground">{label}</dt>
        <dd dir="auto" className="text-sm font-medium [overflow-wrap:anywhere]">{value}</dd>
      </div>)}
    </dl>
    <div className="grid gap-2" aria-busy={busy}>
      <Button type="button" size="lg" className="min-h-11" disabled={busy} onClick={() => submit('accept')}>{t(`employeeSaml.accept.${purpose}`)}</Button>
      <Button type="button" variant="outline" size="lg" className="min-h-11" disabled={busy} onClick={() => submit('cancel')}>{t('dialog.cancel')}</Button>
      {busy && <p role="status" className="sr-only">{t('dialog.processing')}</p>}
    </div>
  </div>
}
