import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationLdapRegistrationApi } from '@/api/client'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Pagination } from '@/shared/components/pagination'
import { ApiError } from '@/shared/lib/api-error'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectGroup, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'

const PAGE_SIZE = 20
const NEW_MEMBER = 'new-member'
type Scope = { organizationId: string; connectionId: string; viewerId: string }
type RegistrationReview = { attempt: string; loginName: string; displayName?: string; memberName: string }

export function OrganizationLdapRegistrations({ organizationId, connectionId, viewerId, activeRevisionId }: Scope & { activeRevisionId?: string }) {
  const { t } = useTranslation()
  const headingId = useId()
  const heading = useRef<HTMLHeadingElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const queryClient = useQueryClient()
  const [page, setPage] = useState(0)
  const [revoke, setRevoke] = useState<{ id: string; name: string }>()
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const organizationKey = ['organizations', viewerId, 'detail', organizationId] as const
  const queryKey = [...organizationKey, 'login-connections', 'ldap-registrations', connectionId] as const
  const list = useQuery({
    queryKey: [...queryKey, 'list', page],
    queryFn: ({ signal }) => organizationLdapRegistrationApi.list(organizationId, connectionId, page, PAGE_SIZE, signal),
    meta: { skipGlobalErrorHandler: true },
  })
  const totalPages = Math.ceil((list.data?.total ?? 0) / PAGE_SIZE)
  const refresh = () => Promise.all([
    queryClient.invalidateQueries({ queryKey }),
    queryClient.invalidateQueries({ queryKey: [...organizationKey, 'members'] }),
    queryClient.invalidateQueries({ queryKey: [...organizationKey, 'directory-employees'] }),
    queryClient.invalidateQueries({ queryKey: [...organizationKey, 'ldap-directory'] }),
    queryClient.invalidateQueries({ queryKey: [...organizationKey, 'oidc-preauthorizations'] }),
    queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId) }),
  ])

  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-3 border-t border-border pt-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h4 id={headingId} ref={heading} tabIndex={-1}
          className="w-fit max-w-full break-words rounded-sm text-sm font-semibold focus:outline focus:outline-2 focus:outline-offset-2 focus:outline-ring">
          {t('organizationLdapRegistration.title')}
        </h4>
        {activeRevisionId ? (
          <RegistrationDialog key={activeRevisionId} organizationId={organizationId} connectionId={connectionId} queryKey={queryKey} onRegistered={() => {
            setPage(0)
            setError('')
            setNotice('organizationLdapRegistration.registered')
            void refresh()
          }} />
        ) : null}
      </div>
      {notice ? <p role="status" className="text-sm text-muted-foreground">{t(notice)}</p> : null}
      {error ? <p role="alert" className="text-sm text-destructive">{t(error)}</p> : null}
      {list.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
      {list.error ? (
        <div className="flex flex-wrap items-center gap-2">
          <p role="alert" className="text-sm text-destructive">{t('organizationLdapRegistration.listError')}</p>
          <Button variant="outline" size="sm" onClick={() => void list.refetch()}>{t('organizations.retry')}</Button>
        </div>
      ) : null}
      {list.isSuccess && !list.data.items?.length ? <p className="text-sm text-muted-foreground">{t('organizationLdapRegistration.empty')}</p> : null}
      {list.isSuccess && list.data.items?.length ? (
        <ul className="divide-y divide-border">
          {list.data.items.map(({ id, displayName, membershipId, status }) => {
            const name = displayName || membershipId || t('organizationDirectoryEmployees.unnamed')
            return (
              <li key={id} className="flex flex-wrap items-center justify-between gap-2 py-2">
                <div className="min-w-0 text-sm">
                  <p className="break-words font-medium">{name}</p>
                  {status ? <p className="text-xs text-muted-foreground">{t(`organizationLdapRegistration.status.${status}`)}</p> : null}
                </div>
                {id && status === 'PENDING' ? (
                  <Button variant="outline" size="sm" aria-haspopup="dialog" onClick={(event) => {
                    trigger.current = event.currentTarget
                    setRevoke({ id, name })
                    setError('')
                    setNotice('')
                  }}>{t('organizationLdapRegistration.revoke')}</Button>
                ) : null}
              </li>
            )
          })}
        </ul>
      ) : null}
      {totalPages > 1 || page > 0 ? <Pagination compact page={page} totalPages={Math.max(totalPages, page + 1)} disabled={list.isFetching} onPageChange={setPage} /> : null}
      {revoke ? (
        <ConfirmDialog open title={t('organizationLdapRegistration.revokeTitle')} description={t('organizationLdapRegistration.revokeDescription', { name: revoke.name })}
          confirmText={t('organizationLdapRegistration.revoke')} variant="destructive" onOpenChange={(open) => { if (!open) setRevoke(undefined) }}
          onCloseAutoFocus={(event) => {
            event.preventDefault()
            if (trigger.current?.isConnected) trigger.current.focus()
            else heading.current?.focus()
          }}
          onConfirm={async () => {
            try {
              await organizationLdapRegistrationApi.revoke(organizationId, connectionId, revoke.id)
              setNotice('organizationLdapRegistration.revoked')
            } catch {
              setError('organizationLdapRegistration.revokeError')
            }
            await refresh()
          }} />
      ) : null}
    </section>
  )
}

function RegistrationDialog({ organizationId, connectionId, queryKey, onRegistered }: Omit<Scope, 'viewerId'> & {
  queryKey: readonly string[]
  onRegistered: () => void
}) {
  const { t } = useTranslation()
  const [open, onOpenChange] = useState(false)
  const pending = useRef(false)
  return (
    <Dialog open={open} onOpenChange={(next) => { if (!pending.current) onOpenChange(next) }}>
      <DialogTrigger asChild>
        <Button size="sm" variant="outline" className="h-auto min-h-11 max-w-full whitespace-normal py-2 sm:min-h-7">
          {t('organizationLdapRegistration.add')}
        </Button>
      </DialogTrigger>
      <DialogContent hideClose className="max-h-[calc(100dvh-2rem)] grid-cols-1 p-4 sm:p-6">
        <DialogHeader className="text-left">
          <DialogTitle>{t('organizationLdapRegistration.add')}</DialogTitle>
          <DialogDescription className="text-muted-foreground">{t('organizationLdapRegistration.description')}</DialogDescription>
        </DialogHeader>
        {open ? <RegistrationForm organizationId={organizationId} connectionId={connectionId} queryKey={queryKey} pending={pending}
          onClose={() => onOpenChange(false)} onRegistered={onRegistered} /> : null}
      </DialogContent>
    </Dialog>
  )
}

function RegistrationForm({ organizationId, connectionId, queryKey, pending, onClose, onRegistered }: {
  organizationId: string
  connectionId: string
  queryKey: readonly string[]
  pending: { current: boolean }
  onClose: () => void
  onRegistered: () => void
}) {
  const { t } = useTranslation()
  const id = useId()
  const reviewHeading = useRef<HTMLHeadingElement>(null)
  const usernameInput = useRef<HTMLInputElement>(null)
  const hasReviewed = useRef(false)
  const [page, setPage] = useState(0)
  const [username, setUsername] = useState('')
  const [membershipId, setMembershipId] = useState(NEW_MEMBER)
  const [review, setReview] = useState<RegistrationReview>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const candidates = useQuery({
    queryKey: [...queryKey, 'candidates', page],
    queryFn: ({ signal }) => organizationLdapRegistrationApi.candidates(organizationId, connectionId, page, PAGE_SIZE, signal),
    meta: { skipGlobalErrorHandler: true },
  })
  const selected = candidates.isSuccess ? candidates.data.items?.find((candidate) => candidate.membershipId === membershipId) : undefined
  const totalPages = Math.ceil((candidates.data?.total ?? 0) / PAGE_SIZE)
  useEffect(() => {
    if (review) {
      hasReviewed.current = true
      reviewHeading.current?.focus()
    } else if (hasReviewed.current) {
      usernameInput.current?.focus()
    }
  }, [review])

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (pending.current || (!review && (!username.trim() || (membershipId !== NEW_MEMBER && !selected)))) return
    pending.current = true
    setBusy(true)
    setError('')
    try {
      if (review) {
        await organizationLdapRegistrationApi.confirm(organizationId, connectionId, { attempt: review.attempt })
        onRegistered()
        onClose()
      } else {
        const match = await organizationLdapRegistrationApi.lookup(organizationId, connectionId, { username: username.trim(), membershipId: selected?.membershipId })
        if (!match.attempt || !match.loginName) throw new Error()
        setReview({ attempt: match.attempt, loginName: match.loginName, displayName: match.displayName,
          memberName: selected ? selected.displayName || membershipId : t('organizationLdapRegistration.newMember') })
      }
    } catch (failure) {
      if (review) setReview(undefined)
      setError(failure instanceof ApiError && failure.message ? failure.message
        : t(review ? 'organizationLdapRegistration.confirmError' : 'organizationLdapRegistration.lookupError'))
      if (review) void candidates.refetch()
    } finally {
      pending.current = false
      setBusy(false)
    }
  }

  return (
    <div className="flex flex-col gap-4">
      {!review ? (
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={`${id}-membership`}>{t('organizationLdapRegistration.member')}</Label>
          <Select value={membershipId} onValueChange={setMembershipId} disabled={busy}>
            <SelectTrigger id={`${id}-membership`}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectGroup>
                <SelectItem value={NEW_MEMBER}>{t('organizationLdapRegistration.newMember')}</SelectItem>
                {candidates.isSuccess ? candidates.data.items?.map(({ membershipId, displayName }) => membershipId
                  ? <SelectItem key={membershipId} value={membershipId}>{displayName || membershipId}</SelectItem> : null) : null}
              </SelectGroup>
            </SelectContent>
          </Select>
          {candidates.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
          {candidates.error ? (
            <div className="flex flex-wrap items-center gap-2">
              <p role="alert" className="text-sm text-destructive">{t('organizationLdapRegistration.candidatesError')}</p>
              <Button variant="outline" size="sm" disabled={busy} onClick={() => void candidates.refetch()}>{t('organizations.retry')}</Button>
            </div>
          ) : null}
          {candidates.isSuccess && totalPages === 0 ? <p className="text-sm text-muted-foreground">{t('organizationLdapRegistration.noCandidates')}</p> : null}
          {totalPages > 1 || page > 0 ? <Pagination compact disabled={busy || candidates.isFetching} page={page} totalPages={Math.max(totalPages, page + 1)}
            onPageChange={(next) => { setPage(next); setMembershipId(NEW_MEMBER) }} /> : null}
        </div>
      ) : null}
      <form className="flex flex-col gap-4" onSubmit={(event) => void submit(event)} aria-busy={busy}>
        {review ? (
          <div className="flex flex-col gap-2">
            <h3 ref={reviewHeading} tabIndex={-1}
              className="w-fit max-w-full break-words rounded-sm font-medium focus:outline focus:outline-2 focus:outline-offset-2 focus:outline-ring">
              {t('organizationLdapRegistration.review')}
            </h3>
            <dl className="grid gap-x-4 gap-y-1 text-sm sm:grid-cols-[max-content_minmax(0,1fr)]">
              <dt className="text-muted-foreground">{t('login.ldapUsername')}</dt><dd className="break-all">{review.loginName}</dd>
              {review.displayName ? <><dt className="text-muted-foreground">{t('organizationLdapRegistration.displayName')}</dt><dd className="break-words">{review.displayName}</dd></> : null}
              <dt className="text-muted-foreground">{t('organizationLdapRegistration.member')}</dt><dd className="break-words">{review.memberName}</dd>
            </dl>
          </div>
        ) : (
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={`${id}-username`}>{t('login.ldapUsername')}</Label>
            <Input id={`${id}-username`} ref={usernameInput} value={username} onChange={(event) => setUsername(event.target.value)}
              autoComplete="off" required maxLength={512} disabled={busy} />
          </div>
        )}
        {error ? <p role="alert" className="break-words text-sm text-destructive">{error}</p> : null}
        <DialogFooter className="flex-col items-stretch sm:flex-wrap sm:justify-end [&>button]:h-auto [&>button]:min-h-11 [&>button]:whitespace-normal [&>button]:py-2">
          {review ? (
            <Button type="button" variant="outline" disabled={busy} onClick={() => setReview(undefined)}>
              {t('organizationLdapRegistration.backToEdit')}
            </Button>
          ) : null}
          <Button type="button" variant="outline" disabled={busy} onClick={onClose}>{t('dialog.cancel')}</Button>
          <Button type="submit" disabled={busy || (!review && (!username.trim() || (membershipId !== NEW_MEMBER && !selected)))}>
            {t(busy ? 'dialog.processing' : review ? 'organizationLdapRegistration.confirm' : 'organizationLdapRegistration.lookup')}
          </Button>
        </DialogFooter>
      </form>
    </div>
  )
}
