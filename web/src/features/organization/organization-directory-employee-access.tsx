import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import type { OrganizationDirectoryEmployeeAccess as Access } from '@/api/client'
import type { OrganizationDetailSearch } from '@/app/router'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { ApiError } from '@/shared/lib/api-error'
import { buttonVariants } from '@/shared/ui/button'
import { useDirectoryEmployeeAccess } from './organization-directory-employee-queries'
import { DirectoryReadFailure } from './organization-directory-reconciliation'

const labels = 'organizationDirectoryEmployees'
type NamespaceAccess = NonNullable<Access['namespaces']>[number]
type Context = {
  organizationId: string
  membershipId: string
  canViewDirectory: boolean
  search: Pick<OrganizationDetailSearch, 'fromMembers' | 'memberPage' | 'page' | 'q' | 'fromList'>
}

export function OrganizationDirectoryEmployeeAccess({ viewerId, ...context }: Context & { viewerId: string }) {
  const { t } = useTranslation()
  const { organizationId, membershipId } = context
  const result = useDirectoryEmployeeAccess({ viewerId, organizationId }, membershipId)
  const visible = result.isFetchedAfterMount && !result.error ? result.data : undefined
  const retry = () => void result.refetch()
  const denied = result.error instanceof ApiError && [401, 403].includes(result.error.status)
  const unavailable = result.error instanceof ApiError && result.error.status === 404

  return (
    <section aria-labelledby="directory-employee-access" className="flex min-w-0 flex-col gap-4 rounded-lg border border-border bg-card px-4 py-4 sm:px-5">
      <h3 id="directory-employee-access" className="text-base font-semibold">{t(`${labels}.access`)}</h3>
      {!visible && !result.error ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
      {denied ? <p role="alert" className="text-sm text-destructive">{t('apiError.forbidden')}</p> : null}
      {unavailable ? <p role="status" className="text-sm text-muted-foreground">{t(`${labels}.accessUnavailable`)}</p> : null}
      {result.error && !denied && !unavailable ? <DirectoryReadFailure label={t(`${labels}.accessFailed`)} retry={retry} /> : null}
      {visible ? <>
        <section aria-labelledby="directory-employee-groups" className="flex flex-col gap-2">
          <h4 id="directory-employee-groups" className="text-sm font-medium">{t(`${labels}.groups`)}</h4>
          {visible.groupsUnavailable ? <DirectoryReadFailure label={t(`${labels}.groupsFailed`)} retry={retry} /> : visible.groups?.length ? (
            <ul className="flex flex-wrap gap-2 text-sm">
              {visible.groups.map((group) => (
                <li key={group.id} className="min-w-0 max-w-full break-words rounded-md border border-border px-2 py-1">
                  {group.displayName || t(`${labels}.unnamedGroup`)}
                  {group.source ? <span className="text-muted-foreground">{' · '}{t(`${labels}.sources.${group.source}`, { defaultValue: t(`${labels}.unknown`) })}</span> : null}
                </li>
              ))}
            </ul>
          ) : <p className="text-sm text-muted-foreground">{t(`${labels}.noGroups`)}</p>}
        </section>
        <section aria-labelledby="directory-employee-namespaces" className="flex flex-col gap-2 border-t border-border pt-4">
          <h4 id="directory-employee-namespaces" className="text-sm font-medium">{t(`${labels}.namespaces`)}</h4>
          {visible.namespacesUnavailable ? <DirectoryReadFailure label={t(`${labels}.namespacesFailed`)} retry={retry} /> : visible.namespaces?.length ? (
            <ul className="divide-y divide-border">
              {visible.namespaces.map((namespace) => namespace.namespaceSlug ? (
                <NamespaceProvenance key={namespace.namespaceSlug} item={namespace} slug={namespace.namespaceSlug} {...context} />
              ) : null)}
            </ul>
          ) : <p className="text-sm text-muted-foreground">{t(`${labels}.noNamespaces`)}</p>}
        </section>
      </> : null}
    </section>
  )
}

function NamespaceProvenance({ item, slug, organizationId, membershipId, canViewDirectory, search }:
  Context & { item: NamespaceAccess; slug: string }) {
  const { t, i18n } = useTranslation()
  const role = (value?: string | null) => value
    ? t(`namespaceEntitlements.roles.${value}`, { defaultValue: t(`${labels}.unknown`) }) : t(`${labels}.noRole`)

  return (
    <li className="flex flex-col gap-3 py-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h5 className="min-w-0 break-words text-sm font-medium">{item.namespaceDisplayName || slug}</h5>
        {item.canManageOwnership === true ? (
          <Link to="/dashboard/namespaces/$slug/members" params={{ slug }} search={{ view: 'ownership-remediation' }}
            className={buttonVariants({ variant: 'ghost', size: 'sm' })}>{t(`${labels}.ownership`)}</Link>
        ) : null}
      </div>
      <dl className="grid grid-cols-[minmax(0,1fr)_minmax(0,1fr)] gap-x-4 gap-y-2 text-sm">
        <dt className="text-muted-foreground">{t(`${labels}.effectiveRole`)}</dt>
        <dd>{role(item.effectiveRole)}</dd>
        <dt className="text-muted-foreground">{t(`${labels}.manualRole`)}</dt>
        <dd>{role(item.manualRole)}</dd>
      </dl>
      {item.directory?.length ? (
        <ul className="divide-y divide-border rounded-md border border-border">
          {item.directory.map((mapping) => {
            const grant = mapping.grantStatus ? t(`${labels}.grants.${mapping.grantStatus}`, { defaultValue: t(`${labels}.unknown`) })
              : t(`${labels}.${mapping.firstLoginApprovalPending ? 'approvedPendingFirstLogin' : 'noGrant'}`)
            const group = mapping.groupDisplayName || t(`${labels}.unnamedGroup`)
            const status = t(`namespaceEntitlements.mappingStatus.${mapping.mappingStatus}`, { defaultValue: t(`${labels}.unknown`) })
            return (
              <li key={mapping.mappingId} className="flex flex-col gap-2 px-3 py-3 text-sm">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0 break-words">
                    <p className="font-medium">{group}</p>
                    <p className="text-muted-foreground">{t(`${labels}.mappingRole`, { role: role(mapping.role), status })}</p>
                  </div>
                  {canViewDirectory && mapping.mappingId ? (
                    <div className="flex flex-wrap gap-2">
                      <Link to="/dashboard/organizations/$organizationId" params={{ organizationId }}
                        search={{ ...search, section: 'identity', view: 'entitlements', mappingId: mapping.mappingId, membershipId }}
                        aria-label={t(`${labels}.openMappingFor`, { group, namespace: item.namespaceDisplayName || slug })}
                        className={buttonVariants({ variant: 'outline', size: 'sm' })}>{t(`${labels}.openMapping`)}</Link>
                      {mapping.latestRunId ? (
                        <Link to="/dashboard/organizations/$organizationId" params={{ organizationId }}
                          search={{ ...search, section: 'identity', view: 'entitlements', mappingId: mapping.mappingId, membershipId, runId: mapping.latestRunId }}
                          className={buttonVariants({ variant: 'ghost', size: 'sm' })}>{t('namespaceEntitlements.history')}</Link>
                      ) : null}
                    </div>
                  ) : null}
                </div>
                <dl className="grid grid-cols-[minmax(0,1fr)_minmax(0,1fr)] gap-x-4 gap-y-2">
                  <dt className="text-muted-foreground">{t(`${labels}.currentMembership`)}</dt>
                  <dd>{t(`${labels}.${mapping.currentGroupMember === true ? 'inGroup' : mapping.currentGroupMember === false ? 'outOfGroup' : 'unknown'}`)}</dd>
                  <dt className="text-muted-foreground">{t(`${labels}.directoryGrantStatus`)}</dt>
                  <dd className="break-words">{mapping.grantedRole ? `${grant} · ${role(mapping.grantedRole)}` : grant}</dd>
                  {mapping.latestRunStatus ? <>
                    <dt className="text-muted-foreground">{t(`${labels}.latestRun`)}</dt>
                    <dd>{t(`namespaceEntitlements.runStatus.${mapping.latestRunStatus}`, { defaultValue: t(`${labels}.unknown`) })}</dd>
                  </> : null}
                  {mapping.lastAppliedAt ? <>
                    <dt className="text-muted-foreground">{t('organizationOnboardingOverview.lastApplied')}</dt>
                    <dd><time dateTime={mapping.lastAppliedAt}>{formatLocalDateTime(mapping.lastAppliedAt, i18n.language)}</time></dd>
                  </> : null}
                  {mapping.previewExpired || mapping.pendingAction ? <>
                    <dt className="text-muted-foreground">{t(`${labels}.previewImpact`)}</dt>
                    <dd>{mapping.previewExpired ? t(`${labels}.previewExpired`) : t(`namespaceEntitlements.change.${mapping.pendingAction}`, { defaultValue: t(`${labels}.unknown`) })}</dd>
                  </> : null}
                </dl>
              </li>
            )
          })}
        </ul>
      ) : null}
    </li>
  )
}
