import { useEffect, useMemo, useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { ArrowLeft, CheckCircle2, Copy, Globe2, Link2, ShieldCheck } from 'lucide-react'
import { ApiError, enterpriseSetupApi, type EnterpriseSetupContextResponse, type OrganizationLoginConnection } from '@/api/client'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { withBasePath } from '@/shared/lib/base-path'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

type ProviderKey = 'keycloak' | 'entra' | 'okta' | 'auth0' | 'google' | 'custom'

const PROVIDERS: Array<{ key: ProviderKey; issuer: string }> = [
  { key: 'keycloak', issuer: 'https://idp.example.com/realms/your-realm' },
  { key: 'entra', issuer: 'https://login.microsoftonline.com/<tenant-id>/v2.0' },
  { key: 'okta', issuer: 'https://<your-domain>.okta.com' },
  { key: 'auth0', issuer: 'https://<tenant>.auth0.com/' },
  { key: 'google', issuer: 'https://accounts.google.com' },
  { key: 'custom', issuer: '' },
]

function errorMessage(error: unknown, fallback: string) {
  return error instanceof ApiError && error.message ? error.message : fallback
}

function probeFailureKey(reason?: string) {
  switch (reason) {
    case 'BLOCKED': return 'organizationConnections.probeFailure.blocked'
    case 'TIMEOUT': return 'organizationConnections.probeFailure.timeout'
    case 'UPSTREAM_UNAVAILABLE': return 'organizationConnections.probeFailure.unavailable'
    case 'INVALID_METADATA': return 'organizationConnections.probeFailure.invalidMetadata'
    default: return undefined
  }
}

export function EnterpriseSetupPage() {
  const { token } = useSearch({ from: '/enterprise-setup' })
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [copied, copy] = useCopyToClipboard()
  const [context, setContext] = useState<EnterpriseSetupContextResponse | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [domain, setDomain] = useState('')
  const [challenge, setChallenge] = useState<{ recordName?: string; recordValue?: string } | null>(null)
  const [draft, setDraft] = useState<OrganizationLoginConnection | null>(null)
  const [provider, setProvider] = useState<ProviderKey>('custom')
  const [draftForm, setDraftForm] = useState({ displayName: '', issuer: '', clientId: '' })
  const [metadataUrl, setMetadataUrl] = useState('')
  const [clientSecret, setClientSecret] = useState('')
  const [testResult, setTestResult] = useState<{ success?: boolean; failureReason?: string; requestId?: string } | null>(null)
  const handled = useRef<string | null>(null)
  const translate = useRef(t)
  translate.current = t

  useEffect(() => {
    const key = token ?? ''
    if (handled.current === key) return
    handled.current = key
    let active = true
    setLoading(true)
    setError(null)
    const run = async () => {
      try {
        let result
        try {
          result = token ? await enterpriseSetupApi.redeem(token) : await enterpriseSetupApi.context()
        } catch (failure) {
          if (!token) throw failure
          result = await enterpriseSetupApi.context()
        }
        if (!active) return
        setContext(result)
        if (token) window.history.replaceState({}, '', withBasePath('/enterprise-setup'))
      } catch (failure) {
        if (active) setError(errorMessage(failure, translate.current('enterpriseSetup.invalidDescription')))
      } finally {
        if (active) setLoading(false)
      }
    }
    void run()
    return () => { active = false }
  }, [token])

  const scopes = context?.scopes ?? []
  const domainsEnabled = scopes.includes('DOMAINS')
  const loginVisible = scopes.includes('LOGIN') || scopes.includes('LOGIN_SECRETS')
  const loginCreatable = scopes.includes('LOGIN')
  const directoryVisible = scopes.includes('DIRECTORY') || scopes.includes('DIRECTORY_SECRETS')
  const secretWritable = scopes.includes('LOGIN_SECRETS')
  const domainsQuery = useQuery({
    queryKey: ['enterprise-setup', 'domains'],
    queryFn: ({ signal }) => enterpriseSetupApi.listDomains(signal),
    enabled: Boolean(context && domainsEnabled),
  })
  const createDomain = useMutation({
    mutationFn: () => enterpriseSetupApi.createDomain(domain.trim()),
    onSuccess: (result) => {
      setChallenge({ recordName: result.recordName, recordValue: result.recordValue })
      setDomain('')
      queryClient.invalidateQueries({ queryKey: ['enterprise-setup', 'domains'] })
      toast.success(t('enterpriseSetup.domainCreated'))
    },
  })
  const discoverMetadata = useMutation({
    mutationFn: () => enterpriseSetupApi.discoverOidcMetadata(metadataUrl.trim()),
    onSuccess: (result) => {
      setDraftForm((current) => ({ ...current, issuer: result.issuer }))
      setProvider('custom')
      toast.success(t('enterpriseSetup.metadataImported'))
    },
  })
  const createDraft = useMutation({
    mutationFn: () => enterpriseSetupApi.createOidcConnection(
      draftForm.displayName.trim(), draftForm.issuer.trim(), draftForm.clientId.trim()),
    onSuccess: (result) => {
      setDraft(result)
      toast.success(t('enterpriseSetup.draftCreated'))
    },
  })
  const saveSecret = useMutation({
    mutationFn: () => enterpriseSetupApi.writeOidcSecret(
      draft?.id ?? '', draft?.latestRevision?.id ?? '', clientSecret),
    onSuccess: (result) => {
      setDraft(result)
      setClientSecret('')
      toast.success(t('enterpriseSetup.secretSaved'))
    },
  })
  const probeDraft = useMutation({
    mutationFn: () => enterpriseSetupApi.testOidcRevision(
      draft?.id ?? '', draft?.latestRevision?.id ?? ''),
    onSuccess: (result) => {
      setTestResult({ success: result.success, failureReason: result.failureReason })
    },
  })
  const createDirectoryDraft = useMutation({
    mutationFn: () => enterpriseSetupApi.createDirectoryDraft(),
    onSuccess: async () => {
      setContext(await enterpriseSetupApi.context())
      toast.success(t('enterpriseSetup.directoryDraftCreated'))
    },
  })
  const verifyDomain = useMutation({
    mutationFn: (domainId: string) => enterpriseSetupApi.verifyDomain(domainId),
    onSuccess: (result) => {
      queryClient.invalidateQueries({ queryKey: ['enterprise-setup', 'domains'] })
      toast.success(t(result.status === 'VERIFIED' ? 'enterpriseSetup.verified' : 'enterpriseSetup.verifyPending'))
    },
  })

  const verifiedDomains = domainsQuery.data?.filter((claim) => claim.status === 'VERIFIED').length ?? 0
  const directorySources = context?.overview?.directory?.sources?.length ?? 0
  const handoffSummary = useMemo(() => {
    if (!context) return ''
    const lines = [
      `${t('enterpriseSetup.handoffOrganization')}: ${context.organizationName} (${context.organizationSlug})`,
    ]
    if (domainsEnabled) lines.push(`${t('enterpriseSetup.handoffDomains')}: ${verifiedDomains}`)
    if (loginVisible) {
      const status = draft
        ? testResult?.success ? t('enterpriseSetup.handoffProbeSuccess') : t('enterpriseSetup.handoffProbePending')
        : t('enterpriseSetup.handoffNoConnection')
      lines.push(`${t('enterpriseSetup.handoffConnection')}: ${draft?.displayName ?? '—'} (${status})`)
    }
    if (directoryVisible) lines.push(`${t('enterpriseSetup.handoffDirectory')}: ${directorySources}`)
    lines.push(t('enterpriseSetup.handoffNext'))
    return lines.join('\n')
  }, [context, directorySources, directoryVisible, domainsEnabled, draft, loginVisible, t, testResult?.success, verifiedDomains])

  function changeProvider(next: string) {
    const key = next as ProviderKey
    const previous = PROVIDERS.find((item) => item.key === provider)?.issuer ?? ''
    const nextIssuer = PROVIDERS.find((item) => item.key === key)?.issuer ?? ''
    setProvider(key)
    setDraftForm((current) => ({
      ...current,
      issuer: !current.issuer.trim() || current.issuer === previous ? nextIssuer : current.issuer,
    }))
  }

  if (loading) {
    return (
      <div className="flex min-h-svh items-center justify-center bg-muted/20 p-6">
        <p className="text-sm text-muted-foreground">{t('enterpriseSetup.loading')}</p>
      </div>
    )
  }

  if (!context) {
    return (
      <div className="flex min-h-svh items-center justify-center bg-muted/20 p-6">
        <Card className="w-full max-w-md p-6 text-center">
          <Link2 className="mx-auto size-8 text-muted-foreground" aria-hidden="true" />
          <h1 className="mt-3 text-lg font-semibold">{t('enterpriseSetup.invalidTitle')}</h1>
          <p className="mt-2 text-sm text-muted-foreground">{error || t('enterpriseSetup.invalidDescription')}</p>
          <a className="mt-5 inline-flex h-9 items-center justify-center rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground" href={withBasePath('/login')}>
            {t('enterpriseSetup.backToLogin')}
          </a>
        </Card>
      </div>
    )
  }

  const stepClass = (done: boolean) => `flex items-center gap-2 rounded-lg border px-3 py-2 text-xs font-medium ${done ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-300' : 'border-border bg-background text-muted-foreground'}`
  const stepItems = [
    ...(domainsEnabled ? [{ id: 'setup-step-domains', label: t('enterpriseSetup.stepDomains'), done: verifiedDomains > 0 }] : []),
    ...(loginVisible ? [{ id: 'setup-step-login', label: t('enterpriseSetup.stepLogin'), done: Boolean(draft && testResult?.success) }] : []),
    ...(directoryVisible ? [{ id: 'setup-step-directory', label: t('enterpriseSetup.stepDirectory'), done: directorySources > 0 }] : []),
    { id: 'setup-step-handoff', label: t('enterpriseSetup.stepHandoff'), done: false },
  ]

  return (
    <div className="min-h-svh bg-muted/20">
      <div className="mx-auto flex w-full max-w-5xl flex-col gap-5 px-4 py-8 sm:px-6">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="flex min-w-0 items-start gap-3">
            <span className="grid size-12 shrink-0 place-items-center rounded-xl bg-primary text-lg font-semibold text-primary-foreground">
              {(context.organizationName || '企').trim().slice(0, 1)}
            </span>
            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-2">
                <h1 className="break-words text-2xl font-semibold">{context.organizationName}</h1>
                <span className="rounded-full border border-border bg-background px-2.5 py-0.5 text-xs font-medium">
                  {t('enterpriseSetup.badge')}
                </span>
              </div>
              <p className="mt-1 text-sm text-muted-foreground">{context.organizationSlug}</p>
            </div>
          </div>
          <Button
            type="button"
            variant="outline"
            size="sm"
            onClick={async () => {
              try { await enterpriseSetupApi.logout() } catch { /* clear local view regardless */ }
              window.location.assign(withBasePath('/login'))
            }}
          >
            {t('enterpriseSetup.logout')}
          </Button>
        </div>

        <Card className="p-5">
          <div className="flex flex-wrap items-center gap-3 text-sm">
            <ShieldCheck className="size-4 text-muted-foreground" aria-hidden="true" />
            <span>{t('enterpriseSetup.scopesLabel')}</span>
            {scopes.map((scope) => (
              <span key={scope} className="rounded-full border border-border bg-muted px-2.5 py-0.5 text-xs">
                {t(`organizationSetupLinks.scope.${scope}`, { defaultValue: scope })}
              </span>
            ))}
            <span className="text-xs text-muted-foreground sm:ml-auto">
              {t('enterpriseSetup.expiresAt')}：{context.expiresAt ? new Date(context.expiresAt).toLocaleString() : '—'}
            </span>
          </div>
          <p className="mt-3 text-xs text-muted-foreground">{t('enterpriseSetup.adminHandoff')}</p>
          <nav aria-label={t('enterpriseSetup.stepsTitle')} className="mt-4">
            <p className="mb-2 text-xs font-medium text-muted-foreground">{t('enterpriseSetup.stepsTitle')}</p>
            <ol className="flex flex-wrap gap-2">
              {stepItems.map((step, index) => (
                <li key={step.id}>
                  <a href={`#${step.id}`} className={stepClass(step.done)}>
                    <span className={`grid size-5 place-items-center rounded-full text-[10px] ${step.done ? 'bg-emerald-600 text-white' : 'bg-muted text-muted-foreground'}`}>
                      {step.done ? <CheckCircle2 className="size-3.5" aria-hidden="true" /> : index + 1}
                    </span>
                    {step.label}
                  </a>
                </li>
              ))}
            </ol>
          </nav>
        </Card>

        {domainsEnabled ? (
          <Card id="setup-step-domains" className="scroll-mt-4 p-5">
            <div className="flex items-start gap-2">
              <Globe2 className="mt-0.5 size-4 text-muted-foreground" aria-hidden="true" />
              <div>
                <h2 className="text-base font-semibold">{t('enterpriseSetup.domainsTitle')}</h2>
                <p className="mt-1 text-sm text-muted-foreground">{t('enterpriseSetup.domainsDescription')}</p>
              </div>
            </div>
            <div className="mt-4 flex flex-wrap items-end gap-2">
              <div className="min-w-[220px] flex-1 space-y-1.5">
                <label className="text-sm font-medium" htmlFor="setup-domain">{t('enterpriseSetup.domainPlaceholder')}</label>
                <Input id="setup-domain" value={domain} onChange={(event) => setDomain(event.target.value)} placeholder="example.com" />
              </div>
              <Button type="button" disabled={createDomain.isPending || !domain.trim()} onClick={() => createDomain.mutate()}>
                {t('enterpriseSetup.addDomain')}
              </Button>
            </div>
            {createDomain.isError ? (
              <p className="mt-2 text-sm text-destructive" role="alert">
                {errorMessage(createDomain.error, t('enterpriseSetup.invalidDescription'))}
              </p>
            ) : null}
            {verifyDomain.isError ? (
              <p className="mt-2 text-sm text-destructive" role="alert">
                {errorMessage(verifyDomain.error, t('enterpriseSetup.invalidDescription'))}
              </p>
            ) : null}
            {challenge?.recordName || challenge?.recordValue ? (
              <div className="mt-4 rounded-lg border border-border bg-muted/30 p-3 text-sm">
                <p className="font-medium">{t('enterpriseSetup.challengeTitle')}</p>
                <dl className="mt-2 grid gap-2 text-xs sm:grid-cols-[auto_minmax(0,1fr)_auto] sm:items-center">
                  <dt className="text-muted-foreground">{t('enterpriseSetup.recordName')}</dt>
                  <dd className="break-all font-mono">{challenge.recordName || '—'}</dd>
                  <Button type="button" size="sm" variant="outline" disabled={!challenge.recordName} onClick={() => copy(challenge.recordName ?? '')}>
                    {copied ? t('organizationSetupLinks.copied') : t('organizationSetupLinks.copy')}
                  </Button>
                  <dt className="text-muted-foreground">{t('enterpriseSetup.recordValue')}</dt>
                  <dd className="break-all font-mono">{challenge.recordValue || '—'}</dd>
                  <Button type="button" size="sm" variant="outline" disabled={!challenge.recordValue} onClick={() => copy(challenge.recordValue ?? '')}>
                    {copied ? t('organizationSetupLinks.copied') : t('organizationSetupLinks.copy')}
                  </Button>
                </dl>
              </div>
            ) : null}
            <div className="mt-4 space-y-2">
              {domainsQuery.isLoading ? (
                <p className="text-sm text-muted-foreground">{t('common.loading')}</p>
              ) : domainsQuery.isError ? (
                <p className="text-sm text-destructive" role="alert">
                  {errorMessage(domainsQuery.error, t('enterpriseSetup.invalidDescription'))}
                </p>
              ) : !domainsQuery.data?.length ? (
                <p className="text-sm text-muted-foreground">{t('organizationDomains.empty')}</p>
              ) : (
                <ul className="divide-y divide-border rounded-lg border border-border">
                  {domainsQuery.data.map((claim) => (
                    <li key={claim.id} className="flex flex-wrap items-center justify-between gap-2 p-3 text-sm">
                      <div className="min-w-0">
                        <div className="break-all font-medium">{claim.domain}</div>
                        <div className="mt-0.5 text-xs text-muted-foreground">
                          {t(`organizationDomains.status.${claim.status}`, { defaultValue: claim.status })}
                        </div>
                      </div>
                      {claim.status === 'PENDING' ? (
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          disabled={verifyDomain.isPending}
                          onClick={() => verifyDomain.mutate(claim.id)}
                        >
                          <CheckCircle2 className="size-4" aria-hidden="true" />
                          {t('enterpriseSetup.verify')}
                        </Button>
                      ) : null}
                    </li>
                  ))}
                </ul>
              )}
            </div>
          </Card>
        ) : null}

        {loginVisible ? (
          <Card id="setup-step-login" className="scroll-mt-4 p-5">
            <div className="flex flex-wrap items-start justify-between gap-3">
              <div>
                <h2 className="text-base font-semibold">{t('enterpriseSetup.oidcTitle')}</h2>
                <p className="mt-1 text-sm text-muted-foreground">{t('enterpriseSetup.oidcDescription')}</p>
              </div>
            </div>
            {!draft ? (
              loginCreatable ? (
                <div className="mt-4 space-y-3">
                  <div className="grid gap-3 sm:grid-cols-2">
                    <div className="space-y-1.5">
                      <label className="text-sm font-medium" htmlFor="setup-oidc-provider">{t('enterpriseSetup.providerLabel')}</label>
                      <Select value={provider} onValueChange={changeProvider}>
                        <SelectTrigger id="setup-oidc-provider">
                          <SelectValue placeholder={t('enterpriseSetup.providerPlaceholder')} />
                        </SelectTrigger>
                        <SelectContent>
                          {PROVIDERS.map((item) => (
                            <SelectItem key={item.key} value={item.key}>{t(`enterpriseSetup.providers.${item.key}`)}</SelectItem>
                          ))}
                        </SelectContent>
                      </Select>
                    </div>
                    <div className="space-y-1.5">
                      <label className="text-sm font-medium" htmlFor="setup-oidc-name">{t('enterpriseSetup.displayName')}</label>
                      <Input id="setup-oidc-name" value={draftForm.displayName}
                        onChange={(event) => setDraftForm((current) => ({ ...current, displayName: event.target.value }))}
                        placeholder={t('enterpriseSetup.displayNamePlaceholder')} />
                    </div>
                  </div>
                  <div className="space-y-1.5 rounded-lg border border-border bg-muted/20 p-3">
                    <label className="text-sm font-medium" htmlFor="setup-oidc-metadata">{t('enterpriseSetup.metadataUrl')}</label>
                    <div className="flex flex-wrap gap-2">
                      <Input id="setup-oidc-metadata" value={metadataUrl}
                        onChange={(event) => setMetadataUrl(event.target.value)}
                        placeholder={t('enterpriseSetup.metadataPlaceholder')} className="min-w-[240px] flex-1" />
                      <Button type="button" variant="outline"
                        disabled={discoverMetadata.isPending || !metadataUrl.trim()}
                        onClick={() => discoverMetadata.mutate()}>
                        {t('enterpriseSetup.importMetadata')}
                      </Button>
                    </div>
                    <p className="text-xs text-muted-foreground">{t('enterpriseSetup.metadataHint')}</p>
                    {discoverMetadata.isError ? (
                      <p className="text-sm text-destructive" role="alert">
                        {errorMessage(discoverMetadata.error, t('enterpriseSetup.invalidDescription'))}
                      </p>
                    ) : null}
                  </div>
                  <div className="space-y-1.5">
                    <label className="text-sm font-medium" htmlFor="setup-oidc-issuer">{t('enterpriseSetup.issuer')}</label>
                    <Input id="setup-oidc-issuer" value={draftForm.issuer}
                      onChange={(event) => setDraftForm((current) => ({ ...current, issuer: event.target.value }))}
                      placeholder="https://idp.example.com" />
                    <p className="text-xs text-muted-foreground">{t(`enterpriseSetup.providerHints.${provider}`)}</p>
                  </div>
                  <div className="space-y-1.5">
                    <label className="text-sm font-medium" htmlFor="setup-oidc-client">{t('enterpriseSetup.clientId')}</label>
                    <Input id="setup-oidc-client" value={draftForm.clientId}
                      onChange={(event) => setDraftForm((current) => ({ ...current, clientId: event.target.value }))}
                      placeholder={t('enterpriseSetup.clientIdPlaceholder')} />
                  </div>
                  <div className="rounded-lg border border-border bg-muted/30 p-3 text-xs text-muted-foreground">
                    <p className="font-medium text-foreground">{t('enterpriseSetup.callbackTitle')}</p>
                    <p className="mt-1">{t('enterpriseSetup.callbackPending')}</p>
                  </div>
                  {createDraft.isError ? (
                    <p className="text-sm text-destructive" role="alert">
                      {errorMessage(createDraft.error, t('enterpriseSetup.invalidDescription'))}
                    </p>
                  ) : null}
                  <Button
                    type="button"
                    disabled={createDraft.isPending || !draftForm.displayName.trim() || !draftForm.issuer.trim() || !draftForm.clientId.trim()}
                    onClick={() => createDraft.mutate()}
                  >
                    {t('enterpriseSetup.createDraft')}
                  </Button>
                </div>
              ) : (
                <p role="status" className="mt-4 text-sm text-muted-foreground">{t('enterpriseSetup.secretScopeRequired')}</p>
              )
            ) : (
              <div className="mt-4 space-y-4 text-sm">
                <div className="rounded-lg border border-border bg-muted/30 p-3">
                  <p className="font-medium">{draft.displayName}</p>
                  <p className="mt-1 break-all text-xs text-muted-foreground">
                    {draft.id} · {t('enterpriseSetup.revision')} {draft.latestRevision?.revision ?? '—'}
                  </p>
                </div>
                <div className="rounded-lg border border-border p-3">
                  <p className="font-medium">{t('enterpriseSetup.callbackTitle')}</p>
                  <p className="mt-1 text-xs text-muted-foreground">{t('enterpriseSetup.callbackHint')}</p>
                  <div className="mt-2 flex items-start gap-2">
                    <code className="min-w-0 flex-1 break-all rounded-md border border-border bg-muted/30 px-2.5 py-2 text-xs">
                      {draft.oidcCallbackUrl || t('enterpriseSetup.callbackPending')}
                    </code>
                    <Button type="button" size="sm" variant="outline" disabled={!draft.oidcCallbackUrl}
                      onClick={() => copy(draft.oidcCallbackUrl ?? '')}>
                      <Copy className="size-4" aria-hidden="true" />
                      {t('enterpriseSetup.copyCallback')}
                    </Button>
                  </div>
                </div>
                {secretWritable ? (
                  <div className="space-y-1.5">
                    <label className="text-sm font-medium" htmlFor="setup-oidc-secret">{t('enterpriseSetup.clientSecret')}</label>
                    <div className="flex flex-wrap gap-2">
                      <Input id="setup-oidc-secret" type="password" value={clientSecret}
                        onChange={(event) => setClientSecret(event.target.value)}
                        placeholder={t('enterpriseSetup.secretPlaceholder')} autoComplete="off" className="min-w-[220px] flex-1" />
                      <Button
                        type="button"
                        variant="outline"
                        disabled={saveSecret.isPending || !clientSecret.trim() || !draft.latestRevision?.id}
                        onClick={() => saveSecret.mutate()}
                      >
                        {t('enterpriseSetup.saveSecret')}
                      </Button>
                    </div>
                    <p className="text-xs text-muted-foreground">{t('enterpriseSetup.secretWriteOnly')}</p>
                  </div>
                ) : (
                  <p className="text-xs text-muted-foreground">{t('enterpriseSetup.secretScopeRequired')}</p>
                )}
                <div className="flex flex-wrap items-center gap-2">
                  <Button type="button" disabled={probeDraft.isPending || !draft.latestRevision?.id} onClick={() => probeDraft.mutate()}>
                    {t('enterpriseSetup.probe')}
                  </Button>
                </div>
                {testResult ? (
                  <div role="status" className={testResult.success
                    ? 'rounded-lg border border-emerald-500/30 bg-emerald-500/10 p-3 text-xs text-emerald-800 dark:text-emerald-300'
                    : 'rounded-lg border border-destructive/30 bg-destructive/10 p-3 text-xs text-destructive'}>
                    <p className="font-medium">
                      {testResult.success ? t('enterpriseSetup.probeSuccess') : t('enterpriseSetup.probeFailed')}
                    </p>
                    {!testResult.success && probeFailureKey(testResult.failureReason) ? (
                      <p className="mt-1">{t(probeFailureKey(testResult.failureReason) ?? '')}</p>
                    ) : null}
                  </div>
                ) : null}
                {probeDraft.isError ? (
                  <p className="text-sm text-destructive" role="alert">
                    {errorMessage(probeDraft.error, t('enterpriseSetup.invalidDescription'))}
                  </p>
                ) : null}
                <p className="text-xs text-muted-foreground">{t('enterpriseSetup.waitingActivation')}</p>
              </div>
            )}
            {context.overview?.login?.connections?.length ? (
              <details className="mt-4 rounded-lg border border-border bg-muted/20 p-3 text-sm">
                <summary className="cursor-pointer font-medium">{t('enterpriseSetup.connectionsTitle')}（{context.overview.login.connections.length}）</summary>
                <p className="mt-2 text-xs text-muted-foreground">{t('enterpriseSetup.connectionsDescription')}</p>
                <ul className="mt-2 divide-y divide-border rounded-lg border border-border bg-background">
                  {context.overview.login.connections.map((connection) => (
                    <li key={connection.id} className="flex flex-wrap items-center justify-between gap-2 p-3 text-sm">
                      <span className="break-words font-medium">{connection.displayName}</span>
                      <span className="text-xs text-muted-foreground">
                        {connection.protocol} · {t(`organizationConnections.status.${connection.status}`, { defaultValue: connection.status })}
                      </span>
                    </li>
                  ))}
                </ul>
              </details>
            ) : null}
          </Card>
        ) : null}

        {directoryVisible ? (
          <Card id="setup-step-directory" className="scroll-mt-4 p-5">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h2 className="text-base font-semibold">{t('enterpriseSetup.directoryTitle')}</h2>
                <p className="mt-1 text-sm text-muted-foreground">{t('enterpriseSetup.directoryDescription')}</p>
              </div>
              <Button type="button" size="sm" variant="outline" disabled={createDirectoryDraft.isPending}
                onClick={() => createDirectoryDraft.mutate()}>
                {t('enterpriseSetup.createDirectory')}
              </Button>
            </div>
            {createDirectoryDraft.isError ? (
              <p role="alert" className="mt-2 text-sm text-destructive">
                {errorMessage(createDirectoryDraft.error, t('enterpriseSetup.invalidDescription'))}
              </p>
            ) : null}
            {context.overview?.directory?.sources?.length ? (
              <ul className="mt-3 divide-y divide-border rounded-lg border border-border">
                {context.overview.directory.sources.map((source) => (
                  <li key={source.id} className="flex flex-wrap items-center justify-between gap-2 p-3 text-sm">
                    <span className="font-medium">{source.protocol}</span>
                    <span className="text-xs text-muted-foreground">
                      {t(`organizationDirectoryWorkspace.status.${source.status}`, { defaultValue: source.status })}
                    </span>
                  </li>
                ))}
              </ul>
            ) : (
              <p className="mt-3 text-sm text-muted-foreground">{t('enterpriseSetup.noDirectory')}</p>
            )}
          </Card>
        ) : null}

        <Card id="setup-step-handoff" className="scroll-mt-4 p-5">
          <h2 className="text-base font-semibold">{t('enterpriseSetup.handoffTitle')}</h2>
          <p className="mt-1 text-sm text-muted-foreground">{t('enterpriseSetup.handoffDescription')}</p>
          <pre className="mt-3 whitespace-pre-wrap break-words rounded-lg border border-border bg-muted/30 p-3 text-xs">{handoffSummary}</pre>
          <div className="mt-3 flex flex-wrap items-center gap-2">
            <Button type="button" size="sm" variant="outline" onClick={() => copy(handoffSummary)}>
              <Copy className="size-4" aria-hidden="true" />
              {copied ? t('enterpriseSetup.handoffCopied') : t('enterpriseSetup.copyHandoff')}
            </Button>
            <span className="text-xs text-muted-foreground">{t('enterpriseSetup.handoffNext')}</span>
          </div>
        </Card>

        <a className="inline-flex items-center gap-2 text-sm text-muted-foreground hover:text-foreground" href={withBasePath('/login')}>
          <ArrowLeft className="size-4" aria-hidden="true" />
          {t('enterpriseSetup.backToLogin')}
        </a>
      </div>
    </div>
  )
}
