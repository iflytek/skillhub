import { Link, useNavigate, useParams, useRouteContext, useSearch } from '@tanstack/react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ArrowLeft, Building2, ChevronRight, KeyRound, ShieldAlert, ShieldCheck, UserPlus, Users, X } from 'lucide-react'
import { Fragment, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError, getEnterpriseCasRuntimeConfig, getEnterpriseLdapRuntimeConfig, getEnterpriseOidcRuntimeConfig, getEnterpriseSamlRuntimeConfig, getEnterpriseGatewayRuntimeConfig, organizationApi, type OrganizationDetail, type OrganizationRole } from '@/api/client'
import { APP_SHELL_PAGE_CLASS_NAME } from '@/app/page-shell-style'
import type { OrganizationDetailSearch } from '@/app/router'
import { useAuth } from '@/features/auth/use-auth'
import { NamespaceEnrollment } from '@/features/namespace-enrollment/namespace-enrollment'
import { OrganizationLoginConnections } from '@/features/organization/organization-login-connections'
import { OrganizationDirectoryEmployees } from '@/features/organization/organization-directory-employees'
import { OrganizationDirectoryWorkspace } from '@/features/organization/organization-directory-workspace'
import { OrganizationDomains } from '@/features/organization/organization-domains'
import { OrganizationNamespaceEntitlements } from '@/features/organization/organization-namespace-entitlements'
import { OrganizationOnboardingOverview } from '@/features/organization/organization-onboarding-overview'
import { OrganizationLoginPolicyCard } from '@/features/organization/organization-login-policy'
import { OrganizationSetupLinksPanel } from '@/features/organization/organization-setup-links'
import { OrganizationCasLink } from '@/features/organization/organization-cas-link'
import { OrganizationSamlLink } from '@/features/organization/organization-saml-link'
import { OrganizationLdapLink } from '@/features/organization/organization-ldap-link'
import { OrganizationOidcLink } from '@/features/organization/organization-oidc-link'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { DashboardPageHeader } from '@/shared/components/dashboard-page-header'
import { Pagination } from '@/shared/components/pagination'
import { handleApiError } from '@/shared/lib/api-error'
import { withBasePath } from '@/shared/lib/base-path'
import { toast } from '@/shared/lib/toast'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

const PAGE_SIZE = 20
const DELEGABLE_ROLES: OrganizationRole[] = [
  'ORG_OWNER', 'IDENTITY_ADMIN', 'LOGIN_SECRET_ADMIN', 'MEMBER_ADMIN', 'ORG_AUDITOR',
]

type MemberEditor = { kind: 'add' } | {
  kind: 'grant'
  userId: string
  name: string
  availableRoles: OrganizationRole[]
}

function useOrganizationViewer(routeUserId: string | undefined) {
  const { user, error } = useAuth()
  return routeUserId && !error && user?.userId === routeUserId ? user : undefined
}

export function OrganizationsPage() {
  const { t } = useTranslation()
  const { user } = useRouteContext({ from: '/dashboard/organizations' })
  const { oidcLink, casLink, samlLink, gatewayLink, feishuLink, dingtalkLink, wecomLink, dingtalkTrial } = useSearch({ from: '/dashboard/organizations' })
  const oidcEnabled = getEnterpriseOidcRuntimeConfig().enabled
  const ldapEnabled = getEnterpriseLdapRuntimeConfig().enabled
  const casEnabled = getEnterpriseCasRuntimeConfig().enabled
  const samlEnabled = getEnterpriseSamlRuntimeConfig().enabled
  const gatewayEnabled = getEnterpriseGatewayRuntimeConfig().enabled
  const viewer = useOrganizationViewer(user?.userId)
  const viewerId = viewer?.userId
  const [page, setPage] = useState(0)
  const { data, isPending, error, refetch } = useQuery({
    queryKey: ['organizations', viewerId, 'list', page],
    queryFn: () => organizationApi.list(page, PAGE_SIZE),
    enabled: !!viewerId,
    refetchOnWindowFocus: true,
  })
  const organizations = error ? undefined : data

  return (
    <div className={`${APP_SHELL_PAGE_CLASS_NAME} space-y-6`}>
      <DashboardPageHeader title={t('organizations.title')} />
      {oidcEnabled && oidcLink === 'unavailable' ? (
        <p role="alert" className="rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm">
          {t('organizationOidcLink.callbackUnavailable')}
        </p>
      ) : null}
      {oidcEnabled && (oidcLink === 'linked' || oidcLink === 'restart') ? (
        <p role="status" className="rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm">
          {t(oidcLink === 'linked' ? 'organizationOidcLink.linked' : 'organizationOidcLink.restart')}
        </p>
      ) : null}
      {samlLink ? (
        <p role={samlLink === 'unavailable' ? 'alert' : 'status'} className="rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm">
          {t(`employeeSaml.result.${samlLink}`)}
        </p>
      ) : null}
      {gatewayLink ? (
        <p role={gatewayLink === 'unavailable' ? 'alert' : 'status'} className="rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm">
          {t(`employeeGateway.result.${gatewayLink}`)}
        </p>
      ) : null}
      {casLink ? (
        <p role={casLink === 'unavailable' ? 'alert' : 'status'} className="rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm">
          {t(`organizationCas.linkResult.${casLink}`)}
        </p>
      ) : null}
      {feishuLink ? (
        <p role={feishuLink === 'unavailable' ? 'alert' : 'status'}
          className="rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm">
          {t(feishuLink === 'linked' ? 'organizationFeishuLink.linked' : 'organizationFeishuLink.callbackUnavailable')}
        </p>
      ) : null}
      {dingtalkLink ? (
        <p role={dingtalkLink === 'unavailable' ? 'alert' : 'status'}
          className="rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm">
          {t(dingtalkLink === 'linked' ? 'organizationDingtalkLink.linked'
            : dingtalkLink === 'restart' ? 'organizationDingtalkLink.restart' : 'organizationDingtalkLink.callbackUnavailable')}
        </p>
      ) : null}
      {dingtalkTrial ? (
        <p role={dingtalkTrial === 'passed' ? 'status' : 'alert'}
          className={dingtalkTrial === 'passed'
            ? 'rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm'
            : 'rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm text-destructive'}>
          {t(dingtalkTrial === 'passed' ? 'organizationDingtalk.trialPassed' : 'organizationDingtalk.trialFailed')}
        </p>
      ) : null}
      {wecomLink ? (
        <p role={wecomLink === 'unavailable' ? 'alert' : 'status'} className="rounded-lg border border-border bg-muted/30 px-4 py-3 text-sm">
          {t(`organizationWorkplace.wecom.link.${wecomLink}`)}
        </p>
      ) : null}
      {isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
      {error ? (
        <Card className="flex flex-wrap items-center gap-3 p-4">
          <p role="alert" className="text-sm text-destructive">{error.message}</p>
          <Button size="sm" variant="outline" onClick={() => void refetch()}>{t('organizations.retry')}</Button>
        </Card>
      ) : null}
      {!isPending && !error && !organizations?.items.length ? (
        <Card className="p-5 text-sm text-muted-foreground">{t('organizations.empty')}</Card>
      ) : null}
      <div className="grid items-start gap-3 xl:grid-cols-2">
        {organizations?.items.map((organization) => {
          const canViewDetails = organization.permissions?.canViewLoginConnections
            || organization.permissions?.canViewDirectoryConnections
            || organization.permissions?.canManageDomains
          return (
            <Card key={organization.id} className="flex min-w-0 flex-wrap items-center gap-3 px-4 py-3.5">
              <span className="grid size-9 shrink-0 place-items-center rounded-lg border border-border/70 bg-muted text-muted-foreground">
                <Building2 className="size-4" aria-hidden="true" />
              </span>
              <div className="min-w-0 flex-1">
                <h2 className="break-words text-sm font-semibold">{organization.displayName || organization.slug}</h2>
                {organization.slug !== organization.displayName && organization.slug ? (
                  <p className="mt-0.5 break-words text-xs text-muted-foreground">{organization.slug}</p>
                ) : null}
              </div>
              {oidcEnabled && organization.hasLinkedOidc === true ? (
                <span className="rounded-full bg-muted px-2.5 py-1 text-xs font-medium">
                  {t('organizationOidcLink.bound')}
                </span>
              ) : null}
              {organization.hasLinkedFeishu === true ? (
                <span className="rounded-full bg-muted px-2.5 py-1 text-xs font-medium">
                  {t('organizationFeishuLink.bound')}
                </span>
              ) : null}
              {organization.hasLinkedDingtalk === true ? (
                <span className="rounded-full bg-muted px-2.5 py-1 text-xs font-medium">
                  {t('organizationDingtalkLink.bound')}
                </span>
              ) : null}
              {oidcEnabled && viewerId && organization.id && organization.canSelfLinkOidc === true ? (
                <OrganizationOidcLink
                  key={viewerId}
                  viewerId={viewerId}
                  hasLinkedOidc={organization.hasLinkedOidc === true}
                  organizationId={organization.id}
                  organizationName={organization.displayName || organization.slug || organization.id}
                />
              ) : null}
              {organization.canSelfLinkFeishu === true && viewerId && organization.id ? (
                <OrganizationOidcLink
                  key={`feishu:${viewerId}:${organization.id}`}
                  protocol="feishu"
                  viewerId={viewerId}
                  hasLinkedOidc={organization.hasLinkedFeishu === true}
                  organizationId={organization.id}
                  organizationName={organization.displayName || organization.slug || organization.id}
                />
              ) : null}
              {organization.canSelfLinkDingtalk === true && viewerId && organization.id ? (
                <OrganizationOidcLink
                  key={`dingtalk:${viewerId}:${organization.id}`}
                  protocol="dingtalk"
                  viewerId={viewerId}
                  hasLinkedOidc={organization.hasLinkedDingtalk === true}
                  organizationId={organization.id}
                  organizationName={organization.displayName || organization.slug || organization.id}
                />
              ) : null}
              {viewerId && organization.id && (organization.canSelfLinkWecom === true || organization.hasLinkedWecom === true) ? (
                <div className="flex flex-wrap items-center gap-2">
                  {organization.hasLinkedWecom === true
                    ? <span className="text-xs text-muted-foreground">{t('organizationWorkplace.wecom.link.bound')}</span> : null}
                  {organization.canSelfLinkWecom === true ? (
                    <OrganizationOidcLink
                      key={`wecom:${viewerId}:${organization.id}`}
                      protocol="wecom"
                      viewerId={viewerId}
                      hasLinkedOidc={organization.hasLinkedWecom === true}
                      organizationId={organization.id}
                      organizationName={organization.displayName || organization.slug || organization.id}
                    />
                  ) : null}
                </div>
              ) : null}
              {ldapEnabled && viewer && organization.id && organization.status === 'ACTIVE' ? (
                <OrganizationLdapLink
                  key={viewer.userId}
                  viewer={viewer}
                  organizationId={organization.id}
                  organizationName={organization.displayName || organization.slug || organization.id}
                />
              ) : null}
              {samlEnabled && viewerId && organization.id && organization.status === 'ACTIVE' ? (
                <OrganizationSamlLink key={`${viewerId}:${organization.id}`} viewerId={viewerId} organizationId={organization.id}
                  organizationName={organization.displayName || organization.slug || organization.id} />
              ) : null}
              {gatewayEnabled && viewerId && organization.id && organization.status === 'ACTIVE' ? (
                <OrganizationSamlLink protocol="gateway" key={`gateway:${viewerId}:${organization.id}`} viewerId={viewerId} organizationId={organization.id}
                  organizationName={organization.displayName || organization.slug || organization.id} />
              ) : null}
              {casEnabled && viewerId && organization.id && organization.status === 'ACTIVE' ? (
                <OrganizationCasLink
                  key={viewerId}
                  viewerId={viewerId}
                  organizationId={organization.id}
                  organizationName={organization.displayName || organization.slug || organization.id}
                />
              ) : null}
              {organization.id && (organization.permissions?.canViewMembers || canViewDetails) ? (
                <Link
                  to="/dashboard/organizations/$organizationId"
                  params={{ organizationId: organization.id }}
                  search={canViewDetails ? {} : { section: 'members' }}
                  aria-label={t(canViewDetails
                    ? 'organizationConnections.viewOrganization' : 'organizations.viewOrganizationMembers', {
                    name: organization.displayName || organization.slug,
                  })}
                  className="inline-flex min-h-8 shrink-0 items-center gap-1 rounded-md px-2 text-xs font-medium text-foreground hover:bg-accent focus-visible:outline focus-visible:outline-2 focus-visible:outline-ring"
                >
                  {t(canViewDetails ? 'organizationConnections.view' : 'organizations.viewMembers')}
                  <ChevronRight className="size-3.5 text-muted-foreground" aria-hidden="true" />
                </Link>
              ) : null}
            </Card>
          )
        })}
      </div>
      {organizations && organizations.total > PAGE_SIZE ? (
        <Pagination page={page} totalPages={Math.ceil(organizations.total / PAGE_SIZE)} onPageChange={setPage} />
      ) : null}
    </div>
  )
}

const organizationRoute = '/dashboard/organizations/$organizationId' as const
const organizationSections = [
  { value: 'members', label: 'organizations.membersAndTeams', icon: Users },
  { value: 'identity', label: 'organizations.identityAndLogin', icon: KeyRound },
  { value: 'namespace-enrollment', label: 'namespaceEnrollment.title', icon: ShieldCheck },
] as const

function organizationInitial(name: string | undefined) {
  return Array.from((name ?? '').trim())[0]?.toUpperCase() || '企'
}

type OrganizationScope = { viewerId: string; organizationId: string }

export function OrganizationMembersPage() {
  const { organizationId } = useParams({ from: organizationRoute })
  const search = useSearch({ from: organizationRoute })
  const { user } = useRouteContext({ from: organizationRoute })
  const viewerId = useOrganizationViewer(user?.userId)?.userId
  if (!viewerId) return null
  return <OrganizationDetailPage key={JSON.stringify([viewerId, organizationId])}
    viewerId={viewerId} organizationId={organizationId} search={search} />
}

function OrganizationDetailPage({ viewerId, organizationId, search }: OrganizationScope & { search: OrganizationDetailSearch }) {
  const { section, view, mappingId, runId, sourceId, membershipId, page, q, fromMembers, memberPage, fromList } = search
  const { t } = useTranslation()
  const detail = useQuery({
    queryKey: ['organizations', viewerId, 'detail', organizationId],
    queryFn: () => organizationApi.get(organizationId),
    refetchOnWindowFocus: true,
    meta: { skipGlobalErrorHandler: true },
  })
  const enterpriseLoginError = detail.error instanceof ApiError
    && detail.error.errorCode === 'error.auth.organization.enterpriseLoginRequired'
    ? detail.error : undefined
  const enterpriseLoginSlug = enterpriseLoginError
    ? (enterpriseLoginError.data as { organizationSlug?: unknown } | undefined)?.organizationSlug
    : undefined
  const enterpriseLoginReturnTo = typeof window === 'undefined' ? '' : window.location.pathname + window.location.search
  const enterpriseLoginHref = withBasePath(`/login?${new URLSearchParams({
    ...(typeof enterpriseLoginSlug === 'string' && enterpriseLoginSlug ? { organization: enterpriseLoginSlug } : {}),
    ...(enterpriseLoginReturnTo ? { returnTo: enterpriseLoginReturnTo } : {}),
  }).toString()}`)
  const organization = detail.error ? undefined : detail.data
  useEffect(() => {
    if (!detail.error || enterpriseLoginError) return
    handleApiError(detail.error)
  }, [detail.error, enterpriseLoginError])
  const organizationStatus = organization?.status === 'ACTIVE' ? t('organizations.statusActive')
    : organization?.status === 'ARCHIVED' ? t('organizations.statusArchived') : organization?.status
  const permissions = organization?.permissions
  const canViewLogin = permissions?.canViewLoginConnections === true
  const canViewDirectory = permissions?.canViewDirectoryConnections === true
  const canManageDomains = permissions?.canManageDomains === true
  const canViewIdentity = canViewLogin || canViewDirectory || canManageDomains
  const canPreauthorize = canViewDirectory && permissions?.canManageLoginConnections === true
  const canViewEmployees = permissions?.canViewMembers === true || permissions?.canManageLoginConnections === true
  const canManageEnrollment = organization?.roles?.includes('ORG_OWNER') === true
  const visibleSections = organizationSections.filter((item) => item.value === 'identity'
    ? canViewIdentity
    : item.value === 'namespace-enrollment' ? canManageEnrollment : permissions?.canViewMembers === true)
  const overviewSections = visibleSections.filter(({ value }) => value !== 'namespace-enrollment')
  const showFeishuHistory = view === 'feishu-history'
  const showDirectoryOnly = view === 'directory' || showFeishuHistory || view === 'first-login' || view === 'entitlements'
  const directoryNavActive = section === 'identity' && showDirectoryOnly
  const showDomains = view === 'domains' || (!view && canManageDomains && !canViewLogin && !canViewDirectory)
  const canViewSection = section === 'identity'
    ? showDomains ? canManageDomains : view === 'login' ? canViewLogin : view === 'first-login' ? canPreauthorize : view ? canViewDirectory : canViewIdentity
    : section === 'employees' ? canViewEmployees : visibleSections.some((item) => item.value === section)
  const loginConnections = useRef<HTMLDivElement>(null)
  const directorySources = useRef<HTMLDivElement>(null)
  const domains = useRef<HTMLDivElement>(null)
  const enrollment = useRef<HTMLDivElement>(null)
  const overviewTab = useRef<HTMLAnchorElement>(null)
  const previousSection = useRef(section)

  useEffect(() => {
    if (!section && previousSection.current) overviewTab.current?.focus({ preventScroll: true })
    previousSection.current = section
    if (section === 'namespace-enrollment' && canViewSection) {
      const heading = enrollment.current?.querySelector('h2')
      heading?.scrollIntoView?.({ block: 'start' })
      heading?.focus({ preventScroll: true })
    }
    if (section !== 'identity' || !view || !canViewSection || mappingId || sourceId) return
    const target = view === 'domains' ? domains.current : view === 'login' ? loginConnections.current : directorySources.current
    const selector = view === 'first-login' ? '[data-organization-first-login-heading]'
      : view === 'entitlements' ? '#namespace-entitlements-heading' : 'h2'
    const heading = target?.querySelector<HTMLElement>(selector)
    const scrollTarget = view === 'first-login' || view === 'entitlements' ? heading : target
    scrollTarget?.scrollIntoView?.({ block: 'start' })
    heading?.focus({ preventScroll: true })
  }, [section, view, canViewSection, mappingId, sourceId])

  const navClass = 'inline-flex min-h-9 items-center rounded-md px-3 text-sm font-medium text-muted-foreground hover:bg-accent hover:text-foreground focus-visible:outline focus-visible:outline-2 focus-visible:outline-ring aria-[current=page]:bg-accent aria-[current=page]:text-foreground'

  return (
    <div className={`${APP_SHELL_PAGE_CLASS_NAME} min-w-0`}>
      <div className="space-y-3">
        <Link to="/dashboard/organizations" className="inline-flex min-h-8 items-center gap-1.5 rounded-md text-sm text-muted-foreground hover:text-foreground focus-visible:outline focus-visible:outline-2 focus-visible:outline-ring">
          <ArrowLeft className="size-4" aria-hidden="true" />
          {t('organizations.title')}
        </Link>
        {organization ? (
          <div className="flex flex-wrap items-start justify-between gap-4">
            <div className="flex min-w-0 items-start gap-3">
              <span className="grid size-12 shrink-0 place-items-center rounded-xl bg-primary text-lg font-semibold text-primary-foreground" aria-hidden="true">
                {organizationInitial(organization.displayName || organization.slug)}
              </span>
              <div className="min-w-0">
                <div className="flex flex-wrap items-center gap-2">
                  <h1 className="break-words text-2xl font-semibold tracking-tight text-foreground">
                    {organization.displayName || organization.slug || t('organizationConnections.view')}
                  </h1>
                  <span className="rounded-full bg-muted px-2.5 py-1 text-xs font-medium text-muted-foreground">
                    {t('organizations.enterpriseOrganization')}
                  </span>
                  {organizationStatus ? (
                    <span className="rounded-full bg-emerald-50 px-2.5 py-1 text-xs font-medium text-emerald-700 dark:bg-emerald-950/40 dark:text-emerald-300">
                      {organizationStatus}
                    </span>
                  ) : null}
                </div>
                <div className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-1 text-sm text-muted-foreground">
                  {organization.slug && organization.slug !== organization.displayName ? <span>{organization.slug}</span> : null}
                  {organization.roles?.length ? (
                    <span>{t('organizations.yourRole')}: {organization.roles.map((role) => t(`organizations.roles.${role}`, { defaultValue: role })).join(' / ')}</span>
                  ) : null}
                </div>
              </div>
            </div>
          </div>
        ) : (
          <DashboardPageHeader title={t('organizationConnections.view')} />
        )}
      </div>
      {detail.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
      {enterpriseLoginError ? (
        <Card className="flex flex-col items-start gap-4 p-6 sm:flex-row sm:items-center">
          <span className="grid size-11 shrink-0 place-items-center rounded-xl bg-amber-500/10 text-amber-700 dark:text-amber-300" aria-hidden="true">
            <ShieldAlert className="size-5" />
          </span>
          <div className="min-w-0 flex-1 space-y-1">
            <h2 className="text-base font-semibold text-foreground">{t('organizations.enterpriseLoginRequiredTitle')}</h2>
            <p role="alert" className="text-sm text-muted-foreground">
              {t('organizations.enterpriseLoginRequiredDescription', {
                organization: typeof enterpriseLoginSlug === 'string' && enterpriseLoginSlug ? enterpriseLoginSlug : organizationId,
              })}
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <a href={enterpriseLoginHref} className={buttonVariants({ size: 'sm' })}>{t('organizations.enterpriseLoginAction')}</a>
            <Link to="/dashboard/organizations" className={buttonVariants({ variant: 'outline', size: 'sm' })}>
              {t('organizations.enterpriseLoginBack')}
            </Link>
          </div>
        </Card>
      ) : detail.error ? (
        <Card className="flex flex-wrap items-center gap-3 p-4">
          <p role="alert" className="min-w-0 break-words text-sm text-destructive">{detail.error.message}</p>
          <Button size="sm" variant="outline" onClick={() => void detail.refetch()}>{t('organizations.retry')}</Button>
        </Card>
      ) : null}
      {organization ? (
        <>
          <nav aria-label={t('organizations.sectionNavigation')} className="flex flex-wrap gap-1 border-b border-border pb-2">
            <Link ref={overviewTab} to={organizationRoute} params={{ organizationId }} search={{}}
              activeOptions={{ exact: true }} aria-current={section === undefined ? 'page' : undefined} className={navClass}>
              {t('organizations.overview')}
            </Link>
            {visibleSections.map((item) => item.value === 'identity' ? (
              <Fragment key={item.value}>
                <Link to={organizationRoute} params={{ organizationId }}
                  search={{ section: item.value }} activeOptions={{ exact: true }}
                  aria-current={section === item.value && !directoryNavActive ? 'page' : undefined} className={navClass}>
                  {t(item.label)}
                </Link>
                {canViewDirectory ? (
                  <Link to={organizationRoute} params={{ organizationId }}
                    search={{ section: 'identity', view: 'directory' }} activeOptions={{ exact: true }}
                    aria-current={directoryNavActive ? 'page' : undefined} className={navClass}>
                    {t('organizations.directorySync')}
                  </Link>
                ) : null}
              </Fragment>
            ) : (
              <Link key={item.value} to={organizationRoute} params={{ organizationId }}
                search={{ section: item.value }} activeOptions={{ exact: true }}
                aria-current={section === item.value ? 'page' : undefined} className={navClass}>
                {t(item.label)}
              </Link>
            ))}
          </nav>
          {section && !canViewSection ? (
            <p role="status" className="text-sm text-muted-foreground">{t('organizations.noSectionAccess')}</p>
          ) : null}
          {!section && (canViewIdentity || canManageEnrollment) ? (
            <OrganizationOnboardingOverview viewerId={viewerId} organizationId={organizationId} permissions={permissions}
              canManageEnrollment={canManageEnrollment} />
          ) : null}
          {!section && overviewSections.length > 0 ? (
            <Card>
              <ul className="divide-y divide-border">
                {overviewSections.map(({ value, label, icon: Icon }) => (
                  <li key={value}>
                    <Link to={organizationRoute} params={{ organizationId }} search={{ section: value }}
                      className="flex min-h-12 items-center gap-3 rounded-md px-4 py-2 text-sm font-medium hover:bg-accent focus-visible:outline focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring sm:px-5">
                      <Icon className="size-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                      <span className="min-w-0 flex-1 break-words">{t(label)}</span>
                      <ChevronRight className="size-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                    </Link>
                  </li>
                ))}
              </ul>
            </Card>
          ) : null}
          {!section && visibleSections.length === 0 ? (
            <p role="status" className="text-sm text-muted-foreground">{t('organizations.noSectionAccess')}</p>
          ) : null}
          {canViewSection && section === 'members' ? (
            <OrganizationMembers viewerId={viewerId} organizationId={organizationId} organization={organization} page={page ?? 0} />
          ) : null}
          {canViewSection && section === 'namespace-enrollment' ? (
            <div ref={enrollment}>
              <NamespaceEnrollment actorId={viewerId} organizationId={organizationId} />
            </div>
          ) : null}
          {canViewSection && section === 'employees' ? (
            <OrganizationDirectoryEmployees viewerId={viewerId} organizationId={organizationId}
              organizationName={organization.displayName || organization.slug}
              search={{ membershipId, page, q, fromMembers, memberPage, fromList }} canPreauthorize={canPreauthorize} canViewDirectory={canViewDirectory} />
          ) : null}
          {canViewSection && section === 'identity' && mappingId ? (
            <div className="flex flex-col items-start gap-3">
              <Link to={organizationRoute} params={{ organizationId }} search={membershipId
                ? { section: 'employees', membershipId, page, q, fromMembers, memberPage, fromList }
                : { section: 'identity', view: 'entitlements' }} className={buttonVariants({ variant: 'ghost', size: 'sm' })}>
                <ArrowLeft className="size-4" aria-hidden="true" />
                {t(membershipId ? 'organizationDirectoryEmployees.backToEmployee' : 'organizationOnboardingOverview.viewMappings')}
              </Link>
              <div className="w-full">
                <OrganizationNamespaceEntitlements key={JSON.stringify([mappingId, membershipId, runId])} viewerId={viewerId}
                  organizationId={organizationId} targetMappingId={mappingId} employeeMembershipId={membershipId} targetRunId={runId} />
              </div>
            </div>
          ) : null}
          {canViewSection && section === 'identity' && showDomains ? (
            <div ref={domains} className="min-w-0 scroll-mt-24">
              <OrganizationDomains viewerId={viewerId} organizationId={organizationId}
                organizationName={organization.displayName || organization.slug || organizationId} canViewLogin={canViewLogin} />
            </div>
          ) : null}
          {canViewSection && section === 'identity' && !mappingId && !showDomains ? (
            <div className="space-y-8">
              {!showDirectoryOnly ? (
                <OrganizationLoginPolicyCard viewerId={viewerId} organizationId={organizationId} organizationSlug={organization.slug} />
              ) : null}
              {!showDirectoryOnly ? (
                <OrganizationSetupLinksPanel
                  organizationId={organizationId}
                  canManage={permissions?.canManageLoginConnections === true}
                  canManageSecrets={permissions?.canRotateLoginSecrets === true}
                />
              ) : null}
              {!showDirectoryOnly && canViewLogin ? (
                <div ref={loginConnections} className="scroll-mt-24">
                  <OrganizationLoginConnections key={JSON.stringify([search.samlConnection, search.samlPage, search.gatewayConnection, search.gatewayPage])} viewerId={viewerId} organizationId={organizationId}
                    samlConnection={search.samlConnection} samlPage={search.samlPage} samlTrial={search.samlTrial}
                    gatewayConnection={search.gatewayConnection} gatewayPage={search.gatewayPage} gatewayTrial={search.gatewayTrial}
                    canManage={permissions?.canManageLoginConnections === true}
                    canViewAudit={permissions?.canViewAudit === true}
                    canConfigureDirectory={canViewDirectory && permissions?.canManageDirectoryConnections === true}
                    canWriteSecret={permissions?.canRotateLoginSecrets === true} />
                </div>
              ) : null}
              {canViewDirectory && showDirectoryOnly ? (
                <div ref={directorySources} className="scroll-mt-24">
                  <OrganizationDirectoryWorkspace viewerId={viewerId} organizationId={organizationId}
                    organizationName={organization.displayName || organization.slug}
                    canManage={permissions?.canManageDirectoryConnections === true}
                    canPreauthorize={canPreauthorize}
                    canRotateSecret={permissions?.canRotateDirectorySecrets === true}
                    view={showFeishuHistory ? 'runs' : 'sources'}
                    targetSourceId={sourceId}
                    historyLink={(id) =>
                      <Link to={organizationRoute} params={{ organizationId }} search={{ section: 'identity', view: 'feishu-history', sourceId: id }}
                        className={buttonVariants({ variant: 'ghost', size: 'sm' })}>
                        {t('organizations.directoryRuns')}
                      </Link>
                    }
                    backToSourcesLink={
                      <Link to={organizationRoute} params={{ organizationId }} search={{ section: 'identity', view: 'directory', sourceId }}
                        className={buttonVariants({ variant: 'ghost', size: 'sm' })}>
                        <ArrowLeft className="size-4" aria-hidden="true" />
                        {t('organizations.backToDirectorySources')}
                      </Link>
                    } />
                </div>
              ) : null}
            </div>
          ) : null}
        </>
      ) : null}
    </div>
  )
}

function OrganizationMembers({ viewerId, organizationId, organization, page }: OrganizationScope & { organization: OrganizationDetail; page: number }) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const navigate = useNavigate({ from: organizationRoute })
  const [userId, setUserId] = useState('')
  const [role, setRole] = useState<OrganizationRole | ''>('')
  const [editor, setEditor] = useState<MemberEditor | null>(null)
  const [pendingRevoke, setPendingRevoke] = useState<{ id: string; name: string; role: string } | null>(null)
  const editorTrigger = useRef<HTMLButtonElement | null>(null)
  const revokeTrigger = useRef<HTMLButtonElement | null>(null)
  const membersHeading = useRef<HTMLHeadingElement | null>(null)
  const organizationKey = ['organizations', viewerId, 'detail', organizationId] as const
  const members = useQuery({
    queryKey: [...organizationKey, 'members', page],
    queryFn: () => organizationApi.members(organizationId, page, PAGE_SIZE),
    refetchOnWindowFocus: true,
  })
  const memberPage = members.error ? undefined : members.data
  const invalidate = () => queryClient.invalidateQueries({ queryKey: ['organizations', viewerId] })
  const add = useMutation({
    mutationFn: (targetUserId: string) => organizationApi.addMember(organizationId, targetUserId),
    onSuccess: async () => {
      if (page > 0) await navigate({ to: organizationRoute, params: { organizationId }, search: { section: 'members' } })
      await invalidate()
      toast.success(t('organizations.memberAdded'))
      setEditor(null)
    },
  })
  const grant = useMutation({
    mutationFn: ({ targetUserId, role }: { targetUserId: string; role: OrganizationRole }) =>
      organizationApi.grantRole(organizationId, targetUserId, role),
    onSuccess: async () => {
      await invalidate()
      toast.success(t('organizations.roleGranted'))
      setEditor(null)
    },
  })
  const revoke = useMutation({
    mutationFn: (bindingId: string) => organizationApi.revokeRole(organizationId, bindingId),
    onSuccess: async () => {
      await invalidate()
      toast.success(t('organizations.roleRevoked'))
      setPendingRevoke(null)
    },
    onError: (error) => toast.error(t('organizations.failed'), error.message),
  })
  const canManageMembers = !members.error && organization.permissions?.canManageMembers === true
  const canViewRoles = organization.permissions?.canViewRoles === true
  const canManageRoles = !members.error && organization.roles?.includes('ORG_OWNER') === true
  const visibleEditor = editor?.kind === 'add' ? (canManageMembers ? editor : null) : (canManageRoles ? editor : null)
  const isAdding = visibleEditor?.kind === 'add'
  const editorMutation = isAdding ? add : grant
  const editorAction = isAdding ? t('organizations.addMember') : t('organizations.grantRole')
  const openEditor = (next: MemberEditor, trigger: HTMLButtonElement) => {
    editorTrigger.current = trigger
    setUserId('')
    setRole('')
    add.reset()
    grant.reset()
    setEditor(next)
  }

  const restoreFocus = (event: Event, trigger: HTMLButtonElement | null) => {
    event.preventDefault()
    if (trigger?.isConnected) trigger.focus()
    else membersHeading.current?.focus()
  }

  return (
    <div className="space-y-4">
      <Card className="divide-y divide-border/60">
        <div className="flex flex-wrap items-center justify-between gap-3 px-4 py-3.5 sm:px-5">
          <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
            <h2 ref={membersHeading} tabIndex={-1} className="text-base font-semibold">{t('organizations.members')}</h2>
            {memberPage ? <span className="text-xs text-muted-foreground">{t('organizations.memberCount', { count: memberPage.total })}</span> : null}
          </div>
          <div className="flex flex-wrap gap-2">
            <Link to={organizationRoute} params={{ organizationId }} search={{ section: 'employees', fromMembers: true, memberPage: page || undefined }}
              className={buttonVariants({ variant: 'outline', size: 'sm' })}>{t('organizationDirectoryEmployees.title')}</Link>
            {canManageMembers ? (
              <Button aria-haspopup="dialog" onClick={(event) => openEditor({ kind: 'add' }, event.currentTarget)}>
                <UserPlus className="size-4" aria-hidden="true" />
                {t('organizations.addMember')}
              </Button>
            ) : null}
          </div>
        </div>
        {members.isPending ? <p role="status" className="p-5 text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
        {members.error ? (
          <div className="flex flex-wrap items-center gap-3 p-5">
            <p role="alert" className="text-sm text-destructive">{members.error.message}</p>
            <Button size="sm" variant="outline" onClick={() => void members.refetch()}>{t('organizations.retry')}</Button>
          </div>
        ) : null}
        {!members.isPending && !members.error && !memberPage?.items.length ? (
          <p className="p-5 text-sm text-muted-foreground">{t('organizations.noMembers')}</p>
        ) : null}
        {memberPage?.items.length ? (
          <ul className="divide-y divide-border/60">
            {memberPage.items.map((member) => {
              const name = member.displayName || member.userId || t('organizations.unnamedMember')
              const secondaryLabel = member.userId
              const targetUserId = member.userId
              const roles = member.roles ?? []
              const availableRoles = DELEGABLE_ROLES.filter((item) => !roles.some((binding) => binding.role === item))
              return (
                <li key={member.id} className={`grid items-center gap-2.5 px-4 py-3 sm:px-5 lg:gap-4 ${canViewRoles ? 'lg:grid-cols-[minmax(0,1fr)_minmax(0,1.35fr)_auto]' : 'lg:grid-cols-[minmax(0,1fr)_auto]'}`}>
                  <div className="min-w-0">
                    <p className="break-words text-sm font-medium">{name}</p>
                    {secondaryLabel && secondaryLabel !== name ? (
                      <p className="mt-0.5 break-words text-xs text-muted-foreground">{secondaryLabel}</p>
                    ) : null}
                    {member.status && member.status !== 'ACTIVE' ? (
                      <p className="mt-0.5 text-xs text-muted-foreground">{t(`organizations.memberStatus.${member.status}`, { defaultValue: member.status })}</p>
                    ) : null}
                  </div>
                  {canViewRoles ? <div className="flex flex-wrap gap-1.5">
                    {roles.length ? roles.map((binding) => {
                      const roleName = t(`organizations.roles.${binding.role}`)
                      return (
                        <span key={binding.id} className="inline-flex min-h-6 max-w-full items-center gap-0.5 rounded-md border border-border/70 bg-muted/50 px-2 text-xs leading-5">
                          <span className="min-w-0 break-words">{roleName}</span>
                          {canManageRoles && binding.id ? (
                            <Button size="xs" variant="ghost" type="button"
                              className="-mr-1.5 w-6 shrink-0 px-0 text-muted-foreground hover:text-destructive"
                              aria-haspopup="dialog"
                              aria-label={t('organizations.revokeRole', { name, role: roleName })}
                              onClick={(event) => {
                                if (!binding.id) return
                                revokeTrigger.current = event.currentTarget
                                setPendingRevoke({ id: binding.id, name, role: roleName })
                              }}
                            >
                              <X className="size-3" aria-hidden="true" />
                            </Button>
                          ) : null}
                        </span>
                      )
                    }) : <span className="text-xs text-muted-foreground">{t('organizations.noRoles')}</span>}
                  </div> : null}
                  <div className="flex flex-wrap gap-2">
                    {member.id && member.directoryManaged === true ? (
                      <Link to={organizationRoute} params={{ organizationId }}
                        search={{ section: 'employees', membershipId: member.id, fromMembers: true, memberPage: page || undefined }}
                        aria-label={t('organizationDirectoryEmployees.openFor', { name })}
                        className={buttonVariants({ size: 'sm', variant: 'outline' })}>{t('organizationDirectoryEmployees.openEmployee')}</Link>
                    ) : null}
                    {canManageRoles && targetUserId && member.status === 'ACTIVE' && availableRoles.length ? (
                      <Button size="sm" variant="outline"
                        aria-label={t('organizations.grantMemberRole', { name })}
                        aria-haspopup="dialog"
                        onClick={(event) => openEditor({ kind: 'grant', userId: targetUserId, name, availableRoles }, event.currentTarget)}
                      >
                        {t('organizations.grantRole')}
                      </Button>
                    ) : null}
                  </div>
                </li>
              )
            })}
          </ul>
        ) : null}
      </Card>
      {memberPage && (memberPage.total > PAGE_SIZE || page > 0) ? (
        <Pagination page={page} totalPages={Math.max(page + 1, Math.ceil(memberPage.total / PAGE_SIZE))}
          onPageChange={(next) => void navigate({ to: organizationRoute, params: { organizationId }, search: { section: 'members', page: next || undefined } })} />
      ) : null}
      <Dialog open={!!visibleEditor} onOpenChange={(open) => { if (!open && !editorMutation.isPending) setEditor(null) }}>
        <DialogContent hideClose={editorMutation.isPending} onCloseAutoFocus={(event) => restoreFocus(event, editorTrigger.current)}>
          {visibleEditor ? (
            <>
              <DialogHeader className="text-left">
                <DialogTitle>{editorAction}</DialogTitle>
                <DialogDescription className="break-words">
                  {visibleEditor.kind === 'add'
                    ? t('organizations.addMemberHint')
                    : t('organizations.grantDescription', { name: visibleEditor.name })}
                </DialogDescription>
              </DialogHeader>
              <form className="space-y-4" onSubmit={(event) => {
                event.preventDefault()
                if (editorMutation.isPending) return
                if (visibleEditor.kind === 'add' && userId.trim()) add.mutate(userId.trim())
                if (visibleEditor.kind === 'grant' && role) grant.mutate({ targetUserId: visibleEditor.userId, role })
              }}>
                <div className="space-y-2">
                  {visibleEditor.kind === 'add' ? (
                    <>
                      <Label htmlFor="organization-user-id">{t('organizations.userId')}</Label>
                      <Input id="organization-user-id" value={userId} onChange={(event) => setUserId(event.target.value)}
                        aria-invalid={!!add.error} aria-describedby={add.error ? 'organization-editor-error' : undefined}
                        autoComplete="off" disabled={add.isPending} required />
                      <Link to="/settings/profile" className="inline-block text-xs text-muted-foreground underline underline-offset-2 hover:text-foreground">
                        {t('organizations.profileLink')}
                      </Link>
                    </>
                  ) : (
                    <>
                      <Label htmlFor="organization-role">{t('organizations.selectRole')}</Label>
                      <Select value={role} required disabled={grant.isPending} onValueChange={(value) => setRole(value as OrganizationRole)}>
                        <SelectTrigger id="organization-role" aria-invalid={!!grant.error}
                          aria-describedby={grant.error ? 'organization-editor-error' : undefined}>
                          <SelectValue placeholder={t('organizations.selectRole')} />
                        </SelectTrigger>
                        <SelectContent className="max-w-[var(--radix-select-content-available-width)]">
                          {visibleEditor.availableRoles.map((item) => (
                            <SelectItem key={item} value={item}>{t(`organizations.roles.${item}`)}</SelectItem>
                          ))}
                        </SelectContent>
                      </Select>
                    </>
                  )}
                </div>
                {editorMutation.error ? <p id="organization-editor-error" role="alert" className="break-words text-sm text-destructive">{editorMutation.error.message}</p> : null}
                <DialogFooter className="flex-row justify-end pt-1">
                  <Button type="button" variant="outline" disabled={editorMutation.isPending} onClick={() => setEditor(null)}>
                    {t('dialog.cancel')}
                  </Button>
                  <Button type="submit" disabled={editorMutation.isPending || !(isAdding ? userId.trim() : role)}>
                    {editorMutation.isPending ? t('dialog.processing') : editorAction}
                  </Button>
                </DialogFooter>
              </form>
            </>
          ) : null}
        </DialogContent>
      </Dialog>
      <ConfirmDialog open={canManageRoles && !!pendingRevoke} onOpenChange={(open) => { if (!open) setPendingRevoke(null) }}
        title={t('organizations.revokeConfirm')} variant="destructive"
        description={pendingRevoke ? t('organizations.revokeDescription', { name: pendingRevoke.name, role: pendingRevoke.role }) : undefined}
        onCloseAutoFocus={(event) => restoreFocus(event, revokeTrigger.current)}
        onConfirm={async () => {
          if (!pendingRevoke) return
          try {
            await revoke.mutateAsync(pendingRevoke.id)
          } catch { return false }
        }} />
    </div>
  )
}
