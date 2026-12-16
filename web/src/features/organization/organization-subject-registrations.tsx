import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useId, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationCasRegistrationApi, organizationDingtalkRegistrationApi, organizationFeishuRegistrationApi, organizationGatewayRegistrationApi, workplaceRegistrationApi, type WorkplaceProvider } from '@/api/client'
import { samlRegistrationApi } from '@/api/organization-saml'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Pagination } from '@/shared/components/pagination'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { Textarea } from '@/shared/ui/textarea'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'

const PAGE_SIZE = 20
const NEW_MEMBER = 'new-member'
const MAX_SUBJECT_LENGTH = 1024
const INVALID_SUBJECT = /^[\p{Z}\p{Cf}]|[\p{Z}\p{Cf}]$|[\p{Cc}\p{Cs}]/u

type Scope = { organizationId: string; connectionId: string; viewerId: string }

export function OrganizationSubjectRegistrations({ organizationId, connectionId, viewerId, activeRevisionId, protocol }: Scope & { activeRevisionId?: string; protocol: 'gateway' | 'cas' | 'saml' | 'feishu' | 'dingtalk' | WorkplaceProvider }) {
  const api = protocol === 'gateway' ? organizationGatewayRegistrationApi
    : protocol === 'saml' ? samlRegistrationApi
      : protocol === 'cas' ? organizationCasRegistrationApi
        : protocol === 'feishu' ? organizationFeishuRegistrationApi
          : protocol === 'dingtalk' ? organizationDingtalkRegistrationApi
            : workplaceRegistrationApi(protocol)
  const labels = protocol === 'gateway' ? 'organizationGatewayRegistration'
    : protocol === 'saml' ? 'organizationSamlAdmin.registration'
      : protocol === 'cas' ? 'organizationCasRegistration'
        : protocol === 'feishu' ? 'organizationFeishuRegistration'
          : protocol === 'dingtalk' ? 'organizationDingtalkRegistration'
            : `organizationWorkplace.${protocol}.registration`
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const headingId = useId()
  const heading = useRef<HTMLHeadingElement>(null)
  const revokeTrigger = useRef<HTMLButtonElement>(null)
  const [page, setPage] = useState(0)
  const [revoke, setRevoke] = useState<{ id: string; subject: string }>()
  const [notice, setNotice] = useState<'registered' | 'revoked' | 'revokeError'>()
  const organizationKey = ['organizations', viewerId, 'detail', organizationId] as const
  const queryKey = [...organizationKey, 'login-connections', `${protocol}-registrations`, connectionId] as const
  const list = useQuery({
    queryKey: [...queryKey, 'list', page],
    queryFn: ({ signal }) => api.list(organizationId, connectionId, page, PAGE_SIZE, signal),
    meta: { skipGlobalErrorHandler: true },
  })
  const totalPages = Math.ceil((list.data?.total ?? 0) / PAGE_SIZE)
  const refresh = () => Promise.all([
    queryClient.invalidateQueries({ queryKey }),
    queryClient.invalidateQueries({ queryKey: [...organizationKey, 'members'] }),
    queryClient.invalidateQueries({ queryKey: [...organizationKey, 'directory-employees'] }),
    queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId) }),
  ])

  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-3 border-t border-border pt-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h4 id={headingId} ref={heading} tabIndex={-1} className="text-sm font-semibold">{t(`${labels}.title`)}</h4>
        {activeRevisionId ? (
          <RegistrationDialog api={api} labels={labels} key={activeRevisionId} organizationId={organizationId} connectionId={connectionId}
            revisionId={activeRevisionId} queryKey={queryKey} onRegistered={() => {
              setPage(0)
              setNotice('registered')
              void refresh()
            }} />
        ) : null}
      </div>
      {notice ? (
        <p role={notice === 'revokeError' ? 'alert' : 'status'} className={notice === 'revokeError' ? 'text-sm text-destructive' : 'text-sm text-muted-foreground'}>
          {t(`${labels}.${notice}`)}
        </p>
      ) : null}
      {list.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
      {list.isError ? (
        <div className="flex flex-wrap items-center gap-2">
          <p role="alert" className="text-sm text-destructive">{t('organizationLdapRegistration.listError')}</p>
          <Button variant="outline" size="sm" onClick={() => void list.refetch()}>{t('organizations.retry')}</Button>
        </div>
      ) : null}
      {list.isSuccess && !list.data.items?.length ? <p className="text-sm text-muted-foreground">{t(`${labels}.empty`)}</p> : null}
      {list.isSuccess && !!list.data.items?.length ? (
        <ul className="divide-y divide-border">
          {list.data.items.map(({ id, displayName, membershipId, subject, status }) => (
            <li key={id} className="flex flex-wrap items-center justify-between gap-2 py-2">
              <div className="min-w-0 text-sm">
                <p className="break-words font-medium">{displayName || membershipId || t('organizationDirectoryEmployees.unnamed')}</p>
                {subject ? <p dir="auto" className="whitespace-pre-wrap break-all font-mono text-xs text-muted-foreground">{subject}</p> : null}
                {status ? <p className="text-xs text-muted-foreground">{t(`organizationLdapRegistration.status.${status}`)}</p> : null}
              </div>
              {id && subject && status === 'PENDING' ? (
                <Button variant="outline" size="sm" aria-haspopup="dialog" onClick={(event) => {
                  revokeTrigger.current = event.currentTarget
                  setRevoke({ id, subject })
                  setNotice(undefined)
                }}>{t('organizationLdapRegistration.revoke')}</Button>
              ) : null}
            </li>
          ))}
        </ul>
      ) : null}
      {totalPages > 1 || page > 0 ? (
        <Pagination compact page={page} totalPages={Math.max(totalPages, page + 1)} disabled={list.isFetching} onPageChange={setPage} />
      ) : null}
      {revoke ? (
        <ConfirmDialog open title={t('organizationLdapRegistration.revokeTitle')}
          description={<span className="whitespace-pre-wrap">{t(`${labels}.revokeDescription`, { subject: revoke.subject })}</span>}
          confirmText={t('organizationLdapRegistration.revoke')} variant="destructive" onOpenChange={(open) => { if (!open) setRevoke(undefined) }}
          onCloseAutoFocus={(event) => {
            event.preventDefault()
            if (revokeTrigger.current?.isConnected) revokeTrigger.current.focus()
            else heading.current?.focus()
          }}
          onConfirm={async () => {
            try {
              await api.revoke(organizationId, connectionId, revoke.id)
              setNotice('revoked')
            } catch {
              setNotice('revokeError')
            }
            await refresh()
          }} />
      ) : null}
    </section>
  )
}

function RegistrationDialog({ api, labels, organizationId, connectionId, revisionId, queryKey, onRegistered }: {
  api: typeof organizationCasRegistrationApi
  labels: string
  organizationId: string
  connectionId: string
  revisionId: string
  queryKey: readonly string[]
  onRegistered: () => void
}) {
  const { t } = useTranslation()
  const id = useId()
  const submitted = useRef(false)
  const subjectInput = useRef<HTMLTextAreaElement>(null)
  const [open, setOpen] = useState(false)
  const [page, setPage] = useState(0)
  const [membershipId, setMembershipId] = useState(NEW_MEMBER)
  const [subject, setSubject] = useState('')
  const [displayName, setDisplayName] = useState('')
  const [subjectError, setSubjectError] = useState(false)
  const candidates = useQuery({
    queryKey: [...queryKey, 'candidates', page],
    queryFn: ({ signal }) => api.candidates(organizationId, connectionId, page, PAGE_SIZE, signal),
    enabled: open,
    meta: { skipGlobalErrorHandler: true },
  })
  const candidate = candidates.isSuccess ? candidates.data.items?.find((item) => item.membershipId === membershipId) : undefined
  const totalPages = Math.ceil((candidates.data?.total ?? 0) / PAGE_SIZE)
  const register = useMutation({
    mutationFn: (body: Parameters<typeof organizationCasRegistrationApi.register>[2]) =>
      api.register(organizationId, connectionId, body),
    gcTime: 0,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const manual = membershipId === NEW_MEMBER
  const ready = !!subject && (manual ? !!displayName.trim() : !!candidate)

  function changeOpen(next: boolean) {
    if (submitted.current) return
    setOpen(next)
    if (next) {
      setPage(0)
      setMembershipId(NEW_MEMBER)
      setSubject('')
      setDisplayName('')
      setSubjectError(false)
      register.reset()
    }
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (submitted.current || !ready) return
    if (subject.length > MAX_SUBJECT_LENGTH || INVALID_SUBJECT.test(subject)) {
      setSubjectError(true)
      subjectInput.current?.focus()
      return
    }
    submitted.current = true
    try {
      await register.mutateAsync({ expectedRevisionId: revisionId, subject,
        ...(manual ? { displayName: displayName.trim() } : { membershipId }) })
      setOpen(false)
      onRegistered()
    } catch {
      void candidates.refetch()
    } finally {
      submitted.current = false
    }
  }

  return (
    <Dialog open={open} onOpenChange={changeOpen}>
      <DialogTrigger asChild>
        <Button size="sm" variant="outline" className="h-auto min-h-11 max-w-full whitespace-normal py-2 sm:min-h-7">{t(`${labels}.add`)}</Button>
      </DialogTrigger>
      <DialogContent hideClose className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <DialogHeader>
          <DialogTitle>{t(`${labels}.add`)}</DialogTitle>
          <DialogDescription>{t(`${labels}.description`)}</DialogDescription>
        </DialogHeader>
        <form className="min-w-0 space-y-4" aria-busy={register.isPending} onSubmit={(event) => void submit(event)}>
          <div className="space-y-2">
            <Label htmlFor={`${id}-subject`}>{t(`${labels}.subject`)}</Label>
            <Textarea ref={subjectInput} id={`${id}-subject`} value={subject} className="min-h-0 px-3 py-2" rows={2}
              onChange={(event) => { setSubject(event.target.value); setSubjectError(false) }}
              autoComplete="off" autoCapitalize="none" spellCheck={false} required disabled={register.isPending}
              aria-invalid={subjectError} aria-describedby={subjectError ? `${id}-subject-error` : undefined} />
            {subjectError ? <p id={`${id}-subject-error`} role="alert" className="text-sm text-destructive">{t(`${labels}.subjectError`)}</p> : null}
          </div>
          <div className="space-y-2">
            <Label htmlFor={`${id}-member`}>{t('organizationLdapRegistration.member')}</Label>
            <Select value={membershipId} onValueChange={setMembershipId} disabled={register.isPending}>
              <SelectTrigger id={`${id}-member`}><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectItem value={NEW_MEMBER}>{t('organizationLdapRegistration.newMember')}</SelectItem>
                {candidates.isSuccess ? candidates.data.items?.map(({ membershipId: candidateId, displayName: name }) => candidateId ? (
                  <SelectItem key={candidateId} value={candidateId}>{name || candidateId}</SelectItem>
                ) : null) : null}
              </SelectContent>
            </Select>
            {candidates.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
            {candidates.isError ? (
              <div className="flex flex-wrap items-center gap-2">
                <p role="alert" className="text-sm text-destructive">{t('organizationLdapRegistration.candidatesError')}</p>
                <Button type="button" variant="outline" size="sm" disabled={register.isPending} onClick={() => void candidates.refetch()}>{t('organizations.retry')}</Button>
              </div>
            ) : null}
            {candidates.isSuccess && totalPages === 0 ? <p className="text-sm text-muted-foreground">{t('organizationLdapRegistration.noCandidates')}</p> : null}
            {totalPages > 1 || page > 0 ? (
              <Pagination compact page={page} totalPages={Math.max(totalPages, page + 1)} disabled={register.isPending || candidates.isFetching}
                onPageChange={(next) => { setPage(next); setMembershipId(NEW_MEMBER) }} />
            ) : null}
          </div>
          {manual ? (
            <div className="space-y-2">
              <Label htmlFor={`${id}-name`}>{t(`${labels}.displayName`)}</Label>
              <Input id={`${id}-name`} value={displayName} onChange={(event) => setDisplayName(event.target.value)}
                autoComplete="off" maxLength={128} required disabled={register.isPending} />
            </div>
          ) : null}
          {register.isError ? <p role="alert" className="text-sm text-destructive">{t(`${labels}.registerError`)}</p> : null}
          <DialogFooter className="flex-row flex-wrap justify-end">
            <Button type="button" variant="outline" disabled={register.isPending} onClick={() => changeOpen(false)}>{t('dialog.cancel')}</Button>
            <Button type="submit" disabled={register.isPending || !ready}>
              {t(register.isPending ? 'dialog.processing' : 'organizationLdapRegistration.confirm')}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}