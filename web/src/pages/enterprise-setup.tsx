import { useEffect, useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { ArrowLeft, CheckCircle2, Globe2, Link2, ShieldCheck } from 'lucide-react'
import { ApiError, enterpriseSetupApi, type EnterpriseSetupContextResponse, type OrganizationLoginConnection } from '@/api/client'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { withBasePath } from '@/shared/lib/base-path'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'

function errorMessage(error: unknown, fallback: string) {
  return error instanceof ApiError && error.message ? error.message : fallback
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
  const [draftForm, setDraftForm] = useState({ displayName: '', issuer: '', clientId: '' })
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
        </Card>

        {scopes.includes('LOGIN') ? (
          <Card className="p-5">
            <h2 className="text-base font-semibold">{t('enterpriseSetup.oidcTitle')}</h2>
            <p className="mt-1 text-sm text-muted-foreground">{t('enterpriseSetup.oidcDescription')}</p>
            {!draft ? (
              <div className="mt-4 space-y-3">
                <div className="grid gap-3 sm:grid-cols-3">
                  <div className="space-y-1.5">
                    <label className="text-sm font-medium" htmlFor="setup-oidc-name">{t('enterpriseSetup.displayName')}</label>
                    <Input id="setup-oidc-name" value={draftForm.displayName}
                      onChange={(event) => setDraftForm((current) => ({ ...current, displayName: event.target.value }))}
                      placeholder={t('enterpriseSetup.displayNamePlaceholder')} />
                  </div>
                  <div className="space-y-1.5 sm:col-span-2">
                    <label className="text-sm font-medium" htmlFor="setup-oidc-issuer">{t('enterpriseSetup.issuer')}</label>
                    <Input id="setup-oidc-issuer" value={draftForm.issuer}
                      onChange={(event) => setDraftForm((current) => ({ ...current, issuer: event.target.value }))}
                      placeholder="https://idp.example.com" />
                  </div>
                </div>
                <div className="space-y-1.5">
                  <label className="text-sm font-medium" htmlFor="setup-oidc-client">{t('enterpriseSetup.clientId')}</label>
                  <Input id="setup-oidc-client" value={draftForm.clientId}
                    onChange={(event) => setDraftForm((current) => ({ ...current, clientId: event.target.value }))}
                    placeholder={t('enterpriseSetup.clientIdPlaceholder')} />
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
              <div className="mt-4 space-y-3 text-sm">
                <div className="rounded-lg border border-border bg-muted/30 p-3">
                  <p className="font-medium">{draft.displayName}</p>
                  <p className="mt-1 break-all text-xs text-muted-foreground">
                    {draft.id} · {t('enterpriseSetup.revision')} {draft.latestRevision?.revision ?? '—'}
                  </p>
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
                  {testResult ? (
                    <span role="status" className={testResult.success ? 'text-xs text-emerald-700 dark:text-emerald-400' : 'text-xs text-destructive'}>
                      {testResult.success ? t('enterpriseSetup.probeSuccess') : t('enterpriseSetup.probeFailed')}
                    </span>
                  ) : null}
                </div>
                {probeDraft.isError ? (
                  <p className="text-sm text-destructive" role="alert">
                    {errorMessage(probeDraft.error, t('enterpriseSetup.invalidDescription'))}
                  </p>
                ) : null}
                <p className="text-xs text-muted-foreground">{t('enterpriseSetup.waitingActivation')}</p>
              </div>
            )}
          </Card>
        ) : null}

        {domainsEnabled ? (
          <Card className="p-5">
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

        {loginVisible || directoryVisible ? <Card className="p-5">
          <h2 className="text-base font-semibold">
            {t(loginVisible ? 'enterpriseSetup.connectionsTitle' : 'enterpriseSetup.directoryTitle')}
          </h2>
          <p className="mt-1 text-sm text-muted-foreground">
            {t(loginVisible ? 'enterpriseSetup.connectionsDescription' : 'enterpriseSetup.directoryDescription')}
          </p>
          <div className="mt-4 space-y-3">
            {loginVisible && context.overview?.login?.connections?.length ? (
              <ul className="divide-y divide-border rounded-lg border border-border">
                {context.overview.login.connections.map((connection) => (
                  <li key={connection.id} className="flex flex-wrap items-center justify-between gap-2 p-3 text-sm">
                    <span className="break-words font-medium">{connection.displayName}</span>
                    <span className="text-xs text-muted-foreground">
                      {connection.protocol} · {t(`organizationConnections.status.${connection.status}`, { defaultValue: connection.status })}
                    </span>
                  </li>
                ))}
              </ul>
            ) : loginVisible ? (
              <p className="text-sm text-muted-foreground">{t('enterpriseSetup.noConnections')}</p>
            ) : null}
            {directoryVisible ? (
              <div>
                <div className="flex flex-wrap items-center justify-between gap-2">
                  {loginVisible ? <h3 className="text-sm font-medium">{t('enterpriseSetup.directoryTitle')}</h3> : <span />}
                  <Button type="button" size="sm" variant="outline" disabled={createDirectoryDraft.isPending}
                    onClick={() => createDirectoryDraft.mutate()}>
                    {t('enterpriseSetup.createDirectory')}
                  </Button>
                </div>
                {createDirectoryDraft.isError ? (
                  <p role="alert" className="text-sm text-destructive">
                    {errorMessage(createDirectoryDraft.error, t('enterpriseSetup.invalidDescription'))}
                  </p>
                ) : null}
                {context.overview?.directory?.sources?.length ? (
                  <p className="mt-1 text-sm text-muted-foreground">
                    {context.overview.directory.sources.map((source) => `${source.protocol} · ${t(`organizationDirectoryWorkspace.status.${source.status}`, { defaultValue: source.status })}`).join(' / ')}
                  </p>
                ) : (
                  <p className="mt-1 text-sm text-muted-foreground">{t('enterpriseSetup.noDirectory')}</p>
                )}
              </div>
            ) : null}
          </div>
        </Card> : null}

        <a className="inline-flex items-center gap-2 text-sm text-muted-foreground hover:text-foreground" href={withBasePath('/login')}>
          <ArrowLeft className="size-4" aria-hidden="true" />
          {t('enterpriseSetup.backToLogin')}
        </a>
      </div>
    </div>
  )
}
