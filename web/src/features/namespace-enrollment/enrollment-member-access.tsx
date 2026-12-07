import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { NamespaceEnrollmentApi, organizationApi } from '@/api/client'
import { Pagination } from '@/shared/components/pagination'
import { Button } from '@/shared/ui/button'
import { DialogFooter } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { EnrollmentGrantList } from './enrollment-history'
import { EnrollmentDialog, EnrollmentError, EnrollmentLoading, ENROLLMENT_META, ENROLLMENT_PAGE_SIZE } from './enrollment-ui'

type MemberAccessProps = {
  actorId: string
  slug: string
  canUsePlatform: boolean
  canUseOrganization: boolean
  canRevoke: boolean
}

type AccessScope = { kind: 'platform' } | { kind: 'organization'; organizationId: string; name: string }

export function EnrollmentMemberAccessButton(props: MemberAccessProps) {
  const { t } = useTranslation()
  const button = useRef<HTMLButtonElement>(null)
  const [open, setOpen] = useState(false)
  return (
    <>
      <Button ref={button} variant="outline" data-testid="enrollment-member-access" onClick={() => setOpen(true)}>
        {t('namespaceEnrollment.memberAccess.button')}
      </Button>
      {open ? <MemberAccessDialog {...props} onClose={() => setOpen(false)} returnFocus={() => button.current?.focus({ preventScroll: true })} /> : null}
    </>
  )
}

function MemberAccessDialog({ actorId, slug, canUsePlatform, canUseOrganization, canRevoke, onClose, returnFocus }: MemberAccessProps & {
  onClose: () => void
  returnFocus: () => void
}) {
  const { t } = useTranslation()
  const accountFieldId = useId()
  const [account, setAccount] = useState('')
  const [userId, setUserId] = useState('')
  const [scope, setScope] = useState<AccessScope | null>(() => canUsePlatform && !canUseOrganization ? { kind: 'platform' } : null)
  const [organizationPage, setOrganizationPage] = useState(0)
  const consultOrganization = canUseOrganization && !scope
  const organizations = useQuery({
    queryKey: ['organizations', actorId, 'list', organizationPage],
    queryFn: () => organizationApi.list(organizationPage, ENROLLMENT_PAGE_SIZE),
    enabled: consultOrganization,
    retry: false,
    meta: ENROLLMENT_META,
  })
  const ownedOrganizations = (organizations.data?.items ?? []).filter((organization) =>
    organization.roles?.includes('ORG_OWNER') && organization.status === 'ACTIVE')
  const scopeAllowed = scope?.kind === 'platform' ? canUsePlatform : canUseOrganization

  return (
    <EnrollmentDialog title={t('namespaceEnrollment.memberAccess.title')}
      description={t('namespaceEnrollment.memberAccess.help', { slug })} onClose={onClose} returnFocus={returnFocus}>
      {scope && scopeAllowed ? (
        <>
          <div className="flex flex-wrap items-start justify-between gap-2">
            <p className="break-words text-sm font-medium">{scope.kind === 'platform' ? t('namespaceEnrollment.memberAccess.platform') : scope.name}</p>
            {canUseOrganization ? <Button variant="outline" size="sm" onClick={() => setScope(null)}>{t('namespaceEnrollment.memberAccess.changeScope')}</Button> : null}
          </div>
          <form className="flex flex-col items-start gap-2" onSubmit={(event) => { event.preventDefault(); setUserId(account.trim()) }}>
            <Label htmlFor={accountFieldId}>{t('namespaceEnrollment.memberAccess.accountId')}</Label>
            <div className="flex w-full flex-wrap items-center gap-2">
              <Input id={accountFieldId} className="min-w-0 flex-1 basis-44" data-testid="enrollment-member-account"
                maxLength={128} value={account} onChange={(event) => setAccount(event.target.value)} />
              <Button type="submit" data-testid="enrollment-member-lookup" disabled={!account.trim()}>{t('namespaceEnrollment.memberAccess.lookup')}</Button>
            </div>
          </form>
          {userId ? <MemberAccessEvidence key={JSON.stringify([scope, userId])}
            actorId={actorId} slug={slug} userId={userId} organizationId={scope.kind === 'organization' ? scope.organizationId : undefined}
            canRevoke={canRevoke} /> : null}
        </>
      ) : (
        <div className="flex flex-col gap-3">
          <p className="text-sm font-medium">{t('namespaceEnrollment.memberAccess.chooseScope')}</p>
          {canUsePlatform ? <Button variant="outline" className="self-start" data-testid="enrollment-member-platform"
            onClick={() => setScope({ kind: 'platform' })}>{t('namespaceEnrollment.memberAccess.platform')}</Button> : null}
          {consultOrganization && organizations.isPending ? <EnrollmentLoading /> : null}
          {consultOrganization && organizations.error ? <EnrollmentError error={organizations.error} onRetry={() => void organizations.refetch()} /> : null}
          {consultOrganization && organizations.isSuccess ? (
            <>
              {ownedOrganizations.length === 0 ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.memberAccess.noOrganizations')}</p> : (
                <ul className="divide-y rounded-lg border">
                  {ownedOrganizations.map((organization) => {
                    const organizationId = organization.id
                    if (!organizationId) return null
                    const name = organization.displayName || organization.slug || organizationId
                    return (
                      <li key={organizationId}>
                        <Button variant="ghost" className="h-auto min-h-9 w-full justify-start whitespace-normal break-all text-left"
                          data-testid={'enrollment-member-organization-' + organizationId}
                          onClick={() => setScope({ kind: 'organization', organizationId, name })}>{name}</Button>
                      </li>
                    )
                  })}
                </ul>
              )}
              <Pagination page={organizationPage} totalPages={Math.ceil((organizations.data.total ?? 0) / ENROLLMENT_PAGE_SIZE)}
                onPageChange={setOrganizationPage} mobileCompact />
            </>
          ) : null}
        </div>
      )}
      <DialogFooter className="items-stretch sm:items-center sm:justify-end">
        <Button variant="outline" onClick={onClose}>{t('namespaceEnrollment.actions.close')}</Button>
      </DialogFooter>
    </EnrollmentDialog>
  )
}

function MemberAccessEvidence({ actorId, slug, userId, organizationId, canRevoke }: {
  actorId: string
  slug: string
  userId: string
  organizationId?: string
  canRevoke: boolean
}) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const api = new NamespaceEnrollmentApi(organizationId)
  const access = useQuery({
    queryKey: ['namespace-enrollment', actorId, organizationId ?? null, 'member-access', slug, userId],
    queryFn: ({ signal }) => api.memberAccess(slug, userId, signal),
    retry: false,
    meta: ENROLLMENT_META,
  })
  async function revoke(grantId: number, policyId: number, policyVersion: number) {
    await api.revoke(policyId, grantId, { version: policyVersion })
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: ['namespace-enrollment', actorId, organizationId ?? null] }),
      queryClient.invalidateQueries({ queryKey: ['namespaces', slug] }),
      queryClient.invalidateQueries({ queryKey: ['namespaces', 'my'] }),
    ])
  }
  if (access.isPending) return <EnrollmentLoading />
  if (access.error) return <EnrollmentError error={access.error} onRetry={() => void access.refetch()} />
  return (
    <div className="flex min-w-0 flex-col gap-3" data-testid="enrollment-member-evidence">
      <dl className="grid grid-cols-[minmax(0,1fr)_auto] gap-x-3 gap-y-1 rounded-lg border px-3 py-2 text-sm">
        <dt>{t('namespaceEnrollment.accessSource.MANUAL')}</dt><dd>{roleLabel(access.data.manualRole)}</dd>
        <dt>{t('namespaceEnrollment.accessSource.DIRECTORY')}</dt><dd>{roleLabel(access.data.directoryRole)}</dd>
      </dl>
      <h3 className="text-sm font-semibold">{t('namespaceEnrollment.accessSource.DEFAULT_ENROLLMENT')}</h3>
      <EnrollmentGrantList grants={access.data.grants ?? []} targetName={() => slug} revoke={canRevoke ? revoke : undefined} />
    </div>
  )

  function roleLabel(role?: string | null) {
    switch (role) {
      case 'OWNER': return t('members.roleOwner')
      case 'ADMIN': return t('members.roleAdmin')
      case 'MEMBER': return t('members.roleMember')
      default: return t('namespaceEnrollment.memberAccess.noRole')
    }
  }
}
