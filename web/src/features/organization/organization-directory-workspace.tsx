import { KeyRound, Network, Plus, UsersRound } from 'lucide-react'
import { hasSourceId, useLdapIndex } from './organization-ldap-queries'
import { LdapEditor } from './organization-ldap-settings'
import { LdapDirectorySource } from './organization-ldap-directory'
import { LdapError } from './organization-ldap-selection'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'
import { useEffect, useId, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { organizationDirectoryConnectionApi as scimApi, organizationDirectoryReconciliationApi as feishuApi } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import {
  OrganizationDirectoryConnections,
  ScimCredentialFields,
  scimConnectionsKey,
  updateScimConnection,
  type ScimCredentials,
} from './organization-directory-connections'
import {
  DirectoryReadFailure,
  OrganizationDirectoryReconciliation,
  OrganizationDirectoryRunHistory,
  feishuDirectoryKey,
  safeDirectoryMessage,
} from './organization-directory-reconciliation'
import { NamespaceEnrollment } from '@/features/namespace-enrollment/namespace-enrollment'
import { OrganizationNamespaceEntitlements } from './organization-namespace-entitlements'

type Props = {
  viewerId: string
  organizationId: string
  organizationName?: string
  canManage: boolean
  canPreauthorize?: boolean
  canRotateSecret: boolean
  canManageEnrollment?: boolean
  subview?: 'sources' | 'entitlements'
  view: 'sources' | 'runs'
  targetSourceId?: string
  historyLink: ReactNode | ((sourceId: string) => ReactNode)
  backToSourcesLink: ReactNode
  sourcesLink?: ReactNode
  entitlementsLink?: ReactNode
}

type AddStep = 'choose' | 'feishu' | 'scim' | 'ldap'

const labels = 'organizationDirectoryWorkspace'
const feishuLabels = 'organizationDirectoryReconciliation'
const scimLabels = 'organizationDirectoryConnections'

export function OrganizationDirectoryWorkspace(props: Props) {
  return <DirectoryWorkspace key={JSON.stringify([
    props.viewerId, props.organizationId, props.canManage, props.canRotateSecret, props.view, props.subview,
  ])} {...props} />
}

function DirectoryWorkspace({ viewerId, organizationId, organizationName, canManage, canRotateSecret, canManageEnrollment = false, subview = 'sources', view, targetSourceId, historyLink, backToSourcesLink, sourcesLink = null, entitlementsLink = null }: Props) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const trigger = useRef<HTMLButtonElement>(null)
  const heading = useRef<HTMLHeadingElement>(null)
  const setupHeading = useRef<HTMLHeadingElement>(null)
  const groupIdInput = useId()
  const [step, setStep] = useState<AddStep>()
  const [groupId, setGroupId] = useState('')
  const [credentials, setCredentials] = useState<ScimCredentials>()
  const [scimCreated, setScimCreated] = useState(false)
  const [ldapBusy, setLdapBusy] = useState(false)
  const [created, setCreated] = useState<string>()
  const [mappingSource, setMappingSource] = useState<string>()
  const scope = { viewerId, organizationId, organizationName }
  const ldap = useLdapIndex(scope, view === 'sources')
  const directory = ldap.index
  const ldapSources = directory?.sources?.filter(hasSourceId) ?? []
  const templates = ldap.index?.templates ?? []
  const canAddLdap = canManage && ldap.index?.enabled && ldap.index.canManage && templates.length > 0
  const feishuKey = feishuDirectoryKey(viewerId, organizationId)
  const feishu = useQuery({
    queryKey: feishuKey,
    queryFn: () => feishuApi.list(organizationId),
    refetchOnWindowFocus: true,
    refetchInterval: 60_000,
    meta: { skipGlobalErrorHandler: true },
  })
  const scim = useQuery({
    queryKey: scimConnectionsKey(viewerId, organizationId),
    queryFn: async () => (await scimApi.list(organizationId)).map((item) => {
      const connection = { ...item }
      delete connection.bootstrapToken
      return connection
    }),
    enabled: view === 'sources',
    refetchOnWindowFocus: true,
    meta: { skipGlobalErrorHandler: true },
  })
  const enabled = !feishu.error && feishu.data?.enabled === true
  const sources = feishu.error ? [] : feishu.data?.sources ?? []
  const profiles = feishu.error || !canManage ? [] : feishu.data?.profiles ?? []
  const historySources = targetSourceId ? sources.filter((source) => source.id === targetSourceId) : sources
  const scimConnections = scim.error ? [] : scim.data ?? []
  const canAddFeishu = canManage && enabled && !sources.some((source) => !source.protocol || source.protocol === 'FEISHU')
  const canAddScim = canManage && !scim.isPending && !scim.error
  const targetReady = !!targetSourceId && [...sources, ...scimConnections, ...ldapSources].some((source) => source.id === targetSourceId)
  const waitingForSource = feishu.isPending || (view === 'sources' && (scim.isPending || ldap.isPending))

  useEffect(() => {
    if (!targetSourceId || waitingForSource) return
    const target = targetReady ? document.getElementById(`organization-directory-source-${targetSourceId}`) : heading.current
    target?.scrollIntoView?.({ block: 'start' })
    target?.focus({ preventScroll: true })
  }, [targetSourceId, targetReady, waitingForSource])

  const createFeishu = useMutation({
    meta: { skipGlobalErrorHandler: true },
    mutationFn: (selection: { groupId: string } | { profile: string }) => 'profile' in selection
      ? feishuApi.createProfile(organizationId, selection.profile) : feishuApi.create(organizationId, selection.groupId),
    onSuccess: async () => {
      setStep(undefined)
      setGroupId('')
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: feishuKey }),
        queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId) }),
      ])
    },
  })
  const createScim = useMutation({
    meta: { skipGlobalErrorHandler: true },
    mutationFn: async () => {
      const { bootstrapToken, ...connection } = await scimApi.create(organizationId)
      if (bootstrapToken) setCredentials({ endpoint: connection.scimBaseUrl, token: bootstrapToken })
      return connection
    },
    onSuccess: async (connection) => {
      setScimCreated(true)
      await updateScimConnection(queryClient, viewerId, organizationId, connection)
    },
  })

  // The provider choice and one-time credential view replace the focused control.
  useEffect(() => {
    if (step) setupHeading.current?.focus()
  }, [step, scimCreated])

  useEffect(() => {
    if (view === 'runs') heading.current?.focus({ preventScroll: true })
  }, [view])

  function closeSetup() {
    setStep(undefined)
    setGroupId('')
    setCredentials(undefined)
    setScimCreated(false)
    createFeishu.reset()
    createScim.reset()
  }

  function setupSource(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const value = groupId.trim()
    if (step === 'feishu' && canAddFeishu && value && !createFeishu.isPending) createFeishu.mutate({ groupId: value })
    if (step === 'scim' && canAddScim && !scimCreated && !createScim.isPending) createScim.mutate()
  }

  const feishuFailure = feishu.error ? <DirectoryReadFailure label={t(`${feishuLabels}.sourceLoadFailed`)}
    retry={() => void feishu.refetch()} /> : null
  const subnav = (
    <nav aria-label={t('organizationDirectoryWorkspace.navigation')} className="flex flex-wrap gap-1 border-b border-border pb-2">
      {sourcesLink}
      {entitlementsLink}
    </nav>
  )
  if (view === 'runs') {
    return (
      <section className="space-y-4">
        <div className="space-y-1">
          {backToSourcesLink}
          <h2 ref={heading} tabIndex={-1} className="text-xl font-semibold">{t('organizations.directoryRuns')}</h2>
        </div>
        {feishu.isPending ? <p role="status" className="text-sm">{t('organizations.loading')}</p> : null}
        {feishuFailure}
        {historySources.map((source) => source.id && (
          <section key={source.id} className="space-y-2">
            <h3 id={`organization-directory-source-${source.id}`} tabIndex={-1} className="break-words text-sm font-semibold">
              {t(source.protocol && source.protocol !== 'FEISHU' ? `organizationDirectoryEmployees.sources.${source.protocol}` : `${labels}.feishu`)}
            </h3>
            <p className="break-all text-xs text-muted-foreground">{source.groupId}</p>
            <OrganizationDirectoryRunHistory viewerId={viewerId} organizationId={organizationId} source={{ ...source, id: source.id }} />
          </section>
        ))}
        {!feishu.isPending && !feishu.error && !historySources.length
          ? <p className="text-sm text-muted-foreground">{t('organizationDirectoryEmployees.sourceUnavailable')}</p> : null}
      </section>
    )
  }

  const hasRows = sources.length > 0 || scimConnections.length > 0 || ldapSources.length > 0
  const busy = createFeishu.isPending || createScim.isPending || ldapBusy
  const createError = step === 'feishu' ? createFeishu.error : createScim.error
  const scimRows = scimConnections.length ? <OrganizationDirectoryConnections
    viewerId={viewerId} organizationId={organizationId} canManage={canManage} canRotateSecret={canRotateSecret}
    items={scimConnections} receipts={feishu.error ? undefined : feishu.data?.receipts} /> : null
  const isFeishuStep = step === 'feishu'
  const setupOpen = canManage && (step === 'choose'
    || (isFeishuStep && (canAddFeishu || createFeishu.isPending))
    || (step === 'ldap' && !!canAddLdap) || step === 'scim')
  const title = step === 'ldap' ? t('ldapSync.configure') : step === 'choose' ? t(`${labels}.addSource`)
    : isFeishuStep ? t(`${feishuLabels}.create`)
      : t(scimCreated && credentials ? `${scimLabels}.tokenTitle` : `${scimLabels}.create`)
  const description = step === 'ldap' ? t('ldapSync.purpose') : step === 'choose' ? t(`${labels}.chooseSource`)
    : isFeishuStep ? t(`${feishuLabels}.createHint`)
      : t(`${labels}.scimMode`)

  if (subview === 'entitlements') {
    return (
      <section className="space-y-4">
        {subnav}
        <OrganizationNamespaceEntitlements viewerId={viewerId} organizationId={organizationId} sourceFilter={mappingSource}
          onClearSource={() => setMappingSource(undefined)} />
        {canManageEnrollment ? (
          <details className="rounded-lg border border-border bg-muted/20 p-4">
            <summary className="cursor-pointer text-sm font-medium">{t('organizations.advancedEnrollment')}</summary>
            <div className="mt-4"><NamespaceEnrollment actorId={viewerId} organizationId={organizationId} /></div>
          </details>
        ) : null}
      </section>
    )
  }

  return (
    <section className="space-y-4">
      {subnav}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="space-y-1">
          <h2 ref={heading} tabIndex={-1} className="text-xl font-semibold">{t(`${labels}.sourcesTitle`)}</h2>
          <p className="text-sm text-muted-foreground">{t(`${labels}.purpose`)}</p>
          <p className="text-sm text-muted-foreground">{t(`${labels}.emergency`)}</p>
          {!canManage && !canRotateSecret ? <p className="text-sm text-muted-foreground">{t(`${labels}.readOnly`)}</p> : null}
        </div>
        {canAddScim || canAddFeishu || canAddLdap || profiles.length ? (
          <Button ref={trigger} aria-haspopup="dialog" onClick={() => { setCreated(undefined); setStep('choose') }}>
            <Plus className="size-4" aria-hidden="true" />
            {t(`${labels}.addSource`)}
          </Button>
        ) : null}
      </div>
      {waitingForSource ? <p role="status" className="text-sm">{t('organizations.loading')}</p> : null}
      <LdapError error={ldap.error} retry={() => void ldap.refetch()} />
      {feishuFailure}
      {scim.error ? <DirectoryReadFailure label={safeDirectoryMessage(scim.error, t('organizations.failed'))}
        retry={() => void scim.refetch()} /> : null}
      {targetSourceId && !targetReady && !waitingForSource && !feishu.error && !scim.error ? (
        <p role="status" className="text-sm text-muted-foreground">{t('organizationDirectoryEmployees.sourceUnavailable')}</p>
      ) : null}
      {sources.map((source) => source.id && (
        <OrganizationDirectoryReconciliation key={source.id} viewerId={viewerId} organizationId={organizationId}
          schedulingEnabled={feishu.data?.schedulingEnabled === true} canManage={canManage} source={{ ...source, id: source.id }}
          historyLink={typeof historyLink === 'function' ? historyLink(source.id) : historyLink} />
      ))}
      {scimRows ? <Card className="divide-y divide-border">{scimRows}</Card> : null}
      {directory && ldapSources.length > 0 ? <Card className="min-w-0 divide-y divide-border">
        {ldapSources.map((source) => <LdapDirectorySource key={source.id} scope={scope} source={source} index={directory}
          targeted={source.id === created || source.id === targetSourceId}
          onMappings={() => {
            setMappingSource(source.id)
            requestAnimationFrame(() => document.getElementById('namespace-entitlements-heading')?.focus())
          }} />)}
      </Card> : null}
      {!waitingForSource && !feishu.error && !scim.error && !ldap.error && !hasRows ? (
        <Card className="space-y-2 p-5 text-sm text-muted-foreground">
          <p>{t(`${labels}.empty`)}</p>
          {!enabled ? <p>{t(`${labels}.feishuUnavailable`)}</p> : null}
        </Card>
      ) : null}

      <Dialog open={setupOpen} onOpenChange={(open) => { if (!open && !busy) closeSetup() }}>
        <DialogContent hideClose={busy} className={step === 'ldap' ? 'w-[min(calc(100vw-2rem),42rem)] grid-cols-1' : undefined} onCloseAutoFocus={(event) => {
          event.preventDefault()
          if (created) document.getElementById(`organization-directory-source-${created}`)?.focus()
          else if (trigger.current?.isConnected && !trigger.current.disabled) trigger.current.focus()
          else heading.current?.focus()
        }}>
          <DialogHeader>
            <DialogTitle ref={setupHeading} tabIndex={-1}>{title}</DialogTitle>
            <DialogDescription>{description}</DialogDescription>
          </DialogHeader>
          {step === 'choose' ? (
            <div className="grid gap-2">
              {canAddLdap ? <Button variant="outline" className="h-auto min-h-12 justify-start whitespace-normal py-2 text-left"
                onClick={() => setStep('ldap')}>
                <Network data-icon="inline-start" aria-hidden="true" />
                <span className="min-w-0"><span className="block">{t('ldapSync.title')}</span>
                  <span className="block text-xs text-muted-foreground">{t('ldapSync.purpose')}</span></span>
              </Button> : null}
              {profiles.map(({ key, protocol, groupId }) => key && protocol && (
                <Button key={key} variant="outline" className="h-auto min-h-12 justify-start whitespace-normal py-2 text-left"
                  disabled={busy} onClick={() => createFeishu.mutate({ profile: key })}>
                  <UsersRound className="size-4 shrink-0" aria-hidden="true" />
                  <span className="min-w-0 break-words">{t(`organizationDirectoryEmployees.sources.${protocol}`)} · {key}
                    <span className="block break-all text-xs text-muted-foreground">{t(`${labels}.readScope`, { scope: groupId })}</span>
                  </span>
                </Button>
              ))}
              {createFeishu.isPending ? <p role="status">{t(`${feishuLabels}.reading`)}</p> : null}
              {createFeishu.error ? <p role="alert" className="text-sm text-destructive">
                {safeDirectoryMessage(createFeishu.error, t(`${feishuLabels}.createFailed`))}
              </p> : null}
              {canAddFeishu ? <Button variant="outline" className="h-auto min-h-12 justify-start whitespace-normal py-2 text-left"
                disabled={busy} onClick={() => { createFeishu.reset(); setStep('feishu') }}>
                <UsersRound className="size-4 shrink-0" aria-hidden="true" />
                <span className="min-w-0"><span className="block">{t(`${labels}.feishu`)}</span>
                  <span className="block text-xs text-muted-foreground">{t(`${labels}.feishuMode`)}</span></span>
              </Button> : null}
              {canAddScim ? <Button variant="outline" className="h-auto min-h-12 justify-start whitespace-normal py-2 text-left"
                disabled={busy} onClick={() => setStep('scim')}>
                <KeyRound className="size-4 shrink-0" aria-hidden="true" />
                <span className="min-w-0"><span className="block">{t(`${scimLabels}.scim`)}</span>
                  <span className="block text-xs text-muted-foreground">{t(`${labels}.scimMode`)}</span></span>
              </Button> : null}
              {!feishu.isPending && !feishu.error && !enabled
                ? <p className="text-xs text-muted-foreground">{t(`${labels}.feishuUnavailable`)}</p> : null}
            </div>
          ) : step === 'ldap' ? (
            <LdapEditor scope={scope} templates={templates} onCancel={() => setStep('choose')} onBusy={setLdapBusy}
              onSaved={(id) => { setCreated(id); closeSetup() }} />
          ) : scimCreated ? (
            <>
              {credentials ? <ScimCredentialFields endpoint={credentials.endpoint} token={credentials.token} /> : null}
              <DialogFooter className="sm:justify-end"><Button onClick={closeSetup}>{t('dialog.close')}</Button></DialogFooter>
            </>
          ) : (
            <form className="space-y-4" onSubmit={setupSource}>
              {isFeishuStep ? (
                <div className="space-y-2">
                  <Label htmlFor={groupIdInput}>{t(`${feishuLabels}.groupId`)}</Label>
                  <Input id={groupIdInput} autoComplete="off" spellCheck={false} maxLength={128}
                    aria-invalid={!!createError} aria-describedby={createError ? `${groupIdInput}-error` : undefined}
                    required value={groupId} disabled={busy} onChange={(event) => {
                      setGroupId(event.target.value)
                      if (createFeishu.error) createFeishu.reset()
                    }} />
                </div>
              ) : null}
              {createError ? <p id={`${groupIdInput}-error`} role="alert" className="break-words text-sm text-destructive">
                {safeDirectoryMessage(createError, t(isFeishuStep ? `${feishuLabels}.createFailed` : 'organizations.failed'))}
              </p> : null}
              <DialogFooter className="sm:justify-end">
                <Button type="button" variant="outline" disabled={busy} onClick={() => setStep('choose')}>
                  {t(`${labels}.backToSources`)}
                </Button>
                <Button type="submit" disabled={busy || (isFeishuStep ? !groupId.trim() || !canAddFeishu : !canAddScim)}>
                  {t(busy ? 'dialog.processing' : isFeishuStep ? `${feishuLabels}.save` : `${scimLabels}.create`)}
                </Button>
              </DialogFooter>
            </form>
          )}
        </DialogContent>
      </Dialog>
    </section>
  )
}
