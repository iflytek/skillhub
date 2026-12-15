import { Link, useNavigate } from '@tanstack/react-router'
import { ArrowLeft, ArrowRight, Search } from 'lucide-react'
import { useEffect, useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { OrganizationDirectoryEmployeeSummary } from '@/api/client'
import type { OrganizationDetailSearch } from '@/app/router'
import { Pagination } from '@/shared/components/pagination'
import { ApiError } from '@/shared/lib/api-error'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { OrganizationDirectoryEmployeeAccess } from './organization-directory-employee-access'
import { EmployeeBatchEntry } from './organization-ldap-batch'
import { useDirectoryEmployee, useDirectoryEmployees } from './organization-directory-employee-queries'
import { DirectoryReadFailure } from './organization-directory-reconciliation'
import { OrganizationOidcRegistrationDialog } from './organization-oidc-preauthorizations'

const route = '/dashboard/organizations/$organizationId' as const
const labels = 'organizationDirectoryEmployees'
type Scope = { viewerId: string; organizationId: string; organizationName?: string }
type WorkspaceSearch = Pick<OrganizationDetailSearch, 'membershipId' | 'q' | 'page' | 'fromMembers' | 'memberPage' | 'fromList'>
type Props = Scope & {
  search: WorkspaceSearch
  canPreauthorize: boolean
  canViewDirectory: boolean
}

type Registration = { membershipId: string; displayName: string; claimId?: string }

export function OrganizationDirectoryEmployees({ search, ...scope }: Props) {
  const { t } = useTranslation()
  const heading = useRef<HTMLHeadingElement>(null)
  const { membershipId, fromMembers, memberPage, q, page, fromList } = search
  const listSearch = { section: 'employees', fromMembers, memberPage, q, page } as const
  const backToList = !!membershipId && (!fromMembers || fromList)
  const backSearch = backToList ? listSearch : fromMembers ? { section: 'members', page: memberPage } as const : {}
  const backLabel = backToList ? 'backToEmployees' : fromMembers ? 'backToMembers' : 'backToOverview'

  useEffect(() => {
    heading.current?.focus({ preventScroll: true })
    heading.current?.scrollIntoView?.({ block: 'start' })
  }, [membershipId])

  return (
    <section aria-labelledby="directory-employees-heading" className="flex flex-col gap-4">
      <div>
        <Link to={route} params={{ organizationId: scope.organizationId }} search={backSearch}
          className={buttonVariants({ variant: 'ghost', size: 'sm' })}>
          <ArrowLeft className="size-4" aria-hidden="true" />{t(`${labels}.${backLabel}`)}
        </Link>
        <h2 id="directory-employees-heading" ref={heading} tabIndex={-1} className="scroll-mt-24 text-xl font-semibold">
          {t(`${labels}.${membershipId ? 'employee' : 'title'}`)}
        </h2>
      </div>
      {!membershipId && scope.canPreauthorize && scope.canViewDirectory && <EmployeeBatchEntry {...scope} />}
      {membershipId ? (
        <DirectoryEmployee key={membershipId} {...scope} membershipId={membershipId} listSearch={{ ...listSearch, fromList }} />
      ) : <DirectoryEmployeeList {...scope} search={listSearch} />}
    </section>
  )
}

function DirectoryEmployeeList({ viewerId, organizationId, search, canPreauthorize }: Scope & { search: WorkspaceSearch; canPreauthorize: boolean }) {
  const { t } = useTranslation()
  const navigate = useNavigate({ from: route })
  const inputId = useId()
  const searchInput = useRef<HTMLInputElement>(null)
  const page = search.page ?? 0
  const query = search.q ?? ''
  const [searchForm, setSearchForm] = useState({ query, draft: query })
  if (searchForm.query !== query) setSearchForm({ query, draft: query })
  const result = useDirectoryEmployees({ viewerId, organizationId }, page, query)
  const visible = result.isFetchedAfterMount && !result.error ? result.data : undefined
  const items = visible?.items ?? []
  const goToPage = (next: number) => void navigate({ to: route, params: { organizationId }, search: { ...search, section: 'employees', page: next || undefined } })
  const unavailable = result.error instanceof ApiError && result.error.status === 404

  return (
    <div className="flex flex-col gap-3">
      {!unavailable ? <form className="flex flex-wrap items-end gap-2" onSubmit={(event) => {
        event.preventDefault()
        void navigate({ to: route, params: { organizationId }, search: { ...search, section: 'employees', q: searchForm.draft.trim() || undefined, page: undefined } })
      }}>
        <div className="flex w-full max-w-sm flex-col gap-1.5 sm:w-72">
          <Label htmlFor={inputId}>{t(`${labels}.searchName`)}</Label>
          <Input id={inputId} ref={searchInput} type="search" autoComplete="off" maxLength={100} value={searchForm.draft}
            onChange={(event) => setSearchForm({ query, draft: event.target.value })} />
        </div>
        <Button type="submit" variant="outline"><Search className="size-4" aria-hidden="true" />{t(`${labels}.search`)}</Button>
        {query ? <Button type="button" variant="ghost" onClick={() => {
          searchInput.current?.focus()
          void navigate({ to: route, params: { organizationId }, search: { ...search, section: 'employees', q: undefined, page: undefined } })
        }}>{t(`${labels}.clearSearch`)}</Button> : null}
      </form> : null}
      {!visible && !result.error ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
      {result.error ? (
        <EmployeeReadFailure error={result.error} fallback="listFailed" unavailable="unavailable" retry={() => void result.refetch()} />
      ) : null}
      {unavailable && canPreauthorize ? (
        <Link to={route} params={{ organizationId }} search={{ section: 'identity', view: 'first-login' }}
          className={buttonVariants({ variant: 'outline', size: 'sm', className: 'self-start' })}>{t('oidcPreauthorizations.title')}</Link>
      ) : null}
      {visible && !items.length ? <p className="text-sm text-muted-foreground">
        {t(`${labels}.${query ? 'noMatches' : 'empty'}`)}
      </p> : null}
      {items.length ? (
        <Card>
          <ul className="divide-y divide-border">
            {items.map((employee) => employee.membershipId ? (
              <li key={employee.membershipId}>
                <Link to={route} params={{ organizationId }}
                  search={{ ...search, section: 'employees', membershipId: employee.membershipId, fromList: true }}
                  className="grid min-h-14 items-center gap-x-3 gap-y-1 px-4 py-3 hover:bg-accent focus-visible:outline focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring sm:grid-cols-[minmax(0,1fr)_auto_auto]">
                  <span className="min-w-0 break-words text-sm font-medium">{employee.displayName || t(`${labels}.unnamed`)}</span>
                  <span className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
                    {t(`${labels}.sources.${employee.source}`, { defaultValue: t(`${labels}.unknown`) })}
                    <span className="rounded-md border border-border px-2 py-0.5 text-foreground">
                      {t(`organizations.memberStatus.${employee.membershipStatus}`, { defaultValue: t(`${labels}.unknown`) })}
                    </span>
                    <span>{employee.source === 'LDAP' ? t('ldapSync.managed') : t(`${labels}.${identityStatus(employee, canPreauthorize)}`)}</span>
                  </span>
                  <ArrowRight className="hidden size-4 text-muted-foreground sm:block" aria-hidden="true" />
                </Link>
              </li>
            ) : null)}
          </ul>
        </Card>
      ) : null}
      {visible && (result.totalPages > 1 || page > 0) ? (
        <Pagination compact page={page} totalPages={Math.max(page + 1, result.totalPages)} onPageChange={goToPage} />
      ) : null}
    </div>
  )
}

function identityStatus(employee: OrganizationDirectoryEmployeeSummary, canPreauthorize: boolean) {
  if (employee.oidcLinked === true) return 'linked'
  if (canPreauthorize && employee.pendingRegistration) return 'awaitingSignIn'
  if (canPreauthorize && employee.registrationAllowed) return 'readyToRegister'
  if (employee.oidcLinked === false) return 'unlinked'
  return 'unknown'
}

function DirectoryEmployee({ viewerId, organizationId, membershipId, canPreauthorize, canViewDirectory, listSearch }:
  Scope & { membershipId: string; canPreauthorize: boolean; canViewDirectory: boolean; listSearch: WorkspaceSearch }) {
  const { t } = useTranslation()
  const scope = { viewerId, organizationId }
  const result = useDirectoryEmployee(scope, membershipId)
  const [registration, setRegistration] = useState<Registration>()
  const [notice, setNotice] = useState('')
  const trigger = useRef<HTMLButtonElement>(null)
  const heading = useRef<HTMLHeadingElement>(null)
  const employee = !result.error && result.isFetchedAfterMount && result.data?.membershipId === membershipId ? result.data : undefined
  const rejected = result.error instanceof ApiError && [401, 403, 404].includes(result.error.status)
  const pending = canPreauthorize ? employee?.pendingRegistration : undefined
  const canRegister = canPreauthorize && employee?.registrationAllowed === true
  const name = employee?.displayName || t(`${labels}.unnamed`)
  const current = Boolean(employee && registration && (registration.claimId
    ? pending?.claimId === registration.claimId : canRegister && !pending))
  if (registration && (!canPreauthorize || rejected)) setRegistration(undefined)

  return (
    <div className="grid items-start gap-6 xl:grid-cols-[minmax(16rem,1fr)_minmax(0,1.65fr)]">
      <section aria-labelledby="directory-employee-identity" className="min-w-0 rounded-lg border border-border bg-card px-4 py-4 sm:px-5">
        <h3 id="directory-employee-identity" ref={heading} tabIndex={-1} className="text-base font-semibold">{t(`${labels}.identity`)}</h3>
        {!employee && !result.error ? <p role="status" className="mt-3 text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
        {result.error ? <div className="mt-3">
          <EmployeeReadFailure error={result.error} fallback="identityFailed" unavailable="employeeUnavailable" retry={() => void result.refetch()} />
        </div> : null}
        {employee ? (
          <div className="mt-3 flex flex-col gap-4">
            <p className="break-words font-medium">{name}</p>
            <dl className="grid grid-cols-[minmax(0,1fr)_minmax(0,1fr)] gap-x-4 gap-y-2 text-sm">
              <dt className="text-muted-foreground">{t(`${labels}.source`)}</dt>
              <dd className="break-words">{t(`${labels}.sources.${employee.source}`, { defaultValue: t(`${labels}.unknown`) })}</dd>
              <dt className="text-muted-foreground">{t(`${labels}.membership`)}</dt>
              <dd>{t(`organizations.memberStatus.${employee.membershipStatus}`, { defaultValue: t(`${labels}.unknown`) })}</dd>
              <dt className="text-muted-foreground">{t(employee.source === 'LDAP' ? 'ldapSync.oidcAccount' : `${labels}.account`)}</dt>
              <dd>{t(`${labels}.${employee.oidcLinked === true ? 'linked' : employee.oidcLinked === false ? 'unlinked' : 'unknown'}`)}</dd>
              {canPreauthorize ? <>
                <dt className="text-muted-foreground">{t(`${labels}.firstSignIn`)}</dt>
                <dd className="break-words">{t(`${labels}.${pending ? 'awaitingSignIn' : canRegister ? 'readyToRegister' : 'noPendingRegistration'}`)}</dd>
              </> : null}
            </dl>
            <div className="flex flex-wrap gap-2">
              {canPreauthorize && (pending?.claimId || canRegister) ? (
                <Button ref={trigger} size="sm" variant="outline" type="button" aria-haspopup="dialog" disabled={result.isFetching} onClick={() => {
                  setNotice('')
                  setRegistration({ membershipId, displayName: name, claimId: pending?.claimId })
                }}>{t(pending?.claimId ? 'oidcPreauthorizations.withdraw' : 'oidcPreauthorizations.register')}</Button>
              ) : null}
              {canViewDirectory && employee.directoryConnectionId ? (
                <Link to={route} params={{ organizationId }} search={{ section: 'identity', view: 'directory', sourceId: employee.directoryConnectionId }}
                  className={buttonVariants({ variant: 'ghost', size: 'sm' })}>{t(`${labels}.viewSource`)}</Link>
              ) : null}
            </div>
            {notice ? <p role="status" className="text-sm">{notice}</p> : null}
          </div>
        ) : null}
        {registration && canPreauthorize && !rejected ? (
          <OrganizationOidcRegistrationDialog scope={scope} candidate={registration} current={current} checking={result.isFetching}
            onClose={() => setRegistration(undefined)} onSaved={() => {
              setNotice(t(registration.claimId ? 'oidcPreauthorizations.withdrawn' : 'oidcPreauthorizations.saved', { employee: registration.displayName }))
              setRegistration(undefined)
            }} restoreFocus={(event) => {
              event.preventDefault()
              if (trigger.current?.isConnected) trigger.current.focus()
              else heading.current?.focus()
            }} />
        ) : null}
      </section>
      {canViewDirectory && !rejected ? (
        <OrganizationDirectoryEmployeeAccess {...scope} membershipId={membershipId} canViewDirectory={canViewDirectory}
          search={listSearch} />
      ) : null}
    </div>
  )
}

function EmployeeReadFailure({ error, fallback, unavailable, retry }: {
  error: Error; fallback: string; unavailable: string; retry: () => void
}) {
  const { t } = useTranslation()
  if (error instanceof ApiError && [401, 403].includes(error.status)) {
    return <p role="alert" className="text-sm text-destructive">{t('apiError.forbidden')}</p>
  }
  if (error instanceof ApiError && error.status === 404) {
    return <p role="status" className="text-sm text-muted-foreground">{t(`${labels}.${unavailable}`)}</p>
  }
  return <DirectoryReadFailure label={t(`${labels}.${fallback}`)} retry={retry} />
}
