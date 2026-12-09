import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError, organizationApi } from '@/api/client'
import { organizationDomainApi, type DomainChallenge, type DomainClaim } from '@/api/organization-domains'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { normalizeEnterpriseDomain } from '@/shared/lib/enterprise-domain'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { DomainProof } from './organization-domain-proof'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'

type Confirmation = { kind: 'reissue' | 'enable' | 'turnOff' | 'disable'; claim: DomainClaim }
type Action = Confirmation | { kind: 'verify'; claim: DomainClaim } | { kind: 'create'; domain: string; rowId?: string }
type Proof = DomainChallenge & { recordName: string; recordValue: string }
const rowLayout = 'grid min-w-0 grid-cols-1 gap-2 lg:grid-cols-[minmax(0,1.25fr)_minmax(0,1fr)_minmax(0,1fr)_minmax(0,2fr)] lg:items-start lg:gap-4'
const control = 'h-auto min-h-11 max-w-full whitespace-normal py-1 text-start lg:min-h-9 aria-disabled:cursor-wait aria-disabled:opacity-50'
const queryOptions = { retry: false, staleTime: 0, refetchOnMount: 'always', refetchOnWindowFocus: 'always', meta: { skipGlobalErrorHandler: true } } as const
const denied = (error: unknown) => error instanceof ApiError && (error.status === 401 || error.status === 403)
const maxProofDomainLength = 253 - '_skillhub-verification.'.length

export function OrganizationDomains({ viewerId, organizationId, organizationName, canViewLogin }: {
  viewerId: string; organizationId: string; organizationName: string; canViewLogin: boolean
}) {
  const { t, i18n } = useTranslation()
  const client = useQueryClient()
  const listKey = ['organizations', viewerId, 'detail', organizationId, 'domains'] as const
  const overviewKey = onboardingOverviewKey(viewerId, organizationId)
  const list = useQuery({ ...queryOptions, queryKey: listKey, queryFn: ({ signal }) => organizationDomainApi.list(organizationId, signal) })
  const [form, setForm] = useState<string | null>(null)
  const [invalid, setInvalid] = useState(false)
  const [proof, setProof] = useState<Proof>()
  const [confirm, setConfirm] = useState<Confirmation>()
  const [focusId, setFocusId] = useState<string>()
  const [notice, setNotice] = useState('')
  const heading = useRef<HTMLHeadingElement>(null)
  const trigger = useRef<{ button: HTMLButtonElement; claimId: string } | null>(null)
  const cancel = useRef<HTMLButtonElement>(null)
  const submitting = useRef(false)
  const addButton = useRef<HTMLButtonElement>(null)
  const addInput = useRef<HTMLInputElement>(null)
  const rows = list.isFetchedAfterMount && !list.error ? list.data : undefined
  const needsMethods = confirm?.kind === 'enable' || rows?.some((claim) => claim.discoveryEnabled && claim.emailDiscoveryEligible) === true
  const overview = useQuery({ ...queryOptions, queryKey: overviewKey, enabled: needsMethods,
    queryFn: ({ signal }) => organizationApi.onboardingOverview(organizationId, signal) })
  const login = overview.data?.login
  const methods = !overview.error && login && !login.unavailable
    ? (login.connections ?? []).filter((connection) => connection.publiclyAvailable) : undefined
  const previewMethods = overview.fetchStatus === 'idle' ? methods : undefined
  const normalized = form === null ? undefined : normalizeEnterpriseDomain(form)
  const tooLongForProof = normalized && normalized.length > maxProofDomainLength
    && !rows?.some((claim) => claim.domain === normalized && claim.status !== 'DISABLED')

  const mutation = useMutation({
    meta: { skipGlobalErrorHandler: true },
    mutationFn: async (action: Action): Promise<DomainClaim> => {
      if (action.kind === 'create' || action.kind === 'reissue') {
        const result = action.kind === 'create' ? await organizationDomainApi.create(organizationId, action.domain)
          : await organizationDomainApi.reissue(organizationId, action.claim.id, action.claim.version)
        if (result.recordName && result.recordValue) {
          setProof({ ...result, recordName: result.recordName, recordValue: result.recordValue })
          setNotice(t('organizationDomains.proofReady', { domain: result.claim.domain }))
        } else {
          setNotice(t('organizationDomains.existing', { domain: result.claim.domain }))
        }
        // Return only the list projection. The one-time TXT value never enters the mutation cache.
        return result.claim
      }
      if (action.kind === 'verify') return organizationDomainApi.verify(organizationId, action.claim.id)
      if (action.kind === 'disable') return organizationDomainApi.disable(organizationId, action.claim.id)
      return organizationDomainApi.discovery(organizationId, action.claim.id, action.kind === 'enable')
    },
    onSuccess: async (claim, action) => {
      await client.cancelQueries({ queryKey: listKey, exact: true })
      client.setQueryData<DomainClaim[]>(listKey, (old) => {
        if (!old) return old
        if (!old.some((item) => item.id === claim.id)) return [...old, claim]
        return old.map((item) => item.id === claim.id && item.version <= claim.version ? claim : item)
      })
      if (action.kind !== 'create' && action.kind !== 'reissue') {
        setProof((previous) => previous?.claim.id === claim.id ? undefined : previous)
        const outcome = action.kind === 'verify' && claim.discoveryEnabled ? 'enable' : action.kind
        setNotice(t(`organizationDomains.done.${outcome}`, { domain: claim.domain }))
      }
      setFocusId(claim.id)
      setConfirm(undefined)
      if (action.kind === 'create' && !action.rowId) setForm(null)
      void client.invalidateQueries({ queryKey: overviewKey, exact: true })
    },
    onError: (error) => {
      if (error instanceof ApiError && [401, 403, 404, 409].includes(error.status)) {
        void client.invalidateQueries({ queryKey: listKey, exact: true })
      }
    },
    onSettled: () => { submitting.current = false },
  })
  const busy = mutation.isPending
  const noAccess = denied(list.error) || denied(mutation.error)
  const run = (action: Action) => {
    if (submitting.current) return
    submitting.current = true
    setNotice('')
    mutation.mutate(action)
  }
  const ask = (action: Confirmation, button: HTMLButtonElement) => {
    mutation.reset()
    setNotice('')
    trigger.current = { button, claimId: action.claim.id }
    if (action.kind === 'enable') void overview.refetch({ cancelRefetch: false })
    setConfirm(action)
  }
  const rowHeading = (id: string) => document.getElementById(`organization-domain-${id}`)
  useLayoutEffect(() => {
    if (!focusId || confirm) return
    const target = rowHeading(focusId)
    if (target) {
      target.focus()
      setFocusId(undefined)
    }
  }, [focusId, confirm, rows])
  const mutationError = mutation.error ? <p id="organization-domain-action-error" role="alert" className="break-words text-sm text-destructive">{mutation.error.message}</p> : null
  const errorRowId = mutation.variables?.kind === 'create' ? mutation.variables.rowId : mutation.variables?.claim.id
  const formError = mutation.variables?.kind === 'create' && !errorRowId ? mutationError : null
  const timestamp = (value: string) => <time dateTime={value}>{formatLocalDateTime(value, i18n.language)}</time>
  const methodFeedback = overview.isFetching ? <span role="status">{t('organizations.loading')}</span>
    : <span className="flex flex-wrap items-center gap-2"><span role="alert">{t('organizationDomains.methodsFailed')}</span>
      <Button size="sm" variant="outline" className={control} onClick={() => void overview.refetch()}>{t('organizations.retry')}</Button></span>

  return (
    <section aria-labelledby="organization-domains-heading" className="grid min-w-0 grid-cols-1 gap-4 [overflow-wrap:anywhere]">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 id="organization-domains-heading" tabIndex={-1} ref={heading} className="text-xl font-semibold">{t('organizationDomains.title')}</h2>
        {rows && !noAccess && form === null ? <Button ref={addButton} disabled={busy} className={control} onClick={() => {
          mutation.reset(); setNotice(''); setInvalid(false); setForm('')
        }}>{t('organizationDomains.add')}</Button> : null}
      </div>
      {noAccess ? <p role="alert">{t('organizations.noSectionAccess')}</p> : list.error ? (
        <div className="flex flex-wrap items-center gap-3"><p role="alert">{t('organizationDomains.listFailed')}</p>
          <Button variant="outline" className={control} onClick={() => void list.refetch()} disabled={list.isFetching}>{t('organizations.retry')}</Button></div>
      ) : !rows ? <p role="status">{t('organizations.loading')}</p> : <>
        {form !== null ? (
          <form className="grid min-w-0 max-w-xl grid-cols-1 gap-2" onSubmit={(event) => {
            event.preventDefault()
            if (!normalized || tooLongForProof) {
              setInvalid(true)
              addInput.current?.focus()
              return
            }
            run({ kind: 'create', domain: normalized })
          }}>
            <Label htmlFor="organization-domain-input">{t('organizationDomains.domain')}</Label>
            <Input autoFocus autoCapitalize="none" autoComplete="off" spellCheck={false} id="organization-domain-input" ref={addInput}
              value={form} readOnly={busy} className="min-h-11 lg:min-h-9" placeholder="example.com" aria-invalid={invalid || !!formError}
              aria-describedby={`organization-domain-hint${invalid ? ' organization-domain-invalid' : ''}${formError ? ' organization-domain-action-error' : ''}`}
              onChange={(event) => { setForm(event.target.value); setInvalid(false); if (formError) mutation.reset() }} />
            <p id="organization-domain-hint" className="text-sm text-muted-foreground">{t('organizationDomains.inputHint')}</p>
            {normalized ? <p className="break-all text-sm">{t('organizationDomains.normalized', { domain: normalized })}</p> : null}
            {invalid ? <p id="organization-domain-invalid" role="alert" className="text-sm text-destructive">{t(tooLongForProof ? 'organizationDomains.tooLongForProof' : 'organizationDomains.invalid')}</p> : null}
            {formError}
            <div className="flex flex-wrap gap-2"><Button type="submit" aria-disabled={busy} className={control}>{t('organizationDomains.add')}</Button>
              <Button variant="outline" type="button" disabled={busy} className={control} onClick={() => {
                setForm(null); mutation.reset(); requestAnimationFrame(() => addButton.current?.focus())
              }}>{t('dialog.cancel')}</Button></div>
          </form>
        ) : null}
        <p role="status" className="min-w-0 text-sm empty:sr-only">{busy ? t('dialog.processing') : notice}</p>
        {!rows.length ? <Card className="p-4 text-sm text-muted-foreground">{t('organizationDomains.empty')}</Card> : (
          <Card className="min-w-0 divide-y divide-border">
            <div aria-hidden="true" className={`${rowLayout} hidden px-4 py-3 text-sm font-semibold lg:grid`}>
              {(['domain', 'ownership', 'discovery', 'actions'] as const).map((key) => <span key={key}>{t(`organizationDomains.${key}`)}</span>)}
            </div>
            <ul className="min-w-0 divide-y divide-border">
              {rows.map((claim) => {
                const pending = claim.status === 'PENDING'
                const verified = claim.status === 'VERIFIED'
                const canIssueProof = claim.emailDiscoveryEligible && claim.domain.length <= maxProofDomainLength
                const expired = !claim.challengeExpiresAt || Date.parse(claim.challengeExpiresAt) <= Date.now()
                const currentProof = pending && proof?.claim.id === claim.id && proof.claim.version === claim.version ? proof : undefined
                const confirmButton = (kind: Confirmation['kind'], variant: 'default' | 'outline' | 'ghost') => (
                  <Button variant={variant} size="sm" className={control} aria-haspopup="dialog" disabled={busy}
                    onClick={(event) => ask({ kind, claim }, event.currentTarget)}>{t(`organizationDomains.${kind}`)}</Button>
                )
                return <li key={claim.id} className="grid min-w-0 grid-cols-1 gap-3 p-4">
                  <div className={rowLayout}>
                    <h3 id={`organization-domain-${claim.id}`} tabIndex={-1} className="min-w-0 break-all text-sm font-semibold">{claim.domain}</h3>
                    <p className="text-sm"><span className="text-muted-foreground lg:sr-only">{t('organizationDomains.ownership')} · </span>{t(`organizationDomains.status.${claim.status}`)}</p>
                    <p className="text-sm"><span className="text-muted-foreground lg:sr-only">{t('organizationDomains.discovery')} · </span>{t(`organizationDomains.${claim.discoveryEnabled ? 'on' : 'off'}`)}</p>
                    <div className="flex min-w-0 flex-wrap gap-2">
                      {pending && !expired ? <Button size="sm" className={control} aria-disabled={busy} onClick={() => run({ kind: 'verify', claim })}>{t('organizationDomains.verify')}</Button> : null}
                      {currentProof ? <Button size="sm" variant="outline" className={control} disabled={busy} aria-describedby={`domain-handoff-${claim.id}`} onClick={() => { setProof(undefined); setNotice(''); rowHeading(claim.id)?.focus() }}>{t('organizationDomains.later')}</Button> : null}
                      {pending && canIssueProof ? confirmButton('reissue', expired ? 'default' : 'outline') : null}
                      {verified && claim.discoveryEnabled ? confirmButton('turnOff', 'outline') : null}
                      {verified && !claim.discoveryEnabled && claim.emailDiscoveryEligible ? confirmButton('enable', 'default') : null}
                      {claim.status !== 'DISABLED' ? confirmButton('disable', 'ghost') : null}
                      {claim.status === 'DISABLED' && canIssueProof ? <Button size="sm" variant="outline" className={control} aria-disabled={busy} onClick={() => run({ kind: 'create', domain: claim.domain, rowId: claim.id })}>{t('organizationDomains.reclaim')}</Button> : null}
                    </div>
                  </div>
                  {pending && (!expired || canIssueProof) ? <p className="text-sm text-muted-foreground">{expired ? t('organizationDomains.expired') : <>{t('organizationDomains.expires')} {timestamp(claim.challengeExpiresAt!)}</>}</p> : null}
                  {verified && claim.verifiedAt ? <p className="text-sm text-muted-foreground">{t('organizationDomains.verifiedAt')} {timestamp(claim.verifiedAt)}</p> : null}
                  {verified && !claim.emailDiscoveryEligible ? <p className="text-sm text-muted-foreground">{t('organizationDomains.discoveryUnavailable')}</p> : null}
                  {!verified && !canIssueProof ? <p className="text-sm text-muted-foreground">{t(claim.emailDiscoveryEligible ? 'organizationDomains.tooLongForProof' : 'organizationDomains.proofUnavailable')}</p> : null}
                  {currentProof ? <DomainProof key={claim.version} proof={currentProof} /> : null}
                  {claim.discoveryEnabled && claim.emailDiscoveryEligible ? <div className="flex min-w-0 flex-wrap items-center gap-2 text-sm">
                    <Link to="/login" search={{ reason: 'enterpriseDiscovery' }} target="_blank" rel="noopener noreferrer" className={buttonVariants({ variant: 'outline', size: 'sm', className: control })}>
                      {t('organizationDomains.tryDiscovery')}<span className="sr-only"> {t('organizationOnboardingOverview.opensInNewTab')}</span>
                    </Link>
                    {!methods ? methodFeedback : !methods.length ? <><p>{t('organizationDomains.noMethods')}</p>
                      {canViewLogin ? <Link to="/dashboard/organizations/$organizationId" params={{ organizationId }} search={{ section: 'identity', view: 'login' }}
                        className={buttonVariants({ variant: 'link', size: 'sm', className: control })}>{t('organizationConnections.title')}</Link> : null}</> : null}
                  </div> : null}
                  {!confirm && errorRowId === claim.id ? mutationError : null}
                </li>
              })}
            </ul>
          </Card>
        )}
      </>}
      <Dialog open={!!confirm && !!rows && !noAccess} onOpenChange={(open) => { if (!open && !busy) { setConfirm(undefined); mutation.reset() } }}>
        <DialogContent hideClose={busy} onOpenAutoFocus={(event) => { event.preventDefault(); cancel.current?.focus() }} onCloseAutoFocus={(event) => {
          event.preventDefault()
          const origin = trigger.current
          if (origin?.button.isConnected && !origin.button.disabled) origin.button.focus()
          else (origin && rowHeading(origin.claimId) || heading.current)?.focus()
        }}>
          {confirm ? <>
            <DialogHeader className="min-w-0 text-left"><DialogTitle>{t(`organizationDomains.${confirm.kind}`)}</DialogTitle>
              <DialogDescription className="break-words [overflow-wrap:anywhere]">{t(`organizationDomains.confirm.${confirm.kind}`, { domain: confirm.claim.domain, organization: organizationName })}</DialogDescription>
            </DialogHeader>
            {confirm.kind === 'enable' ? <div className="grid gap-2 text-sm">
              <h3 className="font-medium">{t('organizationDomains.publicMethods')}</h3>
              {!previewMethods ? methodFeedback : previewMethods.length ? <ul className="list-inside list-disc break-words">{previewMethods.map((connection) => <li key={connection.id}>{connection.displayName} · {connection.protocol}</li>)}</ul>
                : <p>{t('organizationDomains.noMethods')}</p>}
            </div> : null}
            {mutationError}
            <DialogFooter className="flex-row flex-wrap justify-end">
              <Button type="button" ref={cancel} variant="outline" disabled={busy} className={control} onClick={() => { setConfirm(undefined); mutation.reset() }}>{t('dialog.cancel')}</Button>
              <Button type="button" variant={confirm.kind === 'disable' ? 'destructive' : 'default'} className={control}
                disabled={busy || (confirm.kind === 'enable' && !previewMethods)} onClick={() => run(confirm)}>{busy ? t('dialog.processing') : t(`organizationDomains.${confirm.kind}`)}</Button>
            </DialogFooter>
          </> : null}
        </DialogContent>
      </Dialog>
    </section>
  )
}
