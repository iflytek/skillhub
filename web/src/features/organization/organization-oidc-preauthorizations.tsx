import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'
import { useId, useRef, useState } from 'react'
import type { ClipboardEvent, DragEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationConnectionApi, organizationOidcPreauthorizationApi as api, type OidcPreauthorizationCandidate } from '@/api/client'
import { Pagination } from '@/shared/components/pagination'
import { ApiError } from '@/shared/lib/api-error'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { directoryEmployeeKey, directoryEmployeeListKey } from './organization-directory-employee-queries'
import { DirectoryReadFailure } from './organization-directory-reconciliation'

const PAGE_SIZE = 20
const labels = 'oidcPreauthorizations'
const localErrors = { skipGlobalErrorHandler: true }
type Scope = { viewerId: string; organizationId: string }
type Candidate = OidcPreauthorizationCandidate & { membershipId: string }

function candidateKey({ viewerId, organizationId }: Scope) {
  return ['organizations', viewerId, 'detail', organizationId, 'oidc-preauthorizations'] as const
}

function employeeLabel(candidate: Candidate) {
  return candidate.displayName && candidate.userName && candidate.displayName !== candidate.userName
    ? `${candidate.displayName} (${candidate.userName})`
    : candidate.displayName || candidate.userName || candidate.membershipId
}

export function OrganizationOidcPreauthorizations({ viewerId, organizationId, embedded = false }: Scope & { embedded?: boolean }) {
  const scope = { viewerId, organizationId }
  const { t } = useTranslation()
  const [page, setPage] = useState(0)
  const [editing, setEditing] = useState<Candidate>()
  const [notice, setNotice] = useState('')
  const trigger = useRef<HTMLButtonElement | null>(null)
  const heading = useRef<HTMLHeadingElement>(null)
  const titleId = useId()
  const candidates = useQuery({
    queryKey: [...candidateKey(scope), page],
    queryFn: ({ signal }) => api.candidates(scope.organizationId, page, PAGE_SIZE, signal),
    meta: localErrors, retry: false, staleTime: 0, refetchOnWindowFocus: true,
  })
  const items = candidates.error ? [] : candidates.data?.items ?? []
  const totalPages = Math.ceil((candidates.data?.total ?? 0) / PAGE_SIZE)
  const current = editing && items.find((item) => item.membershipId === editing.membershipId)
  const readFailure = candidates.error instanceof ApiError && candidates.error.status === 404 ? `${labels}.unavailable`
    : candidates.error instanceof ApiError && candidates.error.status === 403 ? 'apiError.forbidden' : `${labels}.listFailed`

  return (
    <section aria-labelledby={titleId} className="space-y-3 pt-4">
      <div className="space-y-1">
        <h2 ref={heading} id={titleId} data-organization-first-login-heading tabIndex={-1} className={embedded ? 'sr-only' : 'scroll-mt-24 text-xl font-semibold'}>{t(`${labels}.title`)}</h2>
        {!embedded ? <p className="text-sm text-muted-foreground">{t(`${labels}.description`)}</p> : null}
      </div>
      {notice ? <p role="status" className="text-sm">{notice}</p> : null}
      {candidates.isPending ? <p role="status" className="text-sm">{t('organizations.loading')}</p> : null}
      {candidates.error ? <DirectoryReadFailure label={t(readFailure)} retry={() => void candidates.refetch()} /> : null}
      {candidates.isSuccess && items.length === 0 ? <p className="text-sm text-muted-foreground">{t(`${labels}.empty`)}</p> : null}
      {items.length > 0 ? <Card><ul className="divide-y divide-border">
        {items.map((item) => {
          const membershipId = item.membershipId
          if (!membershipId) return null
          const candidate = { ...item, membershipId }
          return <li key={membershipId} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
            <div className="min-w-0 space-y-1 break-words">
              <p className="text-sm font-medium">{employeeLabel(candidate)}</p>
              <p className="text-sm text-muted-foreground">{item.claimId
                ? t(`${labels}.registered`, { connection: item.loginConnectionName || item.loginConnectionId }) : t(`${labels}.unregistered`)}</p>
            </div>
            <Button size="sm" variant="outline" aria-haspopup="dialog" onClick={(event) => {
              trigger.current = event.currentTarget
              setNotice('')
              setEditing(candidate)
            }}>{t(item.claimId ? `${labels}.withdraw` : `${labels}.register`)}</Button>
          </li>
        })}
      </ul></Card> : null}
      {totalPages > 1 || page > 0 ? <Pagination compact page={page} totalPages={Math.max(page + 1, totalPages)}
        onPageChange={(next) => { setNotice(''); setPage(next) }} /> : null}
      {editing ? <OrganizationOidcRegistrationDialog scope={scope} candidate={editing}
        current={!!current && current.claimId === editing.claimId} onClose={() => setEditing(undefined)}
        onSaved={() => {
          setNotice(t(editing.claimId ? `${labels}.withdrawn` : `${labels}.saved`, { employee: employeeLabel(editing) }))
          setEditing(undefined)
        }} restoreFocus={(event) => {
          event.preventDefault()
          if (trigger.current?.isConnected) trigger.current.focus()
          else heading.current?.focus()
        }} /> : null}
    </section>
  )
}

export function OrganizationOidcRegistrationDialog({ scope, candidate, current, checking = false, onClose, onSaved, restoreFocus }: {
  scope: Scope; candidate: Candidate; current: boolean; checking?: boolean; onClose: () => void; onSaved: () => void; restoreFocus: (event: Event) => void
}) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [connectionId, setConnectionId] = useState('')
  const [review, setReview] = useState<{ revisionId: string; stale: boolean }>()
  const [subject, setSubject] = useState('')
  const [multilineSubject, setMultilineSubject] = useState(false)
  const formId = useId()
  const title = useRef<HTMLHeadingElement>(null)
  const { organizationId, viewerId } = scope
  const { claimId, membershipId } = candidate
  const connections = useInfiniteQuery({
    queryKey: ['organizations', viewerId, 'detail', organizationId, 'login-connections', 'preauthorization-options'],
    queryFn: ({ pageParam }) => organizationConnectionApi.list(organizationId, pageParam, PAGE_SIZE),
    initialPageParam: 0,
    getNextPageParam: (last, _pages, page) => (page + 1) * PAGE_SIZE < last.total ? page + 1 : undefined,
    enabled: !claimId, retry: false, staleTime: 0, refetchOnWindowFocus: true, meta: localErrors,
  })
  const options = connections.data?.pages.flatMap((result) => result.items.filter((item) =>
    item.id && item.status === 'ACTIVE' && item.adapterKey === 'oidc-standard' && item.activeRevisionId)) ?? []
  const selected = options.find((item) => item.id === connectionId)
  const detail = useQuery({
    queryKey: ['organizations', viewerId, 'detail', organizationId, 'login-connections', 'connection', connectionId],
    queryFn: () => organizationConnectionApi.get(organizationId, connectionId),
    enabled: !!selected, staleTime: 0, retry: false, refetchOnWindowFocus: true, meta: localErrors,
  })
  const connection = detail.error || connections.error ? undefined : detail.data
  const revision = connection?.activeRevision
  const active = selected && connection && connection.id === selected.id && connection.status === 'ACTIVE'
    && revision?.id && revision.id === connection.activeRevisionId && revision.id === selected.activeRevisionId
    && revision.issuer && revision.clientId ? revision : undefined
  const revisionId = active?.id
  if (review && !review.stale && review.revisionId !== active?.id) {
    setReview({ ...review, stale: true })
  }
  const reviewed = review && !review.stale && review.revisionId === revisionId
  const readingConnection = connections.isFetching || detail.isFetching
  function refreshConnection() {
    void connections.refetch()
    if (selected) void detail.refetch()
  }
  const save = useMutation({
    mutationFn: async (target: { claimId: string } | { revisionId: string }) => {
      if ('claimId' in target) await api.withdraw(organizationId, target.claimId)
      else await api.register(organizationId, {
        membershipId, loginConnectionId: connectionId, expectedActiveRevisionId: target.revisionId, subject,
      })
    },
    gcTime: 0, retry: false, meta: localErrors,
    onError: (error) => {
      if (!claimId && error instanceof ApiError && error.status === 409) {
        setReview((previous) => previous && { ...previous, stale: true })
        refreshConnection()
      }
    },
    onSettled: (_, error) => {
      if (error && !(error instanceof ApiError && [401, 403, 404, 409].includes(error.status))) return
      return Promise.all([
        queryClient.invalidateQueries({ queryKey: candidateKey(scope) }),
        queryClient.invalidateQueries({ queryKey: directoryEmployeeKey(scope, membershipId), exact: true }),
        queryClient.invalidateQueries({ queryKey: directoryEmployeeListKey(scope) }),
        queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId), exact: true }),
      ])
    },
  })
  // A single-line input silently removes line breaks during a paste or drop.
  function checkTransferredSubject(event: ClipboardEvent<HTMLInputElement> | DragEvent<HTMLInputElement>) {
    const transfer = 'clipboardData' in event ? event.clipboardData : event.dataTransfer
    const multiline = /[\r\n]/.test(transfer.getData('text/plain'))
    if (multiline) event.preventDefault()
    setMultilineSubject(multiline)
  }
  const invalidSubject = multilineSubject || subject.length > 1024
  const target = claimId ? { claimId } : reviewed && !readingConnection && !invalidSubject && subject.length > 0
    ? { revisionId: review.revisionId } : undefined
  const canSubmit = current && !checking && !save.isPending && !!target
  const action = claimId ? `${labels}.withdraw` : `${labels}.register`
  const error = save.error instanceof ApiError && save.error.status === 403 ? 'apiError.forbidden'
    : save.error instanceof ApiError && save.error.status === 409 ? `${labels}.conflict`
      : claimId ? `${labels}.withdrawFailed` : `${labels}.registerFailed`

  return (
    <Dialog open onOpenChange={(open) => { if (!open && !save.isPending) onClose() }}>
      <DialogContent hideClose={save.isPending} onCloseAutoFocus={restoreFocus}
        onOpenAutoFocus={(event) => { event.preventDefault(); title.current?.focus() }}>
        <DialogHeader>
          <DialogTitle ref={title} tabIndex={-1}>{t(action)}</DialogTitle>
          <DialogDescription className="break-words">{t(claimId ? `${labels}.withdrawFor` : `${labels}.registerFor`, {
            employee: employeeLabel(candidate),
          })}</DialogDescription>
        </DialogHeader>
        {!claimId ? <div className="space-y-2">
          <Label htmlFor={`${formId}-connection`}>{t(`${labels}.connection`)}</Label>
          <Select value={connectionId} disabled={save.isPending || !current || !options.length || !!connections.error}
            onValueChange={(value) => { setConnectionId(value); setReview(undefined); save.reset() }}>
            <SelectTrigger id={`${formId}-connection`}><SelectValue placeholder={t(`${labels}.chooseConnection`)} /></SelectTrigger>
            <SelectContent>{options.map((item) => item.id ? <SelectItem key={item.id} value={item.id}>
              {item.displayName || item.publicHandle || item.id}
            </SelectItem> : null)}</SelectContent>
          </Select>
          {readingConnection ? <p role="status" className="text-sm">{t('organizations.loading')}</p> : null}
          {connections.error ? <DirectoryReadFailure label={t(`${labels}.connectionsFailed`)} retry={() => {
            if (connections.isFetchNextPageError) void connections.fetchNextPage()
            else void connections.refetch()
          }} /> : null}
          {!connections.error && connections.hasNextPage ? <Button type="button" size="sm" variant="outline"
            disabled={connections.isFetching || save.isPending} onClick={() => void connections.fetchNextPage()}>
            {t(`${labels}.moreConnections`)}
          </Button> : null}
          {connections.isSuccess && !connections.hasNextPage && !options.length ? (
            <p className="text-sm text-muted-foreground">{t(`${labels}.noConnections`)}</p>
          ) : null}
          {connectionId && !connections.error && !readingConnection && !active ? (
            <DirectoryReadFailure label={t(`${labels}.revisionUnavailable`)} retry={refreshConnection} />
          ) : null}
          {active && revisionId ? <div className="space-y-2">
            <dl className="grid gap-1 text-sm">
              <dt className="text-muted-foreground">{t('organizationConnections.issuer')}</dt>
              <dd className="break-all">{active.issuer}</dd>
              <dt className="text-muted-foreground">{t('organizationConnections.clientId')}</dt>
              <dd className="break-all">{active.clientId}</dd>
            </dl>
            {review?.stale ? <p role="status" className="text-sm">{t(`${labels}.reviewAgain`)}</p> : null}
            <Button type="button" size="sm" variant="outline" disabled={!current || readingConnection || save.isPending || reviewed}
              onClick={() => { setReview({ revisionId, stale: false }); save.reset() }}>
              {t(reviewed ? `${labels}.reviewed` : `${labels}.confirmRevision`)}
            </Button>
          </div> : null}
        </div> : null}
        <form className="space-y-4" onSubmit={(event) => {
          event.preventDefault()
          if (canSubmit && target) save.mutate(target, { onSuccess: onSaved })
        }}>
          {!claimId ? <div className="space-y-2">
            <Label htmlFor={`${formId}-subject`}>{t(`${labels}.subject`)}</Label>
            <Input id={`${formId}-subject`} type="password" autoComplete="off" spellCheck={false} autoCapitalize="none"
              disabled={save.isPending || !current} required value={subject} aria-invalid={invalidSubject}
              aria-describedby={invalidSubject ? `${formId}-invalid` : `${formId}-hint`}
              onPaste={checkTransferredSubject} onDrop={checkTransferredSubject} onChange={(event) => {
                setMultilineSubject(false)
                setSubject(event.target.value)
                save.reset()
              }} />
            {invalidSubject ? <p id={`${formId}-invalid`} role="alert" className="text-sm text-destructive">{t(`${labels}.invalidSubject`)}</p>
              : <p id={`${formId}-hint`} className="text-xs text-muted-foreground">{t(`${labels}.subjectHint`)}</p>}
          </div> : null}
          {!current || save.error ? <p role="alert" className="text-sm text-destructive">{t(!current ? `${labels}.changed` : error)}</p> : null}
          <DialogFooter className="sm:justify-end">
            <Button type="button" variant="outline" disabled={save.isPending} onClick={onClose}>{t('dialog.cancel')}</Button>
            <Button type="submit" variant={claimId ? 'destructive' : 'default'} disabled={!canSubmit}>
              {t(save.isPending ? 'dialog.processing' : action)}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}
