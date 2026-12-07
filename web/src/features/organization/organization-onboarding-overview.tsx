import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { ArrowRight, RefreshCw } from 'lucide-react'
import type { ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError, organizationApi, type OrganizationDetail, type OrganizationOnboardingOverviewResponse } from '@/api/client'
import type { OrganizationDetailSearch } from '@/app/router'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'

const labels = 'organizationOnboardingOverview'
type View = NonNullable<OrganizationDetailSearch['view']>
type Props = {
  viewerId: string
  organizationId: string
  permissions: OrganizationDetail['permissions']
  canManageEnrollment: boolean
}

function nextStep({ login, directory, firstLogin, entitlements }: OrganizationOnboardingOverviewResponse): { view: View; label: string } | undefined {
  if (login && !login.unavailable && login.canManage) {
    const connections = login.connections?.filter((connection) => connection.status !== 'DISABLED') ?? []
    if (!connections.length) return { view: 'login', label: login.available ? 'setUpLogin' : 'configureLogin' }
    if (login.available && !connections.some((connection) => connection.status === 'ACTIVE' && connection.activeRevisionTested)) {
      return { view: 'login', label: 'reviewLogin' }
    }
  }
  if (directory && !directory.unavailable && directory.canManage) {
    const sources = directory.sources ?? []
    const enabledSources = sources.filter((source) => source.protocol === 'SCIM_2_0'
      ? directory.scimEnabled : source.protocol === 'FEISHU' && directory.feishuEnabled)
    const active = enabledSources.filter((source) => source.status === 'ACTIVE')
    if ((directory.scimEnabled || directory.feishuEnabled) && !active.length) {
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

export function OrganizationOnboardingOverview({ viewerId, organizationId, permissions, canManageEnrollment }: Props) {
  const { t, i18n } = useTranslation()
  const canViewIdentity = permissions?.canViewLoginConnections === true || permissions?.canViewDirectoryConnections === true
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
  const directory = permissions?.canViewDirectoryConnections ? visible?.directory : undefined
  const firstLogin = permissions?.canViewDirectoryConnections && permissions.canManageLoginConnections ? visible?.firstLogin : undefined
  const entitlements = permissions?.canViewDirectoryConnections ? visible?.entitlements : undefined
  const next = nextStep({
    login: login && { ...login, canManage: login.canManage && permissions?.canManageLoginConnections === true },
    directory: directory && { ...directory, canManage: directory.canManage && permissions?.canManageDirectoryConnections === true },
    firstLogin,
    entitlements,
  })
  const denied = query.error instanceof ApiError && [401, 403, 404].includes(query.error.status)
  const refresh = () => { void query.refetch() }

  const overviewLink = (view: View, label: string, variant: 'ghost' | 'default' = 'ghost') => (
    <Link to="/dashboard/organizations/$organizationId" params={{ organizationId }} search={view === 'first-login'
      ? { section: 'employees' } : { section: 'identity', view }}
      className={buttonVariants({ variant, size: 'sm', className: 'h-auto min-h-8 max-w-full whitespace-normal text-left' })}>
      {label}<ArrowRight className="size-4 shrink-0" aria-hidden="true" />
    </Link>
  )
  const timestamp = (value: string) => <time dateTime={value}>{formatLocalDateTime(value, i18n.language)}</time>
  const status = (prefix: string, value?: string | null) => value
    ? t(`${prefix}.${value}`, { defaultValue: t(`${labels}.unknownStatus`) }) : t(`${labels}.unknownStatus`)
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
        <h2 id="organization-onboarding-overview-heading" className="text-xl font-semibold">{t(`${labels}.title`)}</h2>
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
      {visible && !canManageEnrollment && !login && !directory && !firstLogin && !entitlements ? (
        <p role="status" className="text-sm text-muted-foreground">{t('organizations.noSectionAccess')}</p>
      ) : null}
      {next ? (
        <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-border bg-muted/40 px-4 py-3">
          <p className="text-sm font-semibold">{t(`${labels}.nextStep`)}</p>
          {overviewLink(next.view, t(`${labels}.${next.label}`), 'default')}
        </div>
      ) : null}
      {login || directory || firstLogin || entitlements || canManageEnrollment ? (
        <Card className="py-0">
          <ul className="divide-y divide-border">
            {login ? row(t(`${labels}.login`), login.unavailable, <>
              {!login.available ? <p>{t(`${labels}.loginUnavailable`)}</p> : null}
              {!login.connections?.length ? <p>{t('organizationConnections.empty')}</p> : null}
              {login.connections?.map((connection) => (
                <div key={connection.id} className="space-y-1">
                  <p><span className="font-medium text-foreground">{connection.displayName || t('organizationConnections.unnamed')}</span>
                    {' · '}{status('organizationConnections.status', connection.status)}</p>
                  {connection.status === 'ACTIVE' ? (
                    <p>{t(`${labels}.${connection.activeRevisionTested ? 'activeTested' : 'activeUntested'}`)}</p>
                  ) : null}
                  <p>{connection.lastSuccessfulLoginAt ? <>
                    {t(`${labels}.lastLogin`)} {' '}{timestamp(connection.lastSuccessfulLoginAt)}
                  </> : t(`${labels}.noLogin`)}</p>
                  {login.available && connection.status === 'ACTIVE' && connection.lastSuccessfulLoginAt ? (
                    <p>{t(`${labels}.versionLoginUnconfirmed`)}</p>
                  ) : null}
                </div>
              ))}
            </>, overviewLink('login', t(login.canRotateSecrets && permissions?.canRotateLoginSecrets
              && login.connections?.some((connection) => connection.status !== 'DISABLED')
              ? `${labels}.loginSecrets` : 'organizationConnections.title'))) : null}
            {directory ? row(t('organizationDirectoryWorkspace.sourcesTitle'), directory.unavailable, <>
              {(['SCIM_2_0', 'FEISHU'] as const).map((protocol) => {
                const scim = protocol === 'SCIM_2_0'
                const name = t(scim ? 'organizationDirectoryConnections.scim' : 'organizationDirectoryWorkspace.feishu')
                const enabled = scim ? directory.scimEnabled : directory.feishuEnabled
                const sources = directory.sources?.filter((source) => source.protocol === protocol) ?? []
                return (
                  <div key={protocol} className="space-y-1">
                    <p><span className="font-medium text-foreground">{name}</span>
                      {!enabled ? <> {' · '}{t(`${labels}.providerUnavailable`)}</> : null}
                      {!sources.length && enabled ? <> {' · '}{t(`${labels}.notConfigured`)}</> : null}</p>
                    {sources.map((source) => (
                      <p key={source.id}>
                        {status('organizationDirectoryConnections.status', source.status)} {' · '}
                        {scim ? t(`${labels}.${source.hasReceivedMembers ? 'scimReceived' : 'scimNoMembers'}`)
                          : source.latestRunStatus ? status('organizationDirectoryReconciliation.runStatus', source.latestRunStatus)
                            : t('organizationDirectoryReconciliation.noRuns')}
                        {!scim && source.latestRunAt ? <> {' · '}{timestamp(source.latestRunAt)}</> : null}
                      </p>
                    ))}
                  </div>
                )
              })}
            </>, <>
              {overviewLink('directory', t(directory.scimEnabled && directory.canRotateSecrets && permissions?.canRotateDirectorySecrets
                && directory.sources?.some((source) => source.protocol === 'SCIM_2_0' && source.status !== 'DISABLED')
                ? `${labels}.directorySecrets` : `${labels}.viewDirectory`))}
              {directory.feishuEnabled && directory.sources?.some((source) => source.protocol === 'FEISHU')
                ? overviewLink('feishu-history', t('organizations.directoryRuns')) : null}
            </>) : null}
            {firstLogin ? row(t('oidcPreauthorizations.title'), firstLogin.unavailable, <>
              {!firstLogin.registrationEnabled ? <p>{t(`${labels}.registrationUnavailable`)}</p> : null}
              <p>{t(`${labels}.eligible`, { count: firstLogin.eligibleCount ?? 0 })}</p>
              <p>{t(`${labels}.pending`, { count: firstLogin.pendingCount ?? 0 })}</p>
            </>, overviewLink('first-login', t(`${labels}.viewRegistrations`))) : null}
            {entitlements ? row(t('namespaceEntitlements.title'), entitlements.unavailable, <>
              {!entitlements.mappings?.length ? <p>{t('namespaceEntitlements.empty')}</p> : null}
              {entitlements.mappings?.map((mapping) => (
                <div key={mapping.id} className="space-y-1">
                  <p><span className="font-medium text-foreground">{t(`${labels}.mapping`, {
                    group: mapping.groupDisplayName || t(`${labels}.unknownGroup`),
                    namespace: mapping.namespaceDisplayName || mapping.namespaceSlug,
                  })}</span> {' · '}{status('namespaceEntitlements.mappingStatus', mapping.status)}</p>
                  <p>{mapping.lastAppliedAt ? <>
                    {t(`${labels}.lastApplied`)} {' '}{timestamp(mapping.lastAppliedAt)}
                  </> : t(`${labels}.notApplied`)}</p>
                  {mapping.latestRunStatus ? (
                    <p>{t(`${labels}.latestRun`, { status: status('namespaceEntitlements.runStatus', mapping.latestRunStatus) })}</p>
                  ) : null}
                </div>
              ))}
              {entitlements.mappings?.length ? <p>{t(`${labels}.resourceAccess`)}</p> : null}
            </>, overviewLink('entitlements', t(`${labels}.viewMappings`))) : null}
            {canManageEnrollment ? row(t(labels + '.defaultTeams'), false, <p>{t(labels + '.defaultTeamsHelp')}</p>, (
              <Link to="/dashboard/organizations/$organizationId" params={{ organizationId }} search={{ section: 'namespace-enrollment' }}
                data-testid="organization-onboarding-default-teams"
                className={buttonVariants({ variant: 'ghost', size: 'sm', className: 'h-auto min-h-8 max-w-full whitespace-normal text-left' })}>
                {t(labels + '.manageDefaultTeams')}<ArrowRight className="size-4 shrink-0" aria-hidden="true" />
              </Link>
            )) : null}
          </ul>
        </Card>
      ) : null}
    </section>
  )
}
