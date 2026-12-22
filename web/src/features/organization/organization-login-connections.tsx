import type { OrganizationDetailSearch } from '@/app/router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'
import { Plus, RefreshCw } from 'lucide-react'
import { Fragment, useId, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationConnectionApi, type CasConnectionConfiguration, type DingTalkConnectionConfiguration, type FeishuConnectionConfiguration, type LdapConnectionConfiguration, type OrganizationLoginConnection } from '@/api/client'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Pagination } from '@/shared/components/pagination'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { toast } from '@/shared/lib/toast'
import { withBasePath } from '@/shared/lib/base-path'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectGroup, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { OrganizationSubjectRegistrations } from './organization-subject-registrations'
import { ConnectionAudit, SamlConnectionCreate, SamlConnectionDetails } from './organization-saml-management'
import { GatewayConfigurationDetails, GatewayEditor, GatewayTrial } from './organization-gateway-management'
import { OrganizationLoginBindings } from './organization-login-bindings'
import { OrganizationLdapRegistrations } from './organization-ldap-registrations'
import { ldapChecks, ldapMapping, LdapRevisionChecks } from './organization-ldap-checks'
import { LdapFromLogin } from './organization-ldap-settings'
import { ldapKey } from './organization-ldap-queries'
import { findOidcProviderPreset, oidcProviderPresets } from './enterprise-oidc-provider-presets'

const PAGE_SIZE = 20
const touchAction = 'min-h-11 sm:min-h-0'

type Draft = NonNullable<OrganizationLoginConnection['latestRevision']>
const workplaceProviders = { WECOM: 'wecom' } as const
type Protocol = 'OIDC' | 'LDAP' | 'CAS' | 'FEISHU' | 'DINGTALK' | keyof typeof workplaceProviders
const adapterProtocols: Partial<Record<string, Protocol>> = { ldap: 'LDAP', cas: 'CAS', feishu: 'FEISHU', dingtalk: 'DINGTALK', wecom: 'WECOM' }

function corporateProvider(protocol: Protocol) {
  return protocol === 'WECOM' ? workplaceProviders[protocol] : undefined
}
type ConnectionEditor = { protocol: Protocol } & (
  { kind: 'create' } | { kind: 'revise' | 'secret'; connectionId: string; draft: Draft; activeLdap?: Draft }
)
type LifecycleAction = {
  connectionId: string
  name: string
} & ({ kind: 'activate' | 'resume'; revisionId: string; revision?: number } | { kind: 'suspend' | 'disable' })
type Scope = Pick<OrganizationDetailSearch, 'samlPage' | 'samlConnection' | 'samlTrial' | 'gatewayPage' | 'gatewayConnection' | 'gatewayTrial'> & {
  viewerId: string
  organizationId: string
  canManage: boolean
  canWriteSecret: boolean
  canViewAudit?: boolean
  canConfigureDirectory?: boolean
}

function conflictsWithLdapIdentity(revision: Draft, active?: Draft) {
  const locked = active?.ldapConfiguration
  return !!locked && (revision.ldapConfiguration?.directoryType !== locked.directoryType
    || revision.ldapConfiguration?.authority !== locked.authority)
}

export function OrganizationLoginConnections({ viewerId, organizationId, canManage, canWriteSecret, canViewAudit, canConfigureDirectory, samlPage, samlConnection, samlTrial, gatewayPage, gatewayConnection, gatewayTrial }: Scope) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [trialFeedback] = useState(() => {
    const params = new URLSearchParams(window.location.search)
    for (const protocol of ['FEISHU', 'DINGTALK', 'WECOM'] as const) {
      const provider = protocol.toLowerCase()
      const result = params.get(`${provider}Trial`)
      if (result === 'passed' || result === 'unavailable') return { protocol, provider, result }
    }
    return undefined
  })
  const [page, setPage] = useState(gatewayPage ?? samlPage ?? 0)
  const [selected, setSelected] = useState(gatewayConnection ?? samlConnection)
  const [showHistory, setShowHistory] = useState(false)
  const [historyPage, setHistoryPage] = useState(0)
  const [historyRevisionId, setHistoryRevisionId] = useState<string>()
  const historySelectId = useId()
  const [editor, setEditor] = useState<ConnectionEditor | null>(null)
  const [confirmation, setConfirmation] = useState<LifecycleAction | null>(null)
  const [feedbackAction, setFeedbackAction] = useState<'probe' | LifecycleAction['kind']>()
  const [checkingEmployee, setCheckingEmployee] = useState<string>()
  const heading = useRef<HTMLHeadingElement>(null)
  const dialogTrigger = useRef<HTMLButtonElement | null>(null)
  const queryKey = ['organizations', viewerId, 'detail', organizationId, 'login-connections'] as const
  const list = useQuery({
    queryKey: [...queryKey, 'list', page],
    queryFn: () => organizationConnectionApi.list(organizationId, page, PAGE_SIZE),
    refetchOnWindowFocus: true,
  })
  const management = useQuery({
    queryKey: [...queryKey, 'management'],
    queryFn: () => organizationConnectionApi.management(organizationId),
    enabled: canManage || canWriteSecret,
    retry: false,
    refetchOnWindowFocus: true,
  })
  const oidcEnabled = !management.error && management.data?.enabled === true
  const ldapEnabled = !management.error && management.data?.ldapEnabled === true
  const casEnabled = !management.error && management.data?.casEnabled === true
  const samlEnabled = !management.error && management.data?.samlEnabled === true && (canManage || canWriteSecret)
  const gatewayEnabled = !management.error && management.data?.gatewayEnabled === true && canManage
  const feishuEnabled = !management.error && management.data?.enabled === true
  const dingtalkEnabled = !management.error && management.data?.enabled === true
  const wecomEnabled = !management.error && management.data?.wecomEnabled === true
  const protocolEnabled = {
    OIDC: oidcEnabled, LDAP: ldapEnabled, CAS: casEnabled, FEISHU: feishuEnabled,
    DINGTALK: dingtalkEnabled, WECOM: wecomEnabled,
  }
  const canViewDetails = (protocol: Protocol) => protocolEnabled[protocol] && (canManage || (protocol !== 'CAS' && canWriteSecret))
  const items = list.error ? [] : list.data?.items ?? []
  const selectedItem = items.find((item) => item.id === selected)
  const selectedProtocol = adapterProtocols[selectedItem?.adapterKey ?? ''] ?? 'OIDC'
  const gateway = selectedItem?.adapterKey === 'gateway'
  const canOpen = !!selectedItem && (gateway ? gatewayEnabled : selectedItem.adapterKey === 'saml' ? samlEnabled : canViewDetails(selectedProtocol))
  const detail = useQuery({
    queryKey: [...queryKey, 'connection', selected],
    queryFn: () => selected ? organizationConnectionApi.get(organizationId, selected) : Promise.resolve(undefined),
    enabled: canOpen && !!selected,
    staleTime: 0,
    refetchOnWindowFocus: true,
  })
  const connection = detail.error ? undefined : detail.data
  const protocol = connection?.protocol === 'LDAP' || connection?.protocol === 'CAS'
    || connection?.protocol === 'FEISHU' || connection?.protocol === 'DINGTALK' || connection?.protocol === 'WECOM'
    ? connection.protocol : selectedProtocol
  const corporate = corporateProvider(protocol)
  const workplace = protocol === 'WECOM' ? 'wecom' : undefined
  const callbackUrl = corporate ? connection?.wecomCallbackUrl : undefined
  const history = useQuery({
    queryKey: [...queryKey, 'connection', selected, 'revision-history', protocol, historyPage],
    queryFn: ({ signal }) => selected ? (gateway ? organizationConnectionApi.gatewayRevisions : protocol === 'CAS' ? organizationConnectionApi.casRevisions
      : organizationConnectionApi.ldapRevisions)(organizationId, selected, historyPage, PAGE_SIZE, signal) : Promise.resolve(undefined),
    enabled: !!selected && canOpen && (gateway || protocol !== 'OIDC') && showHistory,
    meta: { skipGlobalErrorHandler: true },
  })
  const draft = connection?.latestRevision
  const active = connection?.activeRevision ?? (draft?.id && draft.id === connection?.activeRevisionId ? draft : undefined)
  const activeLdap = protocol === 'LDAP' ? active : undefined
  const activeIsLatest = !!active?.id && active.id === draft?.id
  const failedProbe = connection?.health?.status === 'FAILED'
  const passedProbe = !!draft?.id && connection?.lastTestedRevisionId === draft.id && !failedProbe
  const visibleEditor = !editor || !protocolEnabled[editor.protocol] ? null
    : editor.kind === 'secret' ? (canWriteSecret ? editor : null)
      : (canManage ? editor : null)
  const staleEditor = visibleEditor && visibleEditor.kind !== 'create'
    && (selected !== visibleEditor.connectionId || draft?.id !== visibleEditor.draft.id || activeLdap?.id !== visibleEditor.activeLdap?.id)
  const refresh = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey }),
      queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId) }),
      queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, 'ldapLinkOptions', organizationId] }),
      queryClient.invalidateQueries({ queryKey: ldapKey({ viewerId, organizationId }) }),
      queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, 'casLinkOptions', organizationId] }),
      queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, 'samlLinkOptions', organizationId] }),
      queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, 'feishuLinkOptions', organizationId] }),
      queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, 'dingtalkLinkOptions', organizationId] }),
      ...Object.values(workplaceProviders).map(provider => queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, `${provider}LinkOptions`, organizationId] })),
      queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, 'gatewayLinkOptions', organizationId] }),
    ])
  }

  const probe = useMutation({
    mutationFn: ({ connectionId, revisionId }: { connectionId: string; revisionId: string }) =>
      organizationConnectionApi.test(organizationId, connectionId, revisionId),
    onSettled: refresh,
    meta: { skipGlobalErrorHandler: true },
  })
  const lifecycle = useMutation({
    mutationFn: (action: LifecycleAction) => {
      if (action.kind === 'activate') {
        return organizationConnectionApi.activate(organizationId, action.connectionId, action.revisionId)
      }
      if (action.kind === 'resume') {
        return organizationConnectionApi.resume(organizationId, action.connectionId, action.revisionId)
      }
      return organizationConnectionApi.changeStatus(organizationId, action.connectionId, action.kind)
    },
    onSettled: refresh,
    meta: { skipGlobalErrorHandler: true },
  })
  const actionPending = probe.isPending || lifecycle.isPending || !!checkingEmployee
  const refreshingChecks = protocol === 'LDAP' && (detail.isFetching || (showHistory && history.isFetching))
  const probeFeedback = protocol !== 'LDAP' && canManage && feedbackAction === 'probe' && probe.variables?.connectionId === selected
    && (probe.isSuccess || probe.isError)
    ? { failed: probe.isError || probe.data?.success === false }
    : undefined
  const activeId = active?.id
  const draftId = draft?.id
  const historyItems = history.isSuccess ? history.data?.items?.filter((revision) => revision.id && revision.id !== activeId && revision.id !== draftId) ?? [] : []
  const historic = historyItems.find((revision) => revision.id === historyRevisionId)
  const activeType = active?.ldapConfiguration?.directoryType
  const canResume = protocol !== 'LDAP' || (active?.secretConfigured && (activeType === 'OPENLDAP' || activeType === 'ACTIVE_DIRECTORY'
    || ((activeType === 'AUTHENTIK' || activeType === 'CUSTOM') && ldapChecks(active).passed)))
  const confirmationAllowed = () => {
    if (protocol !== 'LDAP') return true
    if (!connection || connection.status === 'DISABLED') return false
    if (confirmation?.kind === 'resume') return canResume && confirmation.revisionId === activeId && connection.status === 'SUSPENDED'
    if (confirmation?.kind !== 'activate') return true
    const target = confirmation.revisionId === draftId ? draft : historic
    return target?.id === confirmation.revisionId && target.id !== activeId && !conflictsWithLdapIdentity(target, activeLdap)
      && ldapChecks(target, connection.lastTestedRevisionId).canActivate
  }
  const visibleConfirmation = canOpen && canManage && confirmation?.connectionId === selected && confirmationAllowed() ? confirmation : null
  const lifecycleFeedback = canManage && lifecycle.variables?.connectionId === selected
    && feedbackAction === lifecycle.variables?.kind ? lifecycle.variables : undefined
  const lifecycleError = lifecycleFeedback && lifecycle.error
    ? `${t(`organizationConnections.action.${lifecycleFeedback.kind}`)} · ${t('organizations.failed')} ${lifecycle.error.message}`
    : undefined
  const resultMessage = probeFeedback ? t(probeFeedback.failed ? 'organizationConnections.probeFailed' : 'organizationConnections.probePassed')
    : lifecycleFeedback && lifecycle.isSuccess && lifecycleFeedback !== visibleConfirmation ? t(`organizationConnections.feedback.${lifecycleFeedback.kind}`)
      : undefined
  const openEditor = (next: ConnectionEditor, trigger: HTMLButtonElement) => {
    dialogTrigger.current = trigger
    setEditor(next)
  }
  const restoreFocus = (event: Event) => {
    event.preventDefault()
    if (dialogTrigger.current?.isConnected && !dialogTrigger.current.disabled) dialogTrigger.current.focus()
    else heading.current?.focus()
  }
  const openConfirmation = (action: LifecycleAction, trigger: HTMLButtonElement) => {
    dialogTrigger.current = trigger
    setConfirmation(action)
  }
  const totalPages = Math.ceil((list.data?.total ?? 0) / PAGE_SIZE)
  const connectionName = connection?.displayName ?? ''
  const historyPages = Math.ceil((history.data?.total ?? 0) / PAGE_SIZE)
  const previousProbe = probe.variables?.connectionId === selected && historic?.id && probe.data?.revisionId === historic.id ? probe.data : undefined
  const historyProbe = {
    failed: previousProbe?.success === false,
    passed: !!historic?.id && historic.id === connection?.lastTestedRevisionId && previousProbe?.success !== false,
    failureReason: previousProbe?.failureReason,
  }
  const revisionControls = (revision: Draft, passed: boolean) => {
    const revisionId = revision.id
    const incompatible = conflictsWithLdapIdentity(revision, activeLdap)
    const editable = canManage && selected && revisionId && connection && connection.status !== 'DISABLED' && !incompatible
    if (!editable && protocol !== 'LDAP') return null
    const running = probe.variables?.connectionId === selected && probe.variables?.revisionId === revisionId
    const testButton = editable ? (
      <Button size="sm" variant="outline" className={touchAction} disabled={(protocol !== 'CAS' && !revision.secretConfigured) || actionPending}
        onClick={() => {
          setFeedbackAction('probe')
          probe.mutate({ connectionId: selected, revisionId })
        }}>
        {t(running && probe.isPending ? 'dialog.processing' : 'organizationConnections.test')}
      </Button>
    ) : null
    const checks = protocol === 'LDAP' ? ldapChecks(revision, connection?.lastTestedRevisionId) : undefined
    if (checks) checks.paused = activeId === revisionId && connection?.status === 'SUSPENDED'
    return (
      <>
        {gateway && selected && revisionId ? <GatewayTrial organizationId={organizationId} connectionId={selected} revision={revisionId} page={page} /> : checks && revision.ldapConfiguration ? (
          <LdapRevisionChecks key={revisionId} checks={checks} testButton={testButton}
            testing={running && probe.isPending} testError={canManage && running && probe.isError && feedbackAction === 'probe'}
            active={activeId === revisionId && connection?.status === 'ACTIVE'} lastLogin={revision.lastSuccessfulLoginAt}
            disabled={actionPending || refreshingChecks} checking={checkingEmployee === revisionId} attribute={ldapMapping(revision.ldapConfiguration).login}
            onCheck={editable ? async (username) => {
              setCheckingEmployee(revisionId)
              setFeedbackAction(undefined)
              // Keep the sample login out of mutation history and use only refreshed server evidence for activation.
              try {
                const result = await organizationConnectionApi.checkLdapEmployee(organizationId, selected, revisionId, { username })
                return result.success === true
              } finally {
                await refresh()
                setCheckingEmployee(undefined)
              }
            } : undefined} />
        ) : testButton}
        {incompatible ? (
          <p className="w-full break-words text-sm text-muted-foreground">
            {t(canManage && revisionId === draftId && connection?.status !== 'DISABLED'
              ? 'organizationLdapConnection.incompatible' : 'organizationLdapConnection.locked')}
          </p>
        ) : null}
        {editable && (checks ? checks.canActivate : passed) && activeId !== revisionId ? (
          <Button size="sm" className={touchAction} aria-haspopup="dialog" disabled={actionPending || refreshingChecks}
            onClick={(event) => openConfirmation({ kind: 'activate', connectionId: selected, name: connectionName,
              revisionId, revision: gateway || protocol !== 'OIDC' ? revision.revision : undefined }, event.currentTarget)}>
            {t('organizationConnections.action.activate')}
          </Button>
        ) : null}
      </>
    )
  }
  const credentialsValid = connection?.health?.status === 'SUCCEEDED'
  const latestProbe = { failed: failedProbe, passed: passedProbe, failureReason: connection?.health?.failureReason,
    trialRequired: !!corporate && credentialsValid && !passedProbe, maskedSubject: corporate && passedProbe ? connection?.health?.maskedSubject : undefined }
  const latestControls = selected && draft && draftId && connection?.status !== 'DISABLED' ? (
    <>
      {revisionControls(draft, passedProbe)}
      {canManage && (protocol === 'FEISHU' || protocol === 'DINGTALK' || workplace) && draft.secretConfigured && connection?.status !== 'DISABLED' ? (
        <Button size="sm" variant="outline" className={touchAction} disabled={actionPending || (!!corporate && !credentialsValid)}
          onClick={() => {
            const params = new URLSearchParams(window.location.search)
            for (const app of ['feishu', 'dingtalk', 'wecom']) params.delete(`${app}Trial`)
            const query = params.toString()
            const trialReturnTo = window.location.pathname + (query ? `?${query}` : '')
            const trialPath = workplace ? `${workplace}-trial` : protocol === 'DINGTALK' ? 'dingtalk-trial' : 'feishu-trial'
            window.location.href = withBasePath(`/api/v1/organizations/${encodeURIComponent(organizationId)}`
              + `/login-connections/${encodeURIComponent(selected)}/${trialPath}?revisionId=${encodeURIComponent(draftId)}`
              + `&returnTo=${encodeURIComponent(trialReturnTo)}`)
          }}>
          {t(protocol === 'DINGTALK' ? 'organizationDingtalk.trial' : protocol === 'FEISHU' ? 'organizationFeishu.trial' : 'organizationWorkplace.trial')}
        </Button>
      ) : null}
      {gateway ? <GatewayEditor organizationId={organizationId} connectionId={selected} draft={draft} onSaved={refresh} /> : canManage ? <Button size="sm" variant="outline" className={touchAction} aria-haspopup="dialog" disabled={actionPending}
        onClick={(event) => openEditor({ kind: 'revise', protocol, connectionId: selected, draft, activeLdap }, event.currentTarget)}>
        {t('organizationConnections.edit')}
      </Button> : null}
      {!gateway && canWriteSecret && protocol !== 'CAS' && !conflictsWithLdapIdentity(draft, activeLdap) ? (
        <Button size="sm" variant="outline" className={touchAction} aria-haspopup="dialog" disabled={actionPending}
          onClick={(event) => openEditor({ kind: 'secret', protocol, connectionId: selected, draft, activeLdap }, event.currentTarget)}>
          {t(protocol === 'FEISHU' || workplace ? 'organizationFeishu.writeSecret'
            : protocol === 'DINGTALK' ? 'organizationDingtalk.writeSecret'
              : protocol === 'LDAP' ? 'organizationLdapConnection.writeSecret' : 'organizationConnections.writeSecret')}
        </Button>
      ) : null}
    </>
  ) : protocol === 'LDAP' && draft ? revisionControls(draft, false) : null
  const suspend = canManage && selected && activeId && connection?.status === 'ACTIVE' ? (
    <Button size="sm" variant="outline" className={touchAction} aria-haspopup="dialog" disabled={actionPending}
      onClick={(event) => openConfirmation({ kind: 'suspend', connectionId: selected, name: connectionName }, event.currentTarget)}>
      {t('organizationConnections.action.suspend')}
    </Button>
  ) : null
  const resume = canManage && canResume && selected && activeId && connection?.status === 'SUSPENDED' ? (
    <Button size="sm" className={touchAction} aria-haspopup="dialog" disabled={actionPending || refreshingChecks}
      onClick={(event) => openConfirmation({ kind: 'resume', connectionId: selected, name: connectionName, revisionId: activeId }, event.currentTarget)}>
      {t('organizationConnections.action.resume')}
    </Button>
  ) : null
  const activeControls = suspend ?? resume
  const activeHeading = t(connection?.status === 'ACTIVE' ? 'organizationConnections.activeRevision' : 'organizationConnections.previousRevision', { revision: active?.revision })
  const draftHeading = t('organizationConnections.draftRevision', { revision: draft?.revision })

  return (
    <section className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-0 space-y-1">
          <h2 ref={heading} tabIndex={-1} className="text-xl font-semibold">{t('organizationConnections.title')}</h2>
          <p className="text-sm text-muted-foreground">{t('organizationConnections.purpose')}</p>
        </div>
        {canManage && (oidcEnabled || ldapEnabled || casEnabled || samlEnabled || gatewayEnabled || feishuEnabled || dingtalkEnabled || wecomEnabled) ? (
          <div className="flex flex-wrap gap-2">
            {oidcEnabled ? (
              <Button className={touchAction} aria-haspopup="dialog" onClick={(event) => openEditor({ kind: 'create', protocol: 'OIDC' }, event.currentTarget)}>
                <Plus className="size-4" aria-hidden="true" />
                {t('organizationConnections.create')}
              </Button>
            ) : null}
            {ldapEnabled ? (
              <Button variant={oidcEnabled ? 'outline' : 'default'} className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'LDAP' }, event.currentTarget)}>
                <Plus className="size-4" aria-hidden="true" />
                {t('organizationLdapConnection.create')}
              </Button>
            ) : null}
            {casEnabled ? (
              <Button variant={oidcEnabled || ldapEnabled ? 'outline' : 'default'} className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'CAS' }, event.currentTarget)}>
                <Plus className="size-4" aria-hidden="true" />
                {t('organizationCas.create')}
              </Button>
            ) : null}
            {feishuEnabled ? (
              <Button variant={oidcEnabled || ldapEnabled || casEnabled ? 'outline' : 'default'} className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'FEISHU' }, event.currentTarget)}>
                <Plus className="size-4" aria-hidden="true" />
                {t('organizationFeishu.create')}
              </Button>
            ) : null}
            {dingtalkEnabled ? (
              <Button variant={oidcEnabled || ldapEnabled || casEnabled || feishuEnabled ? 'outline' : 'default'} className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'DINGTALK' }, event.currentTarget)}>
                <Plus className="size-4" aria-hidden="true" />
                {t('organizationDingtalk.create')}
              </Button>
            ) : null}
            {wecomEnabled ? (
              <Button variant={oidcEnabled || ldapEnabled || casEnabled || feishuEnabled || dingtalkEnabled ? 'outline' : 'default'} className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'WECOM' }, event.currentTarget)}>
                <Plus className="size-4" aria-hidden="true" />
                {t('organizationWorkplace.wecom.create')}
              </Button>
            ) : null}
            {samlEnabled ? <SamlConnectionCreate organizationId={organizationId} onSaved={async (id) => {
              setPage(0)
              setSelected(id)
              await refresh()
            }} /> : null}
            {gatewayEnabled ? <GatewayEditor organizationId={organizationId} onSaved={async (id) => {
              setPage(0)
              setSelected(id)
              await refresh()
            }} /> : null}
          </div>
        ) : null}
      </div>
      {canManage && (oidcEnabled || ldapEnabled || casEnabled || feishuEnabled || dingtalkEnabled || wecomEnabled) ? (
        <Card className="p-4">
          <div className="min-w-0 space-y-1">
            <h3 className="text-sm font-semibold">{t('organizationConnections.wizardTitle')}</h3>
            <p className="text-xs text-muted-foreground">{t('organizationConnections.wizardDescription')}</p>
          </div>
          <div className="mt-3 flex flex-wrap gap-2">
            {oidcEnabled ? (
              <Button size="sm" className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'OIDC' }, event.currentTarget)}>
                {t('organizationConnections.wizardOidc')}
              </Button>
            ) : null}
            {feishuEnabled ? (
              <Button size="sm" variant="outline" className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'FEISHU' }, event.currentTarget)}>
                {t('organizationConnections.wizardFeishu')}
              </Button>
            ) : null}
            {dingtalkEnabled ? (
              <Button size="sm" variant="outline" className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'DINGTALK' }, event.currentTarget)}>
                {t('organizationConnections.wizardDingtalk')}
              </Button>
            ) : null}
            {wecomEnabled ? (
              <Button size="sm" variant="outline" className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'WECOM' }, event.currentTarget)}>
                {t('organizationConnections.wizardWecom')}
              </Button>
            ) : null}
            {ldapEnabled ? (
              <Button size="sm" variant="outline" className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'LDAP' }, event.currentTarget)}>
                {t('organizationConnections.wizardLdap')}
              </Button>
            ) : null}
            {casEnabled ? (
              <Button size="sm" variant="outline" className={touchAction} aria-haspopup="dialog"
                onClick={(event) => openEditor({ kind: 'create', protocol: 'CAS' }, event.currentTarget)}>
                {t('organizationConnections.wizardCas')}
              </Button>
            ) : null}
          </div>
        </Card>
      ) : null}
      {trialFeedback ? (
        <p role={trialFeedback.result === 'passed' ? 'status' : 'alert'}
          className="rounded-lg border border-border bg-muted/40 px-4 py-3 text-sm [&[role=alert]]:text-destructive">
          {t(`${trialFeedback.provider === 'feishu' ? 'organizationFeishu'
            : trialFeedback.provider === 'dingtalk' ? 'organizationDingtalk' : 'organizationWorkplace.wecom'}.${trialFeedback.result === 'passed' ? 'trialPassed' : 'trialFailed'}`)}
        </p>
      ) : null}
      <Card className="divide-y divide-border/60">
        {management.error && (canManage || canWriteSecret) ? (
          <div className="flex flex-wrap items-center gap-3 px-4 py-3 sm:px-5">
            <p role="alert" className="text-sm text-destructive">{t('organizationConnections.managementUnavailable')}</p>
            <Button size="sm" variant="outline" onClick={() => void management.refetch()}>{t('organizations.retry')}</Button>
          </div>
        ) : null}
        {list.isPending ? <p role="status" className="px-4 py-4 text-sm text-muted-foreground sm:px-5">{t('organizations.loading')}</p> : null}
        {list.error ? (
          <div className="flex flex-wrap items-center gap-3 px-4 py-4 sm:px-5">
            <p role="alert" className="break-words text-sm text-destructive">{list.error.message}</p>
            <Button size="sm" variant="outline" onClick={() => void list.refetch()}>{t('organizations.retry')}</Button>
          </div>
        ) : null}
        {!list.isPending && !list.error && !items.length ? (
          <p className="px-4 py-4 text-sm text-muted-foreground sm:px-5">{t('organizationConnections.empty')}</p>
        ) : null}
        {items.length ? (
          <ul className="divide-y divide-border/60">
            {items.map((item) => (
              <li key={item.id} className="space-y-4 px-4 py-3.5 sm:px-5">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0 space-y-1">
                    <h3 className="break-words text-sm font-medium">{item.displayName || t('organizationConnections.unnamed')}</h3>
                    {item.adapterKey === 'ldap' ? <p className="text-xs text-muted-foreground">{t('login.ldapProtocol')}</p> : null}
                    {item.adapterKey === 'cas' ? <p className="text-xs text-muted-foreground">{t('organizationCas.protocol')}</p> : null}
                    {item.adapterKey === 'saml' ? <p className="text-xs text-muted-foreground">SAML 2.0</p> : null}
                    {item.adapterKey === 'gateway' ? <p className="text-xs text-muted-foreground">{t('organizationOnboardingOverview.protocol.GATEWAY')}</p> : null}
                    {item.adapterKey === 'feishu' ? <p className="text-xs text-muted-foreground">{t('organizationFeishu.protocol')}</p> : null}
                    {item.adapterKey === 'dingtalk' ? <p className="text-xs text-muted-foreground">{t('organizationDingtalk.protocol')}</p> : null}
                    {item.adapterKey === 'wecom' ? (
                      <p className="text-xs text-muted-foreground">{t('organizationOnboardingOverview.protocol.WECOM')}</p>
                    ) : null}
                    {item.status ? <p className="text-xs text-muted-foreground">{t(`organizationConnections.status.${item.status}`, { defaultValue: item.status })}</p> : null}
                  </div>
                  {(item.adapterKey === 'gateway' ? gatewayEnabled : item.adapterKey === 'saml' ? samlEnabled : canViewDetails(adapterProtocols[item.adapterKey ?? ''] ?? 'OIDC')) && item.id ? (
                    <Button size="sm" variant="outline" className={touchAction} aria-expanded={item.id === selected} disabled={actionPending}
                      onClick={() => {
                        setShowHistory(false)
                        setHistoryPage(0)
                        setHistoryRevisionId(undefined)
                        setSelected(item.id === selected ? undefined : item.id)
                      }}>
                      {t(item.id === selected ? 'organizationConnections.hideDetails' : 'organizationConnections.details')}
                    </Button>
                  ) : null}
                </div>
                {canOpen && !!selected && item.id === selected ? (
                  <div className="space-y-4 border-t border-border/60 pt-4">
                    <div role="status" className={!resultMessage ? 'sr-only' : probeFeedback?.failed ? 'break-words text-sm text-destructive' : 'break-words text-sm'}>
                      {resultMessage}
                    </div>
                    {lifecycleError && lifecycleFeedback !== visibleConfirmation ? <p className="break-words text-sm text-destructive">{lifecycleError}</p> : null}
                    {detail.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
                    {detail.error ? (
                      <div className="flex flex-wrap items-center gap-3">
                        <p role="alert" className="break-words text-sm text-destructive">{detail.error.message}</p>
                        <Button size="sm" variant="outline" onClick={() => void detail.refetch()}>{t('organizations.retry')}</Button>
                      </div>
                    ) : null}
                    {item.adapterKey === 'saml' && connection && samlEnabled ? (
                      <SamlConnectionDetails key={selected} organizationId={organizationId} viewerId={viewerId} connectionId={selected}
                        samlTrial={selected === samlConnection ? samlTrial : undefined}
                        connection={connection} page={page} canManage={canManage} canRotate={canWriteSecret} refresh={refresh} />
                    ) : null}
                    {detail.isSuccess && !draft && !active ? (
                      <div className="flex flex-wrap items-center gap-3">
                        <p role="status" className="text-sm text-muted-foreground">{t('organizationConnections.revisionUnavailable')}</p>
                        <Button size="sm" variant="outline" disabled={detail.isFetching}
                          onClick={() => void detail.refetch()}>{t('organizations.retry')}</Button>
                      </div>
                    ) : null}
                    {item.adapterKey !== 'saml' && connection && (draft || active) ? (
                      <>
                        {gateway && <div className="space-y-2 text-sm">
                          <p>{t('organizationGateway.trialHint')}</p>
                          <p className="break-all"><span className="font-medium">{t('organizationGateway.callback')}</span> {connection.gatewayCallbackUrl}</p>
                          {selected === gatewayConnection && gatewayTrial === 'failed' ? <p role="alert" className="text-destructive">{t('organizationGateway.failed')}</p> : null}
                          {selected === gatewayConnection && gatewayTrial === 'cancelled' ? <p role="status">{t('organizationSamlAdmin.cancelled')}</p> : null}
                          {passedProbe && connection.health?.maskedSubject ? <p role="status">{t('organizationSamlAdmin.maskedSubject', { subject: connection.health.maskedSubject })}</p> : null}
                        </div>}
                        {protocol === 'CAS' && connection.casCallbackUrl ? <CallbackUrl url={connection.casCallbackUrl} /> : null}
                        {protocol === 'DINGTALK' && connection.dingtalkCallbackUrl
                          ? <DingtalkCallbackUrl url={connection.dingtalkCallbackUrl} /> : null}
                        {corporate && callbackUrl ? <CallbackUrl url={callbackUrl} provider={corporate} /> : null}
                        <div className="divide-y divide-border/60 [&>section+section]:mt-4 [&>section+section]:pt-4">
                          {active ? (
                            <ConnectionRevisionDetails
                              heading={activeHeading}
                              revision={active}
                              probe={activeIsLatest && protocol !== 'LDAP' ? latestProbe : undefined}
                              controls={<>{activeIsLatest ? latestControls : protocol === 'LDAP' && revisionControls(active, false)}{activeControls}</>}
                            />
                          ) : null}
                          {draft && !activeIsLatest ? (
                            <ConnectionRevisionDetails
                              heading={draftHeading}
                              revision={draft}
                              probe={protocol === 'LDAP' ? undefined : latestProbe}
                              controls={latestControls}
                            />
                          ) : null}
                        </div>
                        <div className="flex flex-wrap items-center justify-end gap-2">
                          <Button size="sm" variant="ghost" disabled={detail.isFetching || actionPending}
                            onClick={() => {
                              void detail.refetch()
                              if (showHistory && protocol === 'LDAP') void history.refetch()
                            }}>
                            <RefreshCw className="size-3.5" aria-hidden="true" />
                            {t('organizationConnections.refresh')}
                          </Button>
                          {canManage && connection.status !== 'DISABLED' ? (
                            <Button size="sm" variant="ghost" className={`${touchAction} text-destructive hover:text-destructive`} aria-haspopup="dialog" disabled={actionPending}
                              onClick={(event) => openConfirmation({ kind: 'disable', connectionId: selected, name: connectionName }, event.currentTarget)}>
                              {t('organizationConnections.action.disable')}
                            </Button>
                          ) : null}
                        </div>
                        {gateway && canManage ? (
                          <OrganizationSubjectRegistrations protocol="gateway" key={selected} organizationId={organizationId} connectionId={selected}
                            viewerId={viewerId} activeRevisionId={connection.status === 'ACTIVE' ? activeId : undefined} />
                        ) : null}
                        {protocol === 'LDAP' && canConfigureDirectory ? (
                          <LdapFromLogin key={selected} viewerId={viewerId} organizationId={organizationId} connectionId={selected} name={connectionName} />
                        ) : null}
                        {protocol === 'LDAP' && canManage ? (
                          <OrganizationLdapRegistrations key={selected} organizationId={organizationId} connectionId={selected}
                            viewerId={viewerId} activeRevisionId={connection.status === 'ACTIVE' ? activeId : undefined} />
                        ) : null}
                        {protocol === 'CAS' && canManage ? (
                          <OrganizationSubjectRegistrations protocol="cas" key={selected} organizationId={organizationId} connectionId={selected}
                            viewerId={viewerId} activeRevisionId={connection.status === 'ACTIVE' ? activeId : undefined} />
                        ) : null}
                        {protocol === 'FEISHU' && canManage ? (
                          <OrganizationSubjectRegistrations protocol="feishu" key={selected} organizationId={organizationId} connectionId={selected}
                            viewerId={viewerId} activeRevisionId={connection.status === 'ACTIVE' ? activeId : undefined} />
                        ) : null}
                        {workplace && canManage ? (
                          <OrganizationSubjectRegistrations protocol={workplace} key={selected} organizationId={organizationId} connectionId={selected}
                            viewerId={viewerId} activeRevisionId={connection.status === 'ACTIVE' ? activeId : undefined} />
                        ) : null}
                        {protocol === 'DINGTALK' && canManage ? (
                          <OrganizationSubjectRegistrations protocol="dingtalk" key={selected} organizationId={organizationId} connectionId={selected}
                            viewerId={viewerId} activeRevisionId={connection.status === 'ACTIVE' ? activeId : undefined} />
                        ) : null}
                        <ConfigurationDisclosure>
                          {active ? <RevisionConfiguration revision={active} heading={draft && !activeIsLatest ? activeHeading : undefined} /> : null}
                          {draft && !activeIsLatest ? <RevisionConfiguration revision={draft} heading={active ? draftHeading : undefined} /> : null}
                        </ConfigurationDisclosure>
                        {(gateway || protocol === 'CAS' || protocol === 'LDAP') && (draft?.revision ?? 0) > 1 ? (
                          <section className="flex flex-col gap-3 border-t border-border pt-3">
                            <Button size="sm" variant="outline" className="self-start" aria-expanded={showHistory} disabled={actionPending}
                              onClick={() => setShowHistory(!showHistory)}>{t('organizationLdapConnection.history')}</Button>
                            {showHistory ? (
                              <>
                                {history.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
                                {history.error ? (
                                  <div className="flex flex-wrap items-center gap-2">
                                    <p role="alert" className="text-sm text-destructive">{t('organizationLdapConnection.historyError')}</p>
                                    <Button size="sm" variant="outline" onClick={() => void history.refetch()}>{t('organizations.retry')}</Button>
                                  </div>
                                ) : null}
                                {history.isSuccess && historyItems.length === 0 ? (
                                  <p className="text-sm text-muted-foreground">{t('organizationLdapConnection.historyEmpty')}</p>
                                ) : null}
                                {historyItems.length > 0 ? (
                                  <div className="flex max-w-sm flex-col gap-1.5">
                                    <Label htmlFor={historySelectId}>{t('organizationLdapConnection.historyVersion')}</Label>
                                    <Select value={historic?.id ?? ''} onValueChange={setHistoryRevisionId} disabled={actionPending}>
                                      <SelectTrigger id={historySelectId}><SelectValue placeholder={t('organizationLdapConnection.chooseVersion')} /></SelectTrigger>
                                      <SelectContent>
                                        <SelectGroup>{historyItems.map((revision) => revision.id ? (
                                          <SelectItem key={revision.id} value={revision.id}>{t('organizationLdapConnection.version', { revision: revision.revision })}</SelectItem>
                                        ) : null)}</SelectGroup>
                                      </SelectContent>
                                    </Select>
                                  </div>
                                ) : null}
                                {historyPages > 1 || historyPage > 0 ? (
                                  <Pagination compact page={historyPage} totalPages={Math.max(historyPages, historyPage + 1)} disabled={history.isFetching || actionPending}
                                    onPageChange={(next) => { setHistoryPage(next); setHistoryRevisionId(undefined) }} />
                                ) : null}
                                {historic ? (
                                  <>
                                    <ConnectionRevisionDetails heading={t('organizationLdapConnection.version', { revision: historic.revision })}
                                      revision={historic} probe={protocol === 'LDAP' ? undefined : historyProbe}
                                      controls={gateway ? (draft && connection.status !== 'DISABLED' ? <GatewayEditor organizationId={organizationId} connectionId={selected}
                                        draft={draft} restore={historic} onSaved={refresh} /> : null) : revisionControls(historic, historyProbe.passed)} />
                                    <ConfigurationDisclosure><RevisionConfiguration revision={historic} /></ConfigurationDisclosure>
                                  </>
                                ) : null}
                              </>
                            ) : null}
                          </section>
                        ) : null}
                      </>
                    ) : null}
                  </div>
                ) : null}
                {canViewAudit && item.id && ['saml', 'dingtalk', 'wecom', 'gateway'].includes(item.adapterKey ?? '') ? (
                  <ConnectionAudit viewerId={viewerId} organizationId={organizationId} connectionId={item.id} />
                ) : null}
                {(item.adapterKey === 'ldap' || item.adapterKey === 'cas') && item.id ? (
                  <OrganizationLoginBindings protocol={item.adapterKey === 'cas' ? 'CAS' : 'LDAP'} viewerId={viewerId}
                    organizationId={organizationId} connectionId={item.id} canManage={canManage} />
                ) : null}
              </li>
            ))}
          </ul>
        ) : null}
        {totalPages > 1 ? (
          <div className="px-4 py-3 sm:px-5">
            <Pagination page={page} totalPages={totalPages} disabled={actionPending} onPageChange={(next) => { setSelected(undefined); setPage(next) }} />
          </div>
        ) : null}
      </Card>
      {visibleEditor ? (
        <ConnectionEditorDialog
          organizationId={organizationId}
          editor={visibleEditor}
          stale={!!staleEditor}
          onClose={() => setEditor(null)}
          restoreFocus={restoreFocus}
          onSaved={async (createdId) => {
            if (visibleEditor.kind === 'create') {
              setPage(0)
              setSelected(createdId)
            }
            await refresh()
            toast.success(t('organizationConnections.saved'))
            setEditor(null)
          }}
          onFailed={refresh}
        />
      ) : null}
      {visibleConfirmation ? (
        <ConfirmDialog
          open
          onOpenChange={(open) => { if (!open) setConfirmation(null) }}
          title={t(`organizationConnections.confirm.${visibleConfirmation.kind}`)}
          description={(
            <>
              {visibleConfirmation.kind === 'disable'
                ? t('organizationConnections.disableImpact', { name: visibleConfirmation.name })
                : visibleConfirmation.kind === 'resume'
                  ? t('organizationConnections.resumeImpact', { name: visibleConfirmation.name })
                  : visibleConfirmation.kind === 'activate' && visibleConfirmation.revision !== undefined
                    ? t('organizationLdapConnection.activateDescription', { name: visibleConfirmation.name, revision: visibleConfirmation.revision })
                    : visibleConfirmation.name}
              <span role="status" className={lifecycleFeedback === visibleConfirmation && lifecycleError ? 'mt-2 block break-words text-destructive' : 'sr-only'}>
                {lifecycleFeedback === visibleConfirmation ? lifecycleError : undefined}
              </span>
            </>
          )}
          confirmText={t(`organizationConnections.action.${visibleConfirmation.kind}`)}
          variant={visibleConfirmation.kind === 'disable' ? 'destructive' : 'default'}
          onCloseAutoFocus={restoreFocus}
          onConfirm={async () => {
            setFeedbackAction(visibleConfirmation.kind)
            try {
              await lifecycle.mutateAsync(visibleConfirmation)
            } catch { return false }
          }}
        />
      ) : null}
    </section>
  )
}

function DingtalkCallbackUrl({ url }: { url: string }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()
  const [copyError, setCopyError] = useState(false)

  return (
    <div className="space-y-2">
      <h4 className="text-sm font-semibold">{t('organizationDingtalk.callback')}</h4>
      <p className="text-sm text-muted-foreground">{t('organizationDingtalk.callbackHint')}</p>
      <div className="flex flex-wrap items-center gap-2">
        <code className="min-w-0 break-all rounded-md bg-muted px-2 py-1.5 text-xs">{url}</code>
        <Button type="button" size="sm" variant="outline" onClick={async () => {
          setCopyError(false)
          try { await copy(url) } catch { setCopyError(true) }
        }}>{t(copied ? 'organizationDingtalk.callbackCopied' : 'organizationDingtalk.copyCallback')}</Button>
      </div>
      {copyError ? <p role="alert" className="text-sm text-destructive">{t('organizationDingtalk.copyError')}</p> : null}
      <p className="text-sm text-muted-foreground">{t('organizationDingtalk.liveTestHint')}</p>
    </div>
  )
}

function OidcProviderGuide({ preset }: { preset: ReturnType<typeof findOidcProviderPreset> }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()
  const [copyError, setCopyError] = useState(false)
  const scopes = 'openid profile email'
  return (
    <div className="rounded-lg border border-border/60 bg-muted/30 p-3 text-sm">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h4 className="text-sm font-semibold">{t('organizationConnections.guideTitle')}</h4>
        <Button type="button" size="sm" variant="outline" onClick={async () => {
          setCopyError(false)
          try { await copy(scopes) } catch { setCopyError(true) }
        }}>{t(copied ? 'organizationConnections.guideScopesCopied' : 'organizationConnections.guideCopyScopes')}</Button>
      </div>
      <dl className="mt-3 grid gap-1.5 text-xs sm:grid-cols-[max-content_minmax(0,1fr)] sm:gap-x-3">
        <dt className="text-muted-foreground">{t('organizationConnections.guideIssuer')}</dt>
        <dd className="break-all">{preset.issuerTemplate || t('organizationConnections.guideIssuerHint')}</dd>
        <dt className="text-muted-foreground">{t('organizationConnections.guideScopes')}</dt>
        <dd><code>{scopes}</code></dd>
        <dt className="text-muted-foreground">{t('organizationConnections.guideMapping')}</dt>
        <dd>{t('organizationConnections.guideMappingValue')}</dd>
      </dl>
      {copyError ? <p role="alert" className="mt-2 text-xs text-destructive">{t('organizationConnections.guideCopyError')}</p> : null}
      <p className="mt-2 text-xs text-muted-foreground">{t('organizationConnections.guideCallbackNote')}</p>
    </div>
  )
}

function CallbackUrl({ url, provider }: { url: string; provider?: 'wecom' }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()
  const [copyError, setCopyError] = useState(false)

  return (
    <div className="space-y-2">
      <h4 className="text-sm font-semibold">{t(provider ? 'organizationWorkplace.callback' : 'organizationCas.callback')}</h4>
      <p className="text-sm text-muted-foreground">{t(provider ? `organizationWorkplace.${provider}.callbackHint` : 'organizationCas.callbackHint')}</p>
      <div className="flex flex-wrap items-center gap-2">
        <code className="min-w-0 break-all rounded-md bg-muted px-2 py-1.5 text-xs">{url}</code>
        <Button type="button" size="sm" variant="outline" onClick={async () => {
          setCopyError(false)
          try { await copy(url) } catch { setCopyError(true) }
        }}>{t(copied ? 'organizationCas.callbackCopied' : 'organizationCas.copyCallback')}</Button>
      </div>
      {copyError ? <p role="alert" className="text-sm text-destructive">{t('organizationCas.copyError')}</p> : null}
      <p className="text-sm text-muted-foreground">{t(provider ? 'organizationWorkplace.liveTestHint' : 'organizationCas.liveTestHint')}</p>
    </div>
  )
}

function probeFailureHint(reason: string | null | undefined) {
  switch (reason) {
    case 'BLOCKED': return 'organizationConnections.probeFailure.blocked'
    case 'TIMEOUT': return 'organizationConnections.probeFailure.timeout'
    case 'UPSTREAM_UNAVAILABLE': return 'organizationConnections.probeFailure.unavailable'
    case 'INVALID_METADATA': return 'organizationConnections.probeFailure.invalidMetadata'
    default: return undefined
  }
}

const ldapTextFields = [
  { name: 'authority', maxLength: 128, required: true },
  { name: 'url', maxLength: 512, required: true },
  { name: 'baseDn', maxLength: 512, required: true },
  { name: 'loginAttribute', maxLength: 64, required: false },
  { name: 'bindDn', maxLength: 512, required: true },
] as const

const casTextFields = [
  { name: 'authority', maxLength: 128, required: true },
  { name: 'serverUrl', maxLength: 512, required: true },
  { name: 'subjectAttribute', maxLength: 128, required: false },
] as const

function CasConfigurationDetails({ configuration }: { configuration: CasConnectionConfiguration }) {
  const { t } = useTranslation()
  return (
    <>
      <dt className="text-muted-foreground">{t('organizationCas.version')}</dt>
      <dd>{t(`organizationCas.versions.${configuration.version}`)}</dd>
      {casTextFields.map(({ name }) => (
        <Fragment key={name}>
          <dt className="text-muted-foreground">{t(`organizationCas.fields.${name}`)}</dt>
          <dd className="break-all">{configuration[name] || (name === 'subjectAttribute' ? t('organizationCas.principal') : '')}</dd>
        </Fragment>
      ))}
    </>
  )
}

function FeishuConfigurationDetails({ configuration }: { configuration: FeishuConnectionConfiguration }) {
  const { t } = useTranslation()
  return (
    <>
      <dt className="text-muted-foreground">{t('organizationFeishu.appId')}</dt>
      <dd className="break-all font-mono text-xs">{configuration.appId}</dd>
      <dt className="text-muted-foreground">{t('organizationFeishu.tenantKeys')}</dt>
      <dd className="break-all">{configuration.tenantKeys?.length ? configuration.tenantKeys.join(', ') : t('organizationFeishu.anyTenant')}</dd>
      {configuration.authorizeUri ? <>
        <dt className="text-muted-foreground">{t('organizationFeishu.authorizeUri')}</dt>
        <dd className="break-all">{configuration.authorizeUri}</dd>
      </> : null}
      {configuration.tokenUri ? <>
        <dt className="text-muted-foreground">{t('organizationFeishu.tokenUri')}</dt>
        <dd className="break-all">{configuration.tokenUri}</dd>
      </> : null}
      {configuration.userInfoUri ? <>
        <dt className="text-muted-foreground">{t('organizationFeishu.userInfoUri')}</dt>
        <dd className="break-all">{configuration.userInfoUri}</dd>
      </> : null}
    </>
  )
}

function DingtalkConfigurationDetails({ configuration }: { configuration: DingTalkConnectionConfiguration }) {
  const { t } = useTranslation()
  const fields = ['authorizeUri', 'tokenUri', 'userInfoUri', 'corpTokenUri', 'corpMemberUri'] as const
  return (
    <>
      <dt className="text-muted-foreground">{t('organizationDingtalk.appKey')}</dt>
      <dd className="break-all font-mono text-xs">{configuration.appKey}</dd>
      {fields.map((name) => configuration[name] ? (
        <Fragment key={name}>
          <dt className="text-muted-foreground">{t(`organizationDingtalk.${name}`)}</dt>
          <dd className="break-all">{configuration[name]}</dd>
        </Fragment>
      ) : null)}
    </>
  )
}

function DirectoryConfigurationDetails({ configuration }: { configuration: LdapConnectionConfiguration }) {
  const { t } = useTranslation()
  const mapping = ldapMapping(configuration)
  return (
    <>
      <dt className="text-muted-foreground">{t('organizationLdapConnection.directoryType')}</dt>
      <dd>{t(`organizationLdapConnection.types.${configuration.directoryType}`)}</dd>
      <dt className="text-muted-foreground">{t('organizationLdapConnection.subject')}</dt>
      <dd>{mapping.subject || t('ldapSync.approvedSubject')}</dd>
      {ldapTextFields.map(({ name }) => (
        <Fragment key={name}>
          <dt className="text-muted-foreground">{t(`organizationLdapConnection.fields.${name}`)}</dt>
          <dd className="break-all">{name === 'loginAttribute' ? mapping.login : configuration[name]}</dd>
        </Fragment>
      ))}
    </>
  )
}

function ConfigurationDisclosure({ children }: { children: ReactNode }) {
  const { t } = useTranslation()
  return (
    <details className="border-t border-border/60">
      <summary className="cursor-pointer rounded-sm py-3 text-sm font-medium focus-visible:outline focus-visible:outline-2 focus-visible:outline-ring">
        {t('organizationConnections.configurationDetails')}
      </summary>
      <div className="space-y-4 pb-2">{children}</div>
    </details>
  )
}

function RevisionConfiguration({ revision, heading }: { revision: Draft; heading?: string }) {
  const { t } = useTranslation()
  const workplace = revision.wecomConfiguration
  return (
    <div className="min-w-0 space-y-2">
      {heading ? <h5 className="text-sm font-medium">{heading}</h5> : null}
      <dl className="grid gap-y-2 text-sm sm:grid-cols-[max-content_minmax(0,1fr)] sm:gap-x-4">
        {revision.gatewayConfiguration ? <GatewayConfigurationDetails configuration={revision.gatewayConfiguration} />
          : revision.casConfiguration ? <CasConfigurationDetails configuration={revision.casConfiguration} />
          : revision.feishuConfiguration ? <FeishuConfigurationDetails configuration={revision.feishuConfiguration} />
          : revision.dingtalkConfiguration ? <DingtalkConfigurationDetails configuration={revision.dingtalkConfiguration} />
            : workplace ? (
              <>
                <dt className="text-muted-foreground">{t('organizationWorkplace.corpId')}</dt>
                <dd className="break-all">{workplace.corpId}</dd>
                <dt className="text-muted-foreground">{t('organizationWorkplace.wecom.appId')}</dt>
                <dd className="break-all">{workplace.appId}</dd>
              </>
            ) : revision.ldapConfiguration ? <DirectoryConfigurationDetails configuration={revision.ldapConfiguration} /> : (
          <>
            <dt className="text-muted-foreground">{t('organizationConnections.issuer')}</dt>
            <dd className="break-all">{revision.issuer}</dd>
            <dt className="text-muted-foreground">{t('organizationConnections.clientId')}</dt>
            <dd className="break-all">{revision.clientId}</dd>
          </>
        )}
      </dl>
    </div>
  )
}

function ConnectionRevisionDetails({ heading, revision, probe, controls }: {
  heading: string
  revision: Draft
  probe?: { failed: boolean; passed: boolean; failureReason?: string | null; trialRequired?: boolean; maskedSubject?: string }
  controls: ReactNode
}) {
  const { t } = useTranslation()
  const headingId = useId()
  const corporate = revision.wecomConfiguration
  const failureHint = probe?.failed ? (revision.casConfiguration ? 'organizationCas.probeError'
    : revision.feishuConfiguration ? 'organizationFeishu.probeError'
    : revision.dingtalkConfiguration ? 'organizationDingtalk.probeError'
      : corporate ? 'organizationWorkplace.probeError'
        : revision.ldapConfiguration ? 'organizationLdapConnection.probeError' : probeFailureHint(probe.failureReason)) : undefined
  return (
    <section aria-labelledby={headingId} className="min-w-0 space-y-3">
      <h4 id={headingId} className="text-sm font-semibold">{heading}</h4>
      {(!revision.casConfiguration && !revision.gatewayConfiguration) || probe ? <dl className="grid gap-y-2 text-sm sm:grid-cols-[max-content_minmax(0,1fr)] sm:gap-x-4">
        {!revision.casConfiguration && !revision.gatewayConfiguration ? (
          <>
            <dt className="text-muted-foreground">{t(revision.feishuConfiguration ? 'organizationFeishu.appSecret'
              : revision.dingtalkConfiguration ? 'organizationDingtalk.appSecret'
                : corporate ? 'organizationFeishu.appSecret'
              : revision.ldapConfiguration ? 'organizationLdapConnection.secret' : 'organizationConnections.secret')}</dt>
            <dd>{t(revision.secretConfigured ? 'organizationConnections.secretReady' : 'organizationConnections.secretMissing')}</dd>
          </>
        ) : null}
        {probe ? (
          <>
            <dt className="text-muted-foreground">{t('organizationConnections.test')}</dt>
            <dd className={probe.failed ? 'text-destructive' : undefined}>
              {t(probe.failed ? 'organizationConnections.probeFailed'
                : probe.trialRequired ? 'organizationWorkplace.trialRequired' : probe.passed ? 'organizationConnections.probePassed' : 'organizationConnections.probeRequired')}
              {probe.maskedSubject ? <p className="break-all text-xs text-muted-foreground">{t('organizationWorkplace.testedBy', { subject: probe.maskedSubject })}</p> : null}
              {failureHint ? <p className="mt-1 text-xs text-muted-foreground">{t(failureHint)}</p> : null}
            </dd>
          </>
        ) : null}
      </dl> : null}
      {controls ? <div className="flex flex-wrap items-center gap-2">{controls}</div> : null}
    </section>
  )
}

function ConnectionEditorDialog({ organizationId, editor, stale, onClose, restoreFocus, onSaved, onFailed }: {
  organizationId: string
  editor: ConnectionEditor
  stale: boolean
  onClose: () => void
  restoreFocus: (event: Event) => void
  onSaved: (createdId?: string) => Promise<void>
  onFailed: () => Promise<void>
}) {
  const { t } = useTranslation()
  const id = useId()
  const isLdap = editor.protocol === 'LDAP'
  const isCas = editor.protocol === 'CAS'
  const isFeishu = editor.protocol === 'FEISHU'
  const provider = corporateProvider(editor.protocol)
  const isDingtalk = editor.protocol === 'DINGTALK'
  const previous = editor.kind === 'create' ? undefined : editor.draft.wecomConfiguration
  const [corpId, setCorpId] = useState(previous?.corpId ?? '')
  const [appId, setAppId] = useState(previous?.appId ?? '')
  const casDraft = editor.kind === 'revise' ? editor.draft.casConfiguration : undefined
  const feishuDraft = editor.kind === 'revise' ? editor.draft.feishuConfiguration : undefined
  const dingtalkDraft = editor.kind === 'revise' ? editor.draft.dingtalkConfiguration : undefined
  const [cas, setCas] = useState<CasConnectionConfiguration>(() => casDraft
    ?? { authority: '', serverUrl: '', version: 'CAS_3_0' })
  const [ldap, setLdap] = useState<LdapConnectionConfiguration>(() => {
    if (editor.kind === 'revise') {
      // Keep the latest draft ID for concurrency even when the active configuration must seed the form.
      const source = conflictsWithLdapIdentity(editor.draft, editor.activeLdap) ? editor.activeLdap : editor.draft
      if (source?.ldapConfiguration) return source.ldapConfiguration
    }
    return { authority: '', url: '', directoryType: 'OPENLDAP', baseDn: '', loginAttribute: '', bindDn: '' }
  })
  const lockedDirectory = editor.kind === 'revise' && !!editor.activeLdap
  const authentik = ldap.directoryType === 'AUTHENTIK'
  const mapping = ldapMapping(ldap)
  const [feishu, setFeishu] = useState<FeishuConnectionConfiguration>(() => feishuDraft
    ? { ...feishuDraft, tenantKeys: [...(feishuDraft.tenantKeys ?? [])] }
    : { appId: '', tenantKeys: [] })
  const [dingtalk, setDingtalk] = useState<DingTalkConnectionConfiguration>(() => dingtalkDraft
    ? { ...dingtalkDraft }
    : { appKey: '' })
  const [tenantKeys, setTenantKeys] = useState(() => (feishuDraft?.tenantKeys ?? []).join(', '))
  const [displayName, setDisplayName] = useState('')
  const [issuer, setIssuer] = useState(editor.kind === 'create' ? '' : editor.draft.issuer ?? '')
  const [clientId, setClientId] = useState(editor.kind === 'create' ? '' : editor.draft.clientId ?? '')
  const [providerPreset, setProviderPreset] = useState('generic')
  const selectedProviderPreset = findOidcProviderPreset(providerPreset)
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const pendingRef = useRef(false)
  const secretInput = useRef<HTMLInputElement>(null)
  const secretAction = provider || isFeishu ? 'organizationFeishu.writeSecret'
    : isDingtalk ? 'organizationDingtalk.writeSecret'
      : isLdap ? 'organizationLdapConnection.writeSecret' : 'organizationConnections.writeSecret'
  const title = t(editor.kind === 'create'
    ? (provider ? `organizationWorkplace.${provider}.create` : isCas ? 'organizationCas.create' : isFeishu ? 'organizationFeishu.create'
      : isDingtalk ? 'organizationDingtalk.create' : isLdap ? 'organizationLdapConnection.create' : 'organizationConnections.create')
    : editor.kind === 'revise' ? 'organizationConnections.edit' : secretAction)
  const configurationReady = isCas ? !!cas.authority?.trim() && !!cas.serverUrl?.trim() && !!cas.version
    : provider ? !!corpId.trim() && !!appId.trim() && (provider !== 'wecom' || /^[1-9]\d*$/.test(appId.trim()))
    : isFeishu ? !!feishu.appId.trim() && tenantKeys.split(/[,\s]+/).filter(Boolean).length <= 20
    : isDingtalk ? !!dingtalk.appKey.trim()
    : isLdap
    ? ldapTextFields.every(({ name, required }) => !required || ldap[name]?.trim()) && !!ldap.directoryType
      && (ldap.directoryType !== 'CUSTOM' || !!ldap.loginAttribute?.trim())
    : !!issuer.trim() && !!clientId.trim()
  const blocked = stale || pending

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (stale || pendingRef.current) return
    if (editor.kind !== 'secret' && (!configurationReady || (editor.kind === 'create' && !displayName.trim()))) return
    pendingRef.current = true
    setPending(true)
    setError('')
    try {
      const configuration: LdapConnectionConfiguration | undefined = isLdap && editor.kind !== 'secret' ? {
        authority: ldap.authority?.trim() ?? '', url: ldap.url?.trim() ?? '', directoryType: ldap.directoryType,
        baseDn: ldap.baseDn?.trim() ?? '', loginAttribute: authentik ? mapping.login : ldap.loginAttribute?.trim() || undefined, bindDn: ldap.bindDn?.trim() ?? '',
      } : undefined
      const feishuConfiguration: FeishuConnectionConfiguration | undefined = isFeishu ? {
        appId: feishu.appId.trim(),
        tenantKeys: tenantKeys.trim() ? tenantKeys.split(/[,\s]+/).filter(Boolean) : [],
        authorizeUri: feishu.authorizeUri?.trim() || undefined,
        tokenUri: feishu.tokenUri?.trim() || undefined,
        userInfoUri: feishu.userInfoUri?.trim() || undefined,
      } : undefined
      const dingtalkConfiguration: DingTalkConnectionConfiguration | undefined = isDingtalk ? {
        appKey: dingtalk.appKey.trim(),
        authorizeUri: dingtalk.authorizeUri?.trim() || undefined,
        tokenUri: dingtalk.tokenUri?.trim() || undefined,
        userInfoUri: dingtalk.userInfoUri?.trim() || undefined,
        corpTokenUri: dingtalk.corpTokenUri?.trim() || undefined,
        corpMemberUri: dingtalk.corpMemberUri?.trim() || undefined,
      } : undefined
      const casConfiguration: CasConnectionConfiguration | undefined = isCas ? {
        authority: cas.authority?.trim() ?? '', serverUrl: cas.serverUrl?.trim() ?? '', version: cas.version,
        subjectAttribute: cas.version === 'CAS_3_0' ? cas.subjectAttribute?.trim() || undefined : undefined,
      } : undefined
      const workplace = { corpId: corpId.trim(), appId: appId.trim() }
      let createdId: string | undefined
      if (editor.kind === 'create') {
        if (provider) createdId = (await organizationConnectionApi.createWorkplace(organizationId, provider, { displayName: displayName.trim(), configuration: workplace })).id
        else if (casConfiguration) await organizationConnectionApi.createCas(organizationId, { displayName: displayName.trim(), configuration: casConfiguration })
        else if (feishuConfiguration) await organizationConnectionApi.createFeishu(organizationId, { displayName: displayName.trim(), configuration: feishuConfiguration })
        else if (dingtalkConfiguration) await organizationConnectionApi.createDingtalk(organizationId, { displayName: displayName.trim(), configuration: dingtalkConfiguration })
        else if (configuration) await organizationConnectionApi.createLdap(organizationId, { displayName: displayName.trim(), configuration })
        else await organizationConnectionApi.create(organizationId, { displayName: displayName.trim(), issuer: issuer.trim(), clientId: clientId.trim() })
      } else if (editor.draft.id) {
        if (editor.kind === 'revise') {
          const expectedRevisionId = editor.draft.id
          if (provider) await organizationConnectionApi.reviseWorkplace(organizationId, editor.connectionId, provider, { expectedRevisionId, configuration: workplace })
          else if (casConfiguration) await organizationConnectionApi.reviseCas(organizationId, editor.connectionId, { expectedRevisionId, configuration: casConfiguration })
          else if (feishuConfiguration) await organizationConnectionApi.reviseFeishu(organizationId, editor.connectionId, { expectedRevisionId, configuration: feishuConfiguration })
          else if (dingtalkConfiguration) await organizationConnectionApi.reviseDingtalk(organizationId, editor.connectionId, { expectedRevisionId, configuration: dingtalkConfiguration })
          else if (configuration) await organizationConnectionApi.reviseLdap(organizationId, editor.connectionId, { expectedRevisionId, configuration })
          else await organizationConnectionApi.revise(organizationId, editor.connectionId, { expectedRevisionId, issuer: issuer.trim(), clientId: clientId.trim() })
        } else if (secretInput.current?.value) {
          const clientSecret = secretInput.current.value
          secretInput.current.value = ''
          await organizationConnectionApi.writeSecret(organizationId, editor.connectionId, editor.draft.id, { clientSecret })
        } else {
          return
        }
      } else {
        return
      }
      await onSaved(createdId)
    } catch (cause) {
      // Credential submissions never surface a raw error that could contain the input.
      setError(editor.kind !== 'secret' && cause instanceof Error ? cause.message : t('organizationConnections.secretError'))
      await onFailed()
    } finally {
      pendingRef.current = false
      setPending(false)
    }
  }

  return (
    <Dialog open onOpenChange={(open) => { if (!open && !pendingRef.current) onClose() }}>
      <DialogContent className="max-h-[calc(100dvh-2rem)] grid-rows-[auto_minmax(0,1fr)_auto] gap-3 overflow-hidden p-4 sm:gap-5 sm:p-6"
        hideClose={pending} onCloseAutoFocus={restoreFocus}>
        <DialogHeader className="pr-8 text-left">
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription>{t(editor.kind === 'secret'
            ? (provider ? 'organizationWorkplace.secretHint' : isFeishu ? 'organizationFeishu.secretHint'
              : isDingtalk ? 'organizationDingtalk.secretHint'
                : isLdap ? 'organizationLdapConnection.secretHint' : 'organizationConnections.secretHint')
            : 'organizationConnections.draftHint')}</DialogDescription>
        </DialogHeader>
        <form id={`${id}-form`} className="min-h-0 space-y-4 overflow-y-auto overscroll-contain p-1" onSubmit={(event) => void submit(event)}>
          {editor.kind === 'secret' ? (
            <>
              <div className="rounded-lg bg-muted/60 p-3"><RevisionConfiguration revision={editor.draft} /></div>
              <div className="space-y-2">
                <Label htmlFor={`${id}-secret`}>{t(isFeishu || provider ? 'organizationFeishu.appSecret'
                  : isDingtalk ? 'organizationDingtalk.appSecret'
                    : isLdap ? 'organizationLdapConnection.secret' : 'organizationConnections.secret')}</Label>
                <Input ref={secretInput} id={`${id}-secret`} type="password" autoComplete="new-password" required
                  maxLength={4096} disabled={blocked} aria-invalid={!!error} aria-describedby={error ? `${id}-error` : undefined} />
              </div>
            </>
          ) : (
            <>
              {editor.kind === 'create' ? <div className="space-y-2">
                <Label htmlFor={`${id}-name`}>{t('organizationConnections.name')}</Label>
                <Input id={`${id}-name`} value={displayName} onChange={(event) => setDisplayName(event.target.value)}
                  maxLength={128} disabled={blocked} required />
              </div> : null}
              {provider ? (
                <>
                  <div className="space-y-2">
                    <Label htmlFor={`${id}-corp`}>{t('organizationWorkplace.corpId')}</Label>
                    <Input id={`${id}-corp`} value={corpId} onChange={event => setCorpId(event.target.value)}
                      required autoComplete="off" spellCheck={false} disabled={blocked} readOnly={!!previous} />
                  </div>
                  <div className="space-y-2">
                    <Label htmlFor={`${id}-app`}>{t(`organizationWorkplace.${provider}.appId`)}</Label>
                    <Input id={`${id}-app`} value={appId} onChange={event => setAppId(event.target.value)} required
                      inputMode={provider === 'wecom' ? 'numeric' : 'text'} autoComplete="off" spellCheck={false} disabled={blocked}
                      readOnly={!!previous} aria-describedby={`${id}-app-hint`} />
                    <p id={`${id}-app-hint`} className="text-xs text-muted-foreground">{t(previous ? 'organizationWorkplace.fixed' : `organizationWorkplace.${provider}.hint`)}</p>
                  </div>
                </>
              ) : isFeishu ? (
                <>
                  <div className="space-y-2">
                    <Label htmlFor={`${id}-feishu-app`}>{t('organizationFeishu.appId')}</Label>
                    <Input id={`${id}-feishu-app`} value={feishu.appId} maxLength={64} autoComplete="off" spellCheck={false}
                      required disabled={blocked} readOnly={editor.kind === 'revise'}
                      onChange={(event) => setFeishu({ ...feishu, appId: event.target.value })} placeholder="cli_..." />
                    <p className="text-xs text-muted-foreground">{t('organizationFeishu.appIdHint')}</p>
                  </div>
                  <div className="space-y-2">
                    <Label htmlFor={`${id}-feishu-tenants`}>{t('organizationFeishu.tenantKeys')}</Label>
                    <Input id={`${id}-feishu-tenants`} value={tenantKeys} maxLength={2600} autoComplete="off" spellCheck={false}
                      disabled={blocked} onChange={(event) => setTenantKeys(event.target.value)} placeholder={t('organizationFeishu.tenantKeysPlaceholder')} />
                    <p className="text-xs text-muted-foreground">{t('organizationFeishu.tenantKeysHint')}</p>
                  </div>
                  <details className="rounded-lg border border-border/60 px-3 py-2">
                    <summary className="cursor-pointer text-sm font-medium">{t('organizationFeishu.advanced')}</summary>
                    <div className="space-y-3 pt-3">
                      {(['authorizeUri', 'tokenUri', 'userInfoUri'] as const).map((name) => (
                        <div className="space-y-2" key={name}>
                          <Label htmlFor={`${id}-feishu-${name}`}>{t(`organizationFeishu.${name}`)}</Label>
                          <Input id={`${id}-feishu-${name}`} type="url" value={feishu[name] ?? ''} maxLength={512}
                            disabled={blocked} placeholder="https://" onChange={(event) => setFeishu({ ...feishu, [name]: event.target.value })} />
                        </div>
                      ))}
                      <p className="text-xs text-muted-foreground">{t('organizationFeishu.advancedHint')}</p>
                    </div>
                  </details>
                </>
              ) : isDingtalk ? (
                <>
                  <div className="space-y-2">
                    <Label htmlFor={`${id}-dingtalk-key`}>{t('organizationDingtalk.appKey')}</Label>
                    <Input id={`${id}-dingtalk-key`} value={dingtalk.appKey} maxLength={128} autoComplete="off" spellCheck={false}
                      required disabled={blocked} readOnly={editor.kind === 'revise'}
                      onChange={(event) => setDingtalk({ ...dingtalk, appKey: event.target.value })} placeholder={t('organizationDingtalk.appKeyPlaceholder')} />
                    <p className="text-xs text-muted-foreground">{t('organizationDingtalk.appKeyHint')}</p>
                  </div>
                  <details className="rounded-lg border border-border/60 px-3 py-2">
                    <summary className="cursor-pointer text-sm font-medium">{t('organizationDingtalk.advanced')}</summary>
                    <div className="space-y-3 pt-3">
                      {(['authorizeUri', 'tokenUri', 'userInfoUri', 'corpTokenUri', 'corpMemberUri'] as const).map((name) => (
                        <div className="space-y-2" key={name}>
                          <Label htmlFor={`${id}-dingtalk-${name}`}>{t(`organizationDingtalk.${name}`)}</Label>
                          <Input id={`${id}-dingtalk-${name}`} type="url" value={dingtalk[name] ?? ''} maxLength={512}
                            disabled={blocked} placeholder="https://" onChange={(event) => setDingtalk({ ...dingtalk, [name]: event.target.value })} />
                        </div>
                      ))}
                      <p className="text-xs text-muted-foreground">{t('organizationDingtalk.advancedHint')}</p>
                    </div>
                  </details>
                </>
              ) : isCas ? (
                <>
                  <div className="space-y-2">
                    <Label htmlFor={`${id}-cas-version`}>{t('organizationCas.version')}</Label>
                    <Select value={cas.version} disabled={blocked} onValueChange={(version) => {
                      if (version === 'CAS_2_0' || version === 'CAS_3_0') setCas((current) => ({ ...current, version }))
                    }}>
                      <SelectTrigger id={`${id}-cas-version`}><SelectValue /></SelectTrigger>
                      <SelectContent>
                        <SelectItem value="CAS_3_0">{t('organizationCas.versions.CAS_3_0')}</SelectItem>
                        <SelectItem value="CAS_2_0" disabled={!!casDraft?.subjectAttribute}>{t('organizationCas.versions.CAS_2_0')}</SelectItem>
                      </SelectContent>
                    </Select>
                  </div>
                  {casTextFields.map(({ name, maxLength, required }) => name !== 'subjectAttribute' || cas.version === 'CAS_3_0' ? (
                    <div className="space-y-2" key={name}>
                      <Label htmlFor={`${id}-cas-${name}`}>{t(`organizationCas.fields.${name}`)}</Label>
                      <Input id={`${id}-cas-${name}`} type={name === 'serverUrl' ? 'url' : 'text'} value={cas[name] ?? ''}
                        required={required} maxLength={maxLength} autoComplete="off" disabled={blocked}
                        readOnly={editor.kind === 'revise' && name !== 'serverUrl'}
                        placeholder={name === 'serverUrl' ? 'https://' : name === 'subjectAttribute' ? t('organizationCas.principal') : undefined}
                        onChange={(event) => setCas({ ...cas, [name]: event.target.value })} />
                    </div>
                  ) : null)}
                  <p className="text-sm text-muted-foreground">{t(editor.kind === 'revise' ? 'organizationCas.revisionHint' : 'organizationCas.subjectHint')}</p>
                </>
              ) : isLdap ? (
                <>
                  <div className="flex flex-col gap-1.5">
                    <Label htmlFor={`${id}-type`}>{t('organizationLdapConnection.directoryType')}</Label>
                    <Select value={ldap.directoryType} disabled={blocked || lockedDirectory} onValueChange={(directoryType) => {
                      if (directoryType === 'OPENLDAP' || directoryType === 'ACTIVE_DIRECTORY' || directoryType === 'AUTHENTIK' || directoryType === 'CUSTOM') {
                        setLdap((current) => ({ ...current, directoryType, loginAttribute: directoryType === 'AUTHENTIK' ? 'cn' : '' }))
                      }
                    }}>
                      <SelectTrigger id={`${id}-type`}><SelectValue /></SelectTrigger>
                      <SelectContent><SelectGroup>
                        <SelectItem value="OPENLDAP">{t('organizationLdapConnection.types.OPENLDAP')}</SelectItem>
                        <SelectItem value="ACTIVE_DIRECTORY">{t('organizationLdapConnection.types.ACTIVE_DIRECTORY')}</SelectItem>
                        <SelectItem value="AUTHENTIK">{t('organizationLdapConnection.types.AUTHENTIK')}</SelectItem>
                        <SelectItem value="CUSTOM">{t('organizationLdapConnection.types.CUSTOM')}</SelectItem>
                      </SelectGroup></SelectContent>
                    </Select>
                    <p className="text-xs text-muted-foreground">{t(`organizationLdapConnection.mapping.${ldap.directoryType}`)}</p>
                    {lockedDirectory ? <p className="text-xs text-muted-foreground">{t('organizationLdapConnection.locked')}</p> : null}
                  </div>
                  {ldapTextFields.map(({ name, maxLength, required }) => (
                    <div className="flex flex-col gap-1.5" key={name}>
                      <Label htmlFor={`${id}-${name}`}>{t(`organizationLdapConnection.fields.${name}`)}</Label>
                      <Input id={`${id}-${name}`} type={name === 'url' ? 'url' : 'text'} value={name === 'loginAttribute' && authentik ? mapping.login : ldap[name] ?? ''}
                        required={required || (ldap.directoryType === 'CUSTOM' && name === 'loginAttribute')}
                        readOnly={(lockedDirectory && name === 'authority') || (authentik && name === 'loginAttribute')}
                        aria-describedby={authentik && name === 'baseDn' ? `${id}-baseHint` : undefined}
                        autoComplete="off" maxLength={maxLength} disabled={blocked} onChange={(event) => setLdap({ ...ldap, [name]: event.target.value })}
                        placeholder={name === 'url' ? 'ldaps://' : name === 'loginAttribute' ? mapping.login : undefined} />
                      {authentik && name === 'baseDn' ? (
                        <p id={`${id}-baseHint`} className="break-words text-xs text-muted-foreground">{t('organizationLdapConnection.baseHint')}</p>
                      ) : null}
                    </div>
                  ))}
                </>
              ) : (
                <>
                  {editor.kind === 'create' ? (
                    <div className="space-y-2">
                      <Label htmlFor={`${id}-provider-preset`}>{t('organizationConnections.providerPreset')}</Label>
                      <Select value={providerPreset} disabled={blocked} onValueChange={(nextId) => {
                        const next = findOidcProviderPreset(nextId)
                        const previous = selectedProviderPreset
                        const previousLabel = previous.labelKey ? t(previous.labelKey) : previous.label
                        const nextLabel = next.labelKey ? t(next.labelKey) : next.label ?? ''
                        setProviderPreset(next.id)
                        if (!displayName.trim() || displayName === previousLabel) setDisplayName(next.id === 'generic' ? '' : nextLabel)
                        if (!issuer.trim() || issuer === previous.issuerTemplate) setIssuer(next.issuerTemplate)
                      }}>
                        <SelectTrigger id={`${id}-provider-preset`}><SelectValue /></SelectTrigger>
                        <SelectContent>
                          {oidcProviderPresets.map((preset) => (
                            <SelectItem key={preset.id} value={preset.id}>
                              {preset.labelKey ? t(preset.labelKey) : preset.label}
                            </SelectItem>
                          ))}
                        </SelectContent>
                      </Select>
                      <p className="text-xs text-muted-foreground">{t('organizationConnections.providerPresetHint')}</p>
                    </div>
                  ) : null}
                  <div className="space-y-2">
                    <Label htmlFor={`${id}-issuer`}>{t('organizationConnections.issuer')}</Label>
                    <Input id={`${id}-issuer`} type="url" value={issuer} onChange={(event) => setIssuer(event.target.value)}
                      maxLength={512} disabled={blocked} placeholder="https://" required />
                  </div>
                  <div className="space-y-2">
                    <Label htmlFor={`${id}-client`}>{t('organizationConnections.clientId')}</Label>
                    <Input id={`${id}-client`} value={clientId} onChange={(event) => setClientId(event.target.value)}
                      maxLength={256} disabled={blocked} autoComplete="off" required />
                  </div>
                  <OidcProviderGuide preset={selectedProviderPreset} />
                </>
              )}
            </>
          )}
        </form>
        <div className="space-y-2 border-t border-border/60 pt-3">
          {stale || error ? <p id={`${id}-error`} role="alert" className="break-words text-sm text-destructive">
            {stale ? t('organizationConnections.staleDraft') : error}
          </p> : null}
          <DialogFooter className="flex-row flex-wrap justify-end">
            <Button type="button" variant="outline" className={touchAction} disabled={pending} onClick={onClose}>{t('dialog.cancel')}</Button>
            <Button type="submit" form={`${id}-form`} className={touchAction} disabled={blocked || (editor.kind !== 'secret' && (!configurationReady
              || (editor.kind === 'create' && !displayName.trim())))}>
              {t(pending ? 'dialog.processing' : editor.kind === 'secret' ? secretAction : 'organizationConnections.saveDraft')}
            </Button>
          </DialogFooter>
        </div>
      </DialogContent>
    </Dialog>
  )
}
