import { useQuery } from '@tanstack/react-query'
import { Link, useRouter } from '@tanstack/react-router'
import { ArrowRight, Check, Copy, ExternalLink, RefreshCw } from 'lucide-react'
import { useId, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError, organizationApi, type OrganizationDetail, type OrganizationOnboardingOverviewResponse } from '@/api/client'
import type { OrganizationDetailSearch } from '@/app/router'
import { copyToClipboard } from '@/shared/lib/clipboard'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'

const labels = 'organizationOnboardingOverview'
const actionClassName = 'h-auto min-h-8 max-w-full whitespace-normal text-left'
type View = NonNullable<OrganizationDetailSearch['view']>
type Props = {
  viewerId: string
  organizationId: string
  permissions: OrganizationDetail['permissions']
  canManageEnrollment: boolean
}

function nextStep({ login, directory, firstLogin, entitlements }: OrganizationOnboardingOverviewResponse): { view: View; label: string } | undefined {
  if (login && !login.unavailable && login.canManage) {
    if (!login.available) return { view: 'login', label: 'configureLogin' }
    if (!login.connections?.some((connection) => connection.status !== 'DISABLED')) {
      return { view: 'login', label: 'setUpLogin' }
    }
    if (!login.connections.some((connection) => connection.publiclyAvailable)) {
      return { view: 'login', label: 'reviewLogin' }
    }
  }
  if (directory && !directory.unavailable && directory.canManage) {
    const sources = directory.sources ?? []
    const enabledSources = sources.filter((source) => source.protocol === 'SCIM_2_0'
      ? directory.scimEnabled : source.protocol === 'FEISHU' ? directory.feishuEnabled : source.pullEnabled)
    const active = enabledSources.filter((source) => source.status === 'ACTIVE')
    if ((directory.scimEnabled || directory.feishuEnabled || enabledSources.length) && !active.length) {
      return { view: 'directory', label: enabledSources.length ? 'reviewDirectory' : 'setUpDirectory' }
    }
    if (active.some((source) => source.protocol === 'SCIM_2_0' ? !source.hasReceivedMembers
      : source.latestRunStatus !== 'APPLIED' && source.latestRunStatus !== 'NO_CHANGES')) {
      return { view: 'directory', label: 'reviewDirectory' }
    }
  }
  if (firstLogin && !firstLogin.unavailable && firstLogin.registrationEnabled && (firstLogin.eligibleCount ?? 0) > 0) {
    return { view: 'first-login', label: 'registerEmployees' }
  }
  if (entitlements && !entitlements.unavailable && entitlements.mappings?.some((mapping) =>
    mapping.manageable && mapping.status === 'ACTIVE' && mapping.latestRunStatus !== 'NO_CHANGES'
      && (!mapping.lastAppliedAt || ['PREVIEWED', 'PENDING_APPLY', 'CONFLICT', 'FAILED'].includes(mapping.latestRunStatus ?? '')))) {
    return { view: 'entitlements', label: 'reviewMappings' }
  }
}

function connectionHealthKey(connection: {
  status: string
  activeRevisionNumber?: number | null
  activeProbeStatus: string
  activeRevisionLastSuccessfulLoginAt?: string | null
}) {
  if (connection.status !== 'ACTIVE') {
    return { key: 'healthNeedsAttention', tone: 'warning', step: 'healthStepActivateConnection' } as const
  }
  if (connection.activeRevisionNumber == null || connection.activeProbeStatus === 'UNTESTED') {
    return { key: 'healthAwaitingProbe', tone: 'muted', step: 'healthStepProbe' } as const
  }
  if (connection.activeProbeStatus === 'FAILED') {
    return { key: 'healthNeedsAttention', tone: 'warning', step: 'healthStepReviewProbe' } as const
  }
  if (!connection.activeRevisionLastSuccessfulLoginAt) {
    return { key: 'healthAwaitingTrial', tone: 'warning', step: 'healthStepTrial' } as const
  }
  return { key: 'healthHealthy', tone: 'success' } as const
}

function EmployeeSignInActions({ slug }: { slug: string }) {
  const { t } = useTranslation()
  const router = useRouter()
  const newTabDescription = useId()
  const { publicHref } = router.buildLocation({ to: '/login', search: {} })
  const href = `${publicHref}?${new URLSearchParams({ organization: slug })}`
  const [copyStatus, setCopyStatus] = useState<'copying' | 'copied' | 'failed'>()

  const copy = async () => {
    if (copyStatus === 'copying') return
    setCopyStatus('copying')
    try {
      await copyToClipboard(new URL(href, window.location.origin).href)
      setCopyStatus('copied')
    } catch {
      setCopyStatus('failed')
    }
  }

  return (
    <div className="space-y-2 border-b border-border pb-3">
      <div className="flex flex-col items-start gap-2 sm:flex-row sm:flex-wrap">
        <a href={href} target="_blank" rel="noopener noreferrer" aria-describedby={newTabDescription}
          className={buttonVariants({ variant: 'default', size: 'sm', className: actionClassName })}>
          {t(`${labels}.openEmployeeSignIn`)}
          <ExternalLink className="size-4 shrink-0" aria-hidden="true" />
        </a>
        <span id={newTabDescription} className="sr-only">{t(`${labels}.opensInNewTab`)}</span>
        <Button type="button" variant="outline" size="sm" className={actionClassName}
          aria-disabled={copyStatus === 'copying'} aria-busy={copyStatus === 'copying'} onClick={() => void copy()}>
          {copyStatus === 'copied' ? <Check className="size-4 shrink-0" aria-hidden="true" />
            : <Copy className="size-4 shrink-0" aria-hidden="true" />}
          {t(`${labels}.copyEmployeeSignIn`)}
        </Button>
      </div>
      <div role="status" className="empty:sr-only">{copyStatus === 'copied' ? <p>{t(`${labels}.employeeSignInCopied`)}</p> : null}</div>
      {copyStatus === 'failed' ? <p role="alert" className="text-destructive">{t(`${labels}.employeeSignInCopyFailed`)}</p> : null}
      <p>{t(`${labels}.employeeSignInHelp`)}</p>
    </div>
  )
}

export function OrganizationOnboardingOverview({ viewerId, organizationId, permissions, canManageEnrollment }: Props) {
  const { t } = useTranslation()
  const canViewIdentity = permissions?.canViewLoginConnections === true || permissions?.canViewDirectoryConnections === true || permissions?.canManageDomains === true
  const query = useQuery({
    queryKey: onboardingOverviewKey(viewerId, organizationId),
    queryFn: ({ signal }) => organizationApi.onboardingOverview(organizationId, signal),
    enabled: canViewIdentity,
    refetchOnMount: 'always',
    refetchOnWindowFocus: 'always',
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const visible = canViewIdentity && !query.error && query.isFetchedAfterMount ? query.data : undefined
  const login = permissions?.canViewLoginConnections ? visible?.login : undefined
  const domains = permissions?.canManageDomains ? visible?.domains : undefined
  const canManageLogin = login?.canManage && permissions?.canManageLoginConnections === true
  const shareableSlug = canManageLogin && !login?.unavailable ? login?.shareableOrganizationSlug : undefined
  const directory = permissions?.canViewDirectoryConnections ? visible?.directory : undefined
  const firstLogin = permissions?.canViewDirectoryConnections && permissions.canManageLoginConnections ? visible?.firstLogin : undefined
  const entitlements = permissions?.canViewDirectoryConnections ? visible?.entitlements : undefined
  const next = nextStep({
    login: login && { ...login, canManage: canManageLogin },
    directory: directory && { ...directory, canManage: directory.canManage && permissions?.canManageDirectoryConnections === true },
    firstLogin,
    entitlements,
  })
  const extraActions: Array<{ key: string; view: View; label: string }> = []
  const addAction = (key: string, view: View, label: string) => {
    if (next && next.view === view && next.label === label) return
    if (!extraActions.some((item) => item.key === key || (item.view === view && item.label === label))) {
      extraActions.push({ key, view, label })
    }
  }
  if (login && canManageLogin && !login.unavailable) {
    for (const connection of login.connections ?? []) {
      if (connection.status !== 'ACTIVE') addAction(`activate-${connection.id}`, 'login', 'goActivateConnection')
      else if (connection.activeRevisionNumber == null || connection.activeProbeStatus === 'UNTESTED') addAction(`probe-${connection.id}`, 'login', 'goProbeConnection')
      else if (connection.activeProbeStatus === 'FAILED') addAction(`review-${connection.id}`, 'login', 'goReviewProbe')
    }
  }
  if (directory && directory.canManage && permissions?.canManageDirectoryConnections === true) {
    const sources = directory.sources ?? []
    if (sources.some((source) => source.status !== 'ACTIVE')) addAction('directory-inactive', 'directory', 'goDirectoryReview')
    if (sources.some((source) => source.protocol === 'SCIM_2_0' ? !source.hasReceivedMembers
      : source.latestRunStatus !== 'APPLIED' && source.latestRunStatus !== 'NO_CHANGES')) {
      addAction('directory-review', 'directory', 'goDirectoryReview')
    }
  }
  if (firstLogin && !firstLogin.unavailable && firstLogin.registrationEnabled && (firstLogin.eligibleCount ?? 0) > 0) {
    addAction('first-login', 'first-login', 'goFirstLogin')
  }
  if (entitlements && !entitlements.unavailable && entitlements.mappings?.some((mapping) =>
    mapping.manageable && mapping.status === 'ACTIVE' && mapping.latestRunStatus !== 'NO_CHANGES'
      && (!mapping.lastAppliedAt || ['PREVIEWED', 'PENDING_APPLY', 'CONFLICT', 'FAILED'].includes(mapping.latestRunStatus ?? '')))) {
    addAction('entitlements', 'entitlements', 'goReviewMappings')
  }
  const denied = query.error instanceof ApiError && [401, 403, 404].includes(query.error.status)
  const refresh = () => { void query.refetch() }
  const policyState = visible?.policy?.state ?? 'OPTIONAL'
  const mappingCount = entitlements?.mappings?.length ?? 0
  const namespaceCount = new Set((entitlements?.mappings ?? []).map((mapping) => mapping.namespaceSlug).filter(Boolean)).size
  const memberCount = firstLogin?.eligibleCount ?? 0
  const summary = visible ? [
    ...(login ? [{ key: 'login', label: t(`${labels}.summaryLogin`), value: login.unavailable ? '—' : String(login.connections?.filter((connection) => connection.status !== 'DISABLED').length ?? 0) }] : []),
    ...(domains ? [{ key: 'domains', label: t(`${labels}.summaryDomains`), value: domains.unavailable ? '—' : String(domains.enabledCount ?? 0) }] : []),
    ...(directory ? [{ key: 'directory', label: t(`${labels}.summaryDirectory`), value: directory.unavailable ? '—' : String(directory.sources?.filter((source) => source.status === 'ACTIVE').length ?? 0) }] : []),
    ...(entitlements ? [{ key: 'mappings', label: t(`${labels}.summaryMappings`), value: entitlements.unavailable ? '—' : String(entitlements.mappings?.filter((mapping) => mapping.status === 'ACTIVE').length ?? 0) }] : []),
  ] : []

  const overviewLink = (view: View, label: string, variant: 'ghost' | 'default' | 'outline' = 'ghost') => (
    <Link to="/dashboard/organizations/$organizationId" params={{ organizationId }} search={{ section: 'identity', view }}
      className={buttonVariants({ variant, size: 'sm', className: actionClassName })}>
      {label}<ArrowRight className="size-4 shrink-0" aria-hidden="true" />
    </Link>
  )
  const row = (title: string, unavailable: boolean | undefined | null, content: ReactNode, actions: ReactNode) => (
    <li className="grid min-w-0 gap-2 px-4 py-4 sm:px-5 lg:grid-cols-[minmax(8rem,1fr)_minmax(0,2.5fr)_minmax(0,1.25fr)] lg:items-start lg:gap-4">
      <h3 className="break-words text-sm font-semibold">{title}</h3>
      {unavailable ? (
        <>
          <p role="alert" className="text-sm text-destructive">{t(`${labels}.sectionFailed`)}</p>
          <div>
            <Button variant="outline" size="sm" onClick={refresh} disabled={query.isFetching}
              aria-label={t(`${labels}.retrySection`, { section: title })}>{t('organizations.retry')}</Button>
          </div>
        </>
      ) : (
        <>
          <div className="min-w-0 space-y-2 break-words text-sm text-muted-foreground">{content}</div>
          <div className="flex min-w-0 flex-wrap items-start gap-1 lg:justify-end">{actions}</div>
        </>
      )}
    </li>
  )

  return (
    <section aria-labelledby="organization-onboarding-overview-heading" className="space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 id="organization-onboarding-overview-heading" className="text-xl font-semibold">{t('organizations.enterpriseOverview')}</h2>
        {visible ? (
          <Button variant="outline" size="sm" onClick={refresh} disabled={query.isFetching}>
            <RefreshCw className="size-4" aria-hidden="true" />{t(`${labels}.refresh`)}
          </Button>
        ) : null}
      </div>
      {canViewIdentity && !visible && !query.error ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
      {canViewIdentity && query.error ? (
        <Card className="flex flex-wrap items-center gap-3 p-4">
          <p role="alert" className="text-sm text-destructive">{t(denied ? 'organizations.noSectionAccess' : `${labels}.failed`)}</p>
          {!denied ? <Button variant="outline" size="sm" onClick={refresh} disabled={query.isFetching}>{t('organizations.retry')}</Button> : null}
        </Card>
      ) : null}
      {visible && !canManageEnrollment && !domains && !login && !directory && !firstLogin && !entitlements ? (
        <p role="status" className="text-sm text-muted-foreground">{t('organizations.noSectionAccess')}</p>
      ) : null}
      {next ? (
        <div className="space-y-2 rounded-lg border border-border bg-muted/40 px-4 py-3">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <p className="text-sm font-semibold">{t(`${labels}.nextStep`)}</p>
            {overviewLink(next.view, t(`${labels}.${next.label}`), 'default')}
          </div>
          {extraActions.length ? (
            <ul className="flex flex-wrap gap-2 border-t border-border pt-2">
              {extraActions.slice(0, 3).map((action) => (
                <li key={action.key}>{overviewLink(action.view, t(`${labels}.${action.label}`), 'outline')}</li>
              ))}
            </ul>
          ) : null}
        </div>
      ) : null}
      {summary.length ? (
        <dl className="grid grid-cols-2 gap-3 lg:grid-cols-4">
          {summary.map((item) => (
            <div key={item.key} className="min-w-0 rounded-lg border border-border bg-muted/20 px-4 py-3">
              <dt className="text-xs text-muted-foreground">{item.label}</dt>
              <dd className="mt-1 text-xl font-semibold text-foreground">{item.value}</dd>
            </div>
          ))}
        </dl>
      ) : null}
      {login || domains || directory || firstLogin || entitlements || canManageEnrollment ? (
        <Card className="py-0">
          <ul className="divide-y divide-border">
            {login ? row(t(`${labels}.login`), login.unavailable, <>
              {!login.available ? <p>{t(`${labels}.loginUnavailable`)}</p> : null}
              {!login.available && canManageLogin ? <p>{t(`${labels}.loginUnavailableHelp`)}</p> : null}
              {shareableSlug ? <EmployeeSignInActions key={shareableSlug} slug={shareableSlug} /> : null}
              {login.connections?.length ? (
                <div role="note" className="rounded-lg border border-border bg-muted/30 p-3 text-xs">
                  <p className="font-medium text-foreground">{t(`${labels}.connectionImpactTitle`)}</p>
                  <p className="mt-1">
                    {t(`${labels}.connectionImpactSummary`, {
                      namespaces: namespaceCount,
                      mappings: mappingCount,
                      members: memberCount,
                      policy: t(`organizationLoginPolicy.state.${policyState}`, { defaultValue: policyState }),
                    })}
                  </p>
                </div>
              ) : null}
              {login.connections?.length ? (
                <ul className="flex flex-wrap gap-2">
                  {login.connections.map((connection) => {
                    const health = connectionHealthKey(connection)
                    return (
                      <li key={connection.id} className="flex min-w-0 items-center gap-2 rounded-full border border-border bg-background px-2.5 py-1 text-xs">
                        <span className="max-w-48 truncate font-medium text-foreground">{connection.displayName || t('organizationConnections.unnamed')}</span>
                        <span className={health.tone === 'success' ? 'text-emerald-700 dark:text-emerald-400' : health.tone === 'warning' ? 'text-amber-700 dark:text-amber-300' : 'text-muted-foreground'}>
                          {t(`${labels}.${health.key}`)}
                        </span>
                      </li>
                    )
                  })}
                </ul>
              ) : <p>{t('organizationConnections.empty')}</p>}
            </>, overviewLink('login', t(login.canRotateSecrets && permissions?.canRotateLoginSecrets
              && login.connections?.some((connection) => connection.status !== 'DISABLED')
              ? `${labels}.loginSecrets` : 'organizationConnections.title'))) : null}
            {domains ? row(t('organizationDomains.title'), domains.unavailable,
              <p>{t('organizationDomains.enabledCount', { count: domains.enabledCount ?? 0 })}</p>,
              overviewLink('domains', t('organizationDomains.manage'))) : null}
            {directory ? row(t('organizationDirectoryWorkspace.sourcesTitle'), directory.unavailable, <>
              <p>{t(`${labels}.activeSources`, {
                count: directory.sources?.filter((source) => source.status === 'ACTIVE').length ?? 0,
                total: directory.sources?.length ?? 0,
              })}</p>
            </>, <>
              {overviewLink('directory', t(directory.scimEnabled && directory.canRotateSecrets && permissions?.canRotateDirectorySecrets
                && directory.sources?.some((source) => source.protocol === 'SCIM_2_0' && source.status !== 'DISABLED')
                ? `${labels}.directorySecrets` : `${labels}.viewDirectory`))}
              {directory.sources?.some((source) => source.protocol !== 'SCIM_2_0')
                ? overviewLink('feishu-history', t('organizations.directoryRuns')) : null}
            </>) : null}
            {firstLogin ? row(t('oidcPreauthorizations.title'), firstLogin.unavailable, <>
              {!firstLogin.registrationEnabled ? <p>{t(`${labels}.registrationUnavailable`)}</p> : null}
              <p>{t(`${labels}.eligible`, { count: firstLogin.eligibleCount ?? 0 })}</p>
              <p>{t(`${labels}.pending`, { count: firstLogin.pendingCount ?? 0 })}</p>
            </>, overviewLink('first-login', t(`${labels}.viewRegistrations`))) : null}
            {entitlements ? row(t('namespaceEntitlements.title'), entitlements.unavailable, <>
              <p>{t(`${labels}.mappingsSummary`, { count: entitlements.mappings?.length ?? 0 })}</p>
              {entitlements.mappings?.length ? <p>{t(`${labels}.resourceAccess`)}</p> : <p>{t('namespaceEntitlements.empty')}</p>}
            </>, overviewLink('entitlements', t(`${labels}.viewMappings`))) : null}
            {canManageEnrollment ? row(t(labels + '.defaultTeams'), false, <p>{t(labels + '.defaultTeamsHelp')}</p>, (
              <Link to="/dashboard/organizations/$organizationId" params={{ organizationId }} search={{ section: 'identity', view: 'entitlements' }}
                data-testid="organization-onboarding-default-teams"
                className={buttonVariants({ variant: 'ghost', size: 'sm', className: actionClassName })}>
                {t(labels + '.manageDefaultTeams')}<ArrowRight className="size-4 shrink-0" aria-hidden="true" />
              </Link>
            )) : null}
          </ul>
        </Card>
      ) : null}
    </section>
  )
}
