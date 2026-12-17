import type { OrganizationDetailSearch } from '@/app/router'
import { useMutation, useQuery } from '@tanstack/react-query'
import { useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Plus } from 'lucide-react'
import { organizationConnectionApi, type OrganizationLoginConnection } from '@/api/client'
import { samlAdminApi } from '@/api/organization-saml'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Pagination } from '@/shared/components/pagination'
import { toRouterPath } from '@/shared/lib/base-path'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { CertificateDetails, SamlMetadataForm } from './organization-saml-metadata'
import { OrganizationSubjectRegistrations } from './organization-subject-registrations'

const ns = 'organizationSamlAdmin'
const localMutation = { retry: false, gcTime: 0, meta: { skipGlobalErrorHandler: true } }
type Revision = NonNullable<OrganizationLoginConnection['latestRevision']>
type Action = 'rotate' | 'revoke' | 'rollback' | 'activate' | 'suspend' | 'resume' | 'disable'

export function SamlConnectionCreate({ organizationId, onSaved }: { organizationId: string; onSaved: (id?: string) => Promise<void> }) {
  const { t } = useTranslation()
  const id = useId()
  const [open, setOpen] = useState(false)
  const [name, setName] = useState('')
  const save = useMutation({ ...localMutation, mutationFn: () => samlAdminApi.create(organizationId, name.trim()),
    onSuccess: async result => { await onSaved(result.id); setOpen(false) } })
  return <Dialog open={open} onOpenChange={value => { if (!save.isPending) { setOpen(value); setName(''); save.reset() } }}>
    <DialogTrigger asChild><Button variant="outline" className="min-h-11 sm:min-h-0"><Plus className="size-4" aria-hidden="true" />{t(`${ns}.create`)}</Button></DialogTrigger>
    <DialogContent><DialogHeader><DialogTitle>{t(`${ns}.create`)}</DialogTitle><DialogDescription>{t(`${ns}.createHint`)}</DialogDescription></DialogHeader>
      <form className="space-y-4" onSubmit={e => { e.preventDefault(); if (name.trim() && !save.isPending) save.mutate() }}>
        <Label htmlFor={id}>{t('organizationConnections.name')}</Label><Input id={id} value={name} maxLength={128} required autoComplete="off"
          disabled={save.isPending} onChange={e => setName(e.target.value)} />
        {save.error ? <p role="alert" className="text-sm text-destructive">{save.error.message}</p> : null}
        <DialogFooter><Button variant="outline" type="button" disabled={save.isPending} onClick={() => setOpen(false)}>{t('dialog.cancel')}</Button>
          <Button disabled={save.isPending || !name.trim()}>{t(save.isPending ? 'dialog.processing' : 'organizationConnections.saveDraft')}</Button></DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
}

function CopyValue({ label, value }: { label: string; value: string }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()
  const [failed, setFailed] = useState(false)
  return <div className="space-y-1"><dt className="text-sm font-medium">{label}</dt>
    <dd className="flex flex-wrap items-center gap-2"><code className="min-w-0 break-all text-sm">{value}</code>
      <Button size="sm" variant="outline" onClick={async () => { setFailed(false); try { await copy(value) } catch { setFailed(true) } }}>
        {t(copied ? `${ns}.copied` : `${ns}.copy`, { field: label })}</Button></dd>
    {failed ? <dd role="alert" className="text-sm">{t(`${ns}.copyError`)}</dd> : null}
  </div>
}

function RevisionDetails({ revision, revoke }: { revision: Revision; revoke?: (fingerprint: string) => void }) {
  const { t } = useTranslation()
  const config = revision.samlConfiguration
  if (!config) return null
  return <div className="space-y-3 text-sm">
    {config.issuer ? <dl className="space-y-1">
      <div><dt>{t(`${ns}.issuer`)}</dt><dd className="break-all font-mono">{config.issuer}</dd></div>
      <div><dt>{t(`${ns}.sso`)}</dt><dd className="break-all font-mono">{config.ssoUrl}</dd></div>
      <div><dt>{t(`${ns}.subject`)}</dt><dd className="break-all font-mono">{config.subjectAttribute || 'NameID'}</dd></div>
    </dl> : null}
    {[{ title: t(`${ns}.spCertificate`), certs: config.spCertificate ? [config.spCertificate] : [] },
      { title: t(`${ns}.idpCertificates`), certs: config.idpCertificates ?? [] }].map(({ title, certs }) => certs.length ?
      <div key={title}><h5 className="font-medium">{title}</h5><ul className="space-y-2">{certs.map(cert => <li key={cert.fingerprint} className="space-y-1">
        <CertificateDetails certificate={cert} />
        {revoke && cert.fingerprint && !cert.revoked ? <Button size="sm" variant="outline" aria-haspopup="dialog" onClick={() => { if (cert.fingerprint) revoke(cert.fingerprint) }}>
          {t(`${ns}.revoke`)}</Button> : null}
      </li>)}</ul></div> : null)}
  </div>
}

export function ConnectionAudit({ organizationId, connectionId, viewerId }: {
  organizationId: string; connectionId: string; viewerId: string
}) {
  const { t, i18n } = useTranslation()
  const [auditOpen, setAuditOpen] = useState(false)
  const [auditPage, setAuditPage] = useState(0)
  const audit = useQuery({ queryKey: ['organizations', viewerId, 'detail', organizationId, 'login-connections', connectionId, 'audit', auditPage],
    queryFn: ({ signal }) => samlAdminApi.audit(organizationId, connectionId, auditPage, 10, signal), enabled: auditOpen,
    meta: { skipGlobalErrorHandler: true } })
  const auditPages = Math.ceil((audit.data?.total ?? 0) / 10)
  return (
    <section className="space-y-2 border-t pt-4">
      <div className="flex items-center justify-between gap-3"><h4 className="font-semibold">{t(`${ns}.audit`)}</h4>
        <Button size="sm" variant="outline" aria-expanded={auditOpen} onClick={() => setAuditOpen(!auditOpen)}>{t(auditOpen ? `${ns}.auditHide` : `${ns}.auditShow`)}</Button></div>
      {auditOpen ? <div className="space-y-2" aria-live="polite">
        {audit.isPending ? <p role="status" className="text-sm">{t('organizations.loading')}</p> : null}
        {audit.isError ? <div><p role="alert" className="text-sm">{audit.error.message}</p><Button size="sm" variant="outline" onClick={() => void audit.refetch()}>{t('organizations.retry')}</Button></div> : null}
        {audit.isSuccess && (audit.data.items ?? []).length === 0 ? <p className="text-sm text-muted-foreground">{t(`${ns}.auditEmpty`)}</p> : null}
        {audit.isSuccess && (audit.data.items ?? []).length > 0 ? <ul className="divide-y rounded-md border text-sm">{(audit.data.items ?? []).map((item, index) =>
          <li key={item.id ?? index} className="grid gap-1 px-3 py-2 sm:grid-cols-[1fr_auto]">
            <span className="font-medium">{item.action}</span>
            <span className="text-muted-foreground">{item.result ? t(`${ns}.auditResult.${item.result}`, { defaultValue: item.result }) : ''}{item.result && item.category ? ' · ' : ''}{item.category ? t(`${ns}.auditCategory.${item.category}`, { defaultValue: item.category }) : ''}</span>
            <span className="text-muted-foreground">{item.revisionId ? t(`${ns}.auditRevision`, { revision: item.revisionId }) : t(`${ns}.auditHistorical`)}</span>
            {item.timestamp ? <time className="text-muted-foreground" dateTime={item.timestamp}>{new Date(item.timestamp).toLocaleString(i18n.language)}</time> : null}
            {item.requestId ? <span className="break-all text-muted-foreground sm:col-span-2">{t(`${ns}.requestId`, { id: item.requestId })}</span> : null}
          </li>)} </ul> : null}
        {auditPages > 1 ? <Pagination compact page={auditPage} totalPages={auditPages} onPageChange={setAuditPage} /> : null}
      </div> : null}
    </section>
  )
}

export function SamlConnectionDetails({ organizationId, connectionId, viewerId, canManage, canRotate, connection, page, samlTrial, refresh }: Pick<OrganizationDetailSearch, 'samlTrial'> & {
  organizationId: string; connectionId: string; viewerId: string; canManage: boolean; canRotate: boolean; connection: OrganizationLoginConnection; page: number; refresh: () => Promise<void>
}) {
  const { t, i18n } = useTranslation()
  const [historyOpen, setHistoryOpen] = useState(false)
  const [historyPage, setHistoryPage] = useState(0)
  const [feedback, setFeedback] = useState<Action>()
  const [confirmation, setConfirmation] = useState<{ action: Action; detail: string; run: () => Promise<unknown> }>()
  const heading = useRef<HTMLHeadingElement>(null)
  const active = connection.activeRevision
  const draft = connection.latestRevision
  const draftId = draft?.id
  const activeId = connection.activeRevisionId
  const health = connection.health
  const passed = !!draftId && connection.lastTestedRevisionId === draftId && health?.status === 'SUCCEEDED'
  const editable = connection.status !== 'DISABLED'
  const manageDraft = canManage && editable
  const history = useQuery({ queryKey: ['organizations', viewerId, 'detail', organizationId, 'login-connections', connectionId, 'saml-history', historyPage],
    queryFn: ({ signal }) => samlAdminApi.history(organizationId, connectionId, historyPage, 10, signal), enabled: historyOpen,
    meta: { skipGlobalErrorHandler: true } })
  const pages = Math.ceil((history.data?.total ?? 0) / 10)
  const lifecycle = useMutation({ ...localMutation, mutationFn: (run: () => Promise<unknown>) => run(), onSettled: refresh })
  const trial = useMutation({ ...localMutation, mutationFn: async (revision: string) => {
    const query = new URLSearchParams({ section: 'identity', view: 'login', samlConnection: connectionId, samlPage: String(page) })
    const result = await samlAdminApi.trial(organizationId, connectionId, revision, toRouterPath(window.location.pathname, '?' + query))
    if (!result.authorizationUrl) throw new Error(t(`${ns}.trialError`))
    window.location.assign(result.authorizationUrl)
  } })
  const confirm = (action: Action, detail: string, run: () => Promise<unknown>) => {
    lifecycle.reset(); setFeedback(undefined); setConfirmation({ action, detail, run })
  }
  const revoke = editable && canRotate ? (fingerprint: string) => confirm('revoke', fingerprint, () => samlAdminApi.revoke(organizationId, connectionId, fingerprint)) : undefined
  const start = (action: 'activate' | 'resume', revisionId: string, revision?: number) => confirm(action,
    t('organizationLdapConnection.version', { revision }), () => organizationConnectionApi[action](organizationId, connectionId, revisionId))
  const control = (action: 'disable' | 'suspend') => confirm(action, connection.displayName || '', () => organizationConnectionApi.changeStatus(organizationId, connectionId, action))
  return <div className="space-y-5">
    <div className="space-y-1"><h4 ref={heading} tabIndex={-1} className="font-semibold">{t(`${ns}.employeeAccess`)}</h4>
      <p role="status" className="text-sm">{active ? t(connection.status === 'ACTIVE' ? 'organizationConnections.activeRevision' : 'organizationConnections.previousRevision', { revision: active.revision }) : t(`${ns}.noActive`)}</p>
      {draft && draftId !== activeId ? <p className="text-sm">{t('organizationConnections.draftRevision', { revision: draft.revision })}</p> : null}
      {samlTrial === 'cancelled' ? <p role="status">{t(`${ns}.cancelled`)}</p> : null}
      {samlTrial === 'failed' && health?.status !== 'FAILED' ? <p role="alert" className="text-sm text-destructive">{t('organizationSamlAdmin.failed')}</p> : null}
    </div>
    <section className="space-y-3"><h4 className="font-semibold">{t(`${ns}.exchange`)}</h4>
      <dl className="space-y-2">{connection.samlSpEntityId ? <CopyValue label="SP Entity ID" value={connection.samlSpEntityId} /> : null}
        {connection.samlAcsUrl ? <CopyValue label={t(`${ns}.acs`)} value={connection.samlAcsUrl} /> : null}</dl>
      <a className={buttonVariants({ size: 'sm', variant: 'outline' })} href={samlAdminApi.metadataUrl(organizationId, connectionId)} download="skillhub-sp-metadata.xml">{t(`${ns}.download`)}</a>
      {draft?.samlConfiguration?.spCertificate ? <div className="space-y-1"><p className="text-sm font-medium">{t(`${ns}.spCertificate`)}</p><CertificateDetails certificate={draft.samlConfiguration.spCertificate} /></div> : null}
    </section>
    {manageDraft && draftId ? <SamlMetadataForm organizationId={organizationId} connectionId={connectionId} revisionId={draftId}
      configuration={draft?.samlConfiguration} refresh={refresh} /> : null}
    {draft?.samlConfiguration?.issuer ? <section className="space-y-3 border-t pt-4">
      <h4 className="font-semibold">{t(`${ns}.trialHeading`, { revision: draft.revision })}</h4>
      <p className="text-sm text-muted-foreground">{t(`${ns}.trialHint`)}</p>
      <details><summary className="cursor-pointer text-sm font-medium">{t(`${ns}.reviewRevision`, { revision: draft.revision })}</summary><RevisionDetails revision={draft} revoke={revoke} /></details>
      <div role="status" className="space-y-1 text-sm"><p>{t(passed ? `${ns}.passed` : health?.status === 'FAILED' ? `${ns}.failed` : `${ns}.untested`)}</p>
        {health?.checkedAt ? <p>{new Date(health.checkedAt).toLocaleString(i18n.language)}</p> : null}
        {passed && health?.maskedSubject ? <p>{t(`${ns}.maskedSubject`, { subject: health.maskedSubject })}</p> : null}
        {health?.failureReason ? <p className="break-words">{health.failureReason}</p> : null}
        {health?.requestId ? <p className="break-all">{t(`${ns}.requestId`, { id: health.requestId })}</p> : null}
      </div>
      {trial.error ? <p role="alert" className="text-sm text-destructive">{t(`${ns}.trialError`)} {trial.error.message}</p> : null}
      {manageDraft && draftId ? <div className="flex flex-wrap gap-2">
        <Button disabled={trial.isPending} variant="outline" onClick={() => trial.mutate(draftId)}>{t(trial.isPending ? 'dialog.processing' : `${ns}.trial`)}</Button>
        {passed && draftId !== activeId ? <Button aria-haspopup="dialog" onClick={() => start('activate', draftId, draft.revision)}>{t('organizationConnections.action.activate')}</Button> : null}
      </div> : null}
    </section> : null}
    {active && activeId !== draftId ? <details><summary className="cursor-pointer text-sm font-medium">{t(`${ns}.reviewRevision`, { revision: active.revision })}</summary>
      <RevisionDetails revision={active} revoke={revoke} /></details> : null}
    <div className="space-y-3 border-t pt-4"><h4 className="font-semibold">{t(`${ns}.maintenance`)}</h4>
      {editable && canRotate && draftId ? <div className="space-y-1"><p className="text-sm text-muted-foreground">{t(`${ns}.rotateHint`)}</p>
        <Button variant="outline" size="sm" aria-haspopup="dialog" onClick={() => confirm('rotate', connection.displayName || '', () => samlAdminApi.rotate(organizationId, connectionId, draftId))}>{t(`${ns}.rotate`)}</Button></div> : null}
      <div className="flex flex-wrap gap-2">
        {manageDraft && connection.status === 'ACTIVE' ? <Button size="sm" variant="outline" aria-haspopup="dialog" onClick={() => control('suspend')}>{t('organizationConnections.action.suspend')}</Button> : null}
        {manageDraft && connection.status === 'SUSPENDED' && activeId ? <Button size="sm" variant="outline" aria-haspopup="dialog" onClick={() => start('resume', activeId, active?.revision)}>{t('organizationConnections.action.resume')}</Button> : null}
        {manageDraft ? <Button size="sm" variant="outline" aria-haspopup="dialog" onClick={() => control('disable')}>{t('organizationConnections.action.disable')}</Button> : null}
        <Button size="sm" variant="outline" aria-expanded={historyOpen} onClick={() => setHistoryOpen(!historyOpen)}>{t(`${ns}.history`)}</Button>
      </div>
      {historyOpen ? <div className="space-y-2">
        {history.isPending ? <p role="status">{t('organizations.loading')}</p> : null}
        {history.isError ? <div><p role="alert">{history.error.message}</p><Button variant="outline" onClick={() => void history.refetch()}>{t('organizations.retry')}</Button></div> : null}
        {history.isSuccess ? <ul className="divide-y">{history.data.items?.map(revision => <li key={revision.id} className="space-y-2 py-2">
          <details><summary className="cursor-pointer text-sm font-medium">{t(`${ns}.reviewRevision`, { revision: revision.revision })}</summary><RevisionDetails revision={revision} revoke={revoke} /></details>
          {manageDraft && draftId && revision.id && revision.id !== draftId && revision.samlConfiguration?.issuer ? <Button size="sm" variant="outline" aria-haspopup="dialog"
            onClick={() => { const source = revision.id; if (source) confirm('rollback', t('organizationLdapConnection.version', { revision: revision.revision }), () => samlAdminApi.rollback(organizationId, connectionId, draftId, source)) }}>
            {t(`${ns}.rollback`)}</Button> : null}
        </li>)}</ul> : null}
        {pages > 1 ? <Pagination compact page={historyPage} totalPages={pages} onPageChange={setHistoryPage} /> : null}
      </div> : null}
      {feedback ? <p role="status" className="text-sm">{t(`${ns}.done.${feedback}`)}</p> : null}
    </div>
    {confirmation && (['rotate', 'revoke'].includes(confirmation.action) ? canRotate : canManage) ? <ConfirmDialog open title={t(`${ns}.confirm.${confirmation.action}`)} description={<>{confirmation.detail}
      {lifecycle.error ? <span role="alert" className="block text-destructive">{lifecycle.error.message}</span> : null}</>}
      variant={['revoke', 'disable', 'suspend'].includes(confirmation.action) ? 'destructive' : 'default'}
      onOpenChange={open => { if (!open) setConfirmation(undefined) }} onCloseAutoFocus={e => { e.preventDefault(); heading.current?.focus() }}
      onConfirm={async () => { try { await lifecycle.mutateAsync(confirmation.run); setFeedback(confirmation.action) } catch { return false } }} /> : null}
    {canManage ? <OrganizationSubjectRegistrations protocol="saml" viewerId={viewerId} organizationId={organizationId} connectionId={connectionId}
      activeRevisionId={connection.status === 'ACTIVE' ? activeId : undefined} /> : null}
  </div>
}
