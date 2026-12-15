import { useId, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation } from '@tanstack/react-query'
import { organizationLdapDirectoryApi as api, type LdapSyncConfig, type LdapSyncIndex, type LdapSyncTemplate } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { localErrors, useLdapIndex, useRefreshLdap, type DirectorySource, type LdapScope } from './organization-ldap-queries'
import { LdapError, LdapSelect } from './organization-ldap-selection'

type SettingsProps = { scope: LdapScope; source: DirectorySource; index: LdapSyncIndex; template?: LdapSyncTemplate }
const attributes = ['loginAttribute', 'displayAttribute', 'emailAttribute', 'departmentAttribute', 'employeeNumberAttribute'] as const

export function LdapFromLogin({ connectionId, name, ...scope }: LdapScope & { connectionId: string; name: string }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const { index } = useLdapIndex(scope)
  const templates = index?.templates?.filter((template) => template.loginConnectionId === connectionId) ?? []
  if (!index?.canManage || !templates.length) return null
  return <Dialog open={open} onOpenChange={(value) => { if (!busy) setOpen(value) }}>
    <DialogTrigger asChild><Button variant="outline" size="sm">{t('ldapSync.configure')}</Button></DialogTrigger>
    <DialogContent hideClose={busy} className="w-[min(calc(100vw-2rem),42rem)] grid-cols-1">
      <DialogHeader><DialogTitle>{t('ldapSync.configure')}</DialogTitle><DialogDescription>{t('ldapSync.purpose')}</DialogDescription></DialogHeader>
      <LdapEditor scope={scope} templates={templates} name={name} onBusy={setBusy} onCancel={() => setOpen(false)} onSaved={(id) => {
        setOpen(false)
        requestAnimationFrame(() => document.getElementById(`organization-directory-source-${id}`)?.focus())
      }} />
    </DialogContent>
  </Dialog>
}

export function LdapEditor({ scope, templates, name, source, onCancel, onBusy, onSaved }: {
  scope: LdapScope; templates: LdapSyncTemplate[]; name?: string; source?: DirectorySource
  onCancel: () => void; onBusy?: (busy: boolean) => void; onSaved: (id: string) => void
}) {
  const { t } = useTranslation()
  const [key, setKey] = useState(source?.config?.template ?? templates[0]?.key)
  const [busy, setBusy] = useState(false)
  const template = templates.find((item) => item.key === key)
  return <div className="flex min-w-0 flex-col gap-4 text-sm [overflow-wrap:anywhere]">
    <LdapSelect label={t('ldapSync.template')} value={key ?? ''} disabled={!!source || busy}
      options={templates.flatMap((item) => item.key ? [{ value: item.key, label: `${t(`organizationLdapConnection.types.${item.type}`)} · ${item.key}` }] : [])}
      onChange={setKey} />
    {template && key ? <MappingForm key={key} template={template} scope={scope} name={name} source={source}
      onBusy={(value) => { setBusy(value); onBusy?.(value) }} onCancel={onCancel} onSaved={onSaved} />
      : <p role="alert">{t('ldapSync.reason.ACCESS')}</p>}
  </div>
}

function MappingForm({ template, scope, name, source, onCancel, onBusy, onSaved }: {
  template: LdapSyncTemplate; scope: LdapScope; name?: string; source?: DirectorySource
  onCancel: () => void; onBusy: (busy: boolean) => void; onSaved: (id: string) => void
}) {
  const { t } = useTranslation()
  const id = useId()
  const refresh = useRefreshLdap(scope)
  const [version] = useState(source?.version)
  const stale = version !== source?.version
  const config = source?.config
  const [groups, setGroups] = useState(!!config?.groupBaseDn)
  const [form, setForm] = useState<LdapSyncConfig>(() => ({
    template: template.key ?? '', name: name ?? '', baseDn: template.baseDn ?? '', bindDn: '',
    loginAttribute: template.loginAttributes?.[0] ?? '', displayAttribute: template.profileAttributes?.[0] ?? '',
    ...config,
    groupBaseDn: config?.groupBaseDn || template.groupBaseDn,
    memberAttribute: config?.memberAttribute || template.memberAttributes?.[0],
  }))
  const save = useMutation({
    ...localErrors,
    mutationFn: () => {
      const body = { ...form, name: form.name.trim(), baseDn: form.baseDn.trim(), bindDn: form.bindDn.trim(),
        groupBaseDn: groups ? form.groupBaseDn?.trim() : undefined, memberAttribute: groups ? form.memberAttribute : undefined }
      return source ? api.update(scope.organizationId, source.id, source.version, { action: 'configure', body }) : api.create(scope.organizationId, body)
    },
    onSuccess: async (saved) => { await refresh(); if (saved.id) onSaved(saved.id) },
    onSettled: () => onBusy(false),
  })
  const text = (field: 'name' | 'baseDn' | 'bindDn' | 'groupBaseDn', label: string) => <div className="flex min-w-0 flex-col gap-1.5">
    <Label htmlFor={`${id}-${field}`}>{label}</Label>
    <Input id={`${id}-${field}`} required maxLength={field === 'name' ? 128 : 512} autoComplete="off" spellCheck={false}
      value={form[field] ?? ''} onChange={(event) => setForm({ ...form, [field]: event.target.value })} />
  </div>
  const select = (field: typeof attributes[number] | 'memberAttribute') => {
    const options = field === 'loginAttribute' ? template.loginAttributes : field === 'memberAttribute' ? template.memberAttributes : template.profileAttributes
    const optional = field !== 'loginAttribute' && field !== 'displayAttribute' && field !== 'memberAttribute'
    return <LdapSelect key={field} label={t(`ldapSync.${field}`)} value={form[field] || '-'} disabled={save.isPending || stale}
      options={[...(optional ? [{ value: '-', label: t('ldapSync.unmapped') }] : []), ...(options ?? []).map((value) => ({ value, label: value }))]}
      onChange={(value) => setForm({ ...form, [field]: value === '-' ? undefined : value })} />
  }
  const groupAllowed = !!template.groupBaseDn && !!template.groupIdAttribute && !!template.memberAttributes?.length
  return <form className="flex flex-col gap-4" aria-busy={save.isPending} onSubmit={(event) => {
    event.preventDefault()
    if (stale || save.isPending) return
    onBusy(true)
    save.mutate()
  }}>
    <p className="text-muted-foreground">{template.authority} · {template.url}<br />{t('organizationLdapConnection.subject')} · {template.stableAttribute}</p>
    <fieldset disabled={save.isPending || stale} className="grid min-w-0 gap-4 sm:grid-cols-2">
      {text('name', t('organizationConnections.name'))}
      {text('bindDn', t('organizationLdapConnection.fields.bindDn'))}
      {text('baseDn', t('ldapSync.peopleBase'))}
      {attributes.map(select)}
      <label className="flex min-h-8 items-center gap-2 sm:col-span-2">
        <input type="checkbox" checked={groups} disabled={!groupAllowed || (!!config?.groupBaseDn && (!!source?.verified || source?.status === 'SUSPENDED'))}
          onChange={(event) => setGroups(event.target.checked)} />{t('ldapSync.withGroups')}
      </label>
      {groups && <>{text('groupBaseDn', t('ldapSync.groupBase'))}{select('memberAttribute')}</>}
    </fieldset>
    <p className="text-muted-foreground">{groups ? t('ldapSync.stableGroup', { attribute: template.groupIdAttribute }) : t('ldapSync.peopleOnly')}</p>
    {source && <p>{t('ldapSync.recheck')}</p>}
    {stale && <p role="alert">{t('organizationConnections.staleDraft')}</p>}
    <LdapError error={save.error} />
    <div className="flex flex-wrap justify-end gap-2">
      <Button type="button" variant="outline" disabled={save.isPending} onClick={onCancel}>{t('dialog.cancel')}</Button>
      <Button type="submit" disabled={save.isPending || stale || !form.name.trim() || !form.bindDn.trim() || !form.baseDn.trim()
        || !form.loginAttribute || !form.displayAttribute || (groups && (!form.groupBaseDn?.trim() || !form.memberAttribute))}>
        {t(save.isPending ? 'dialog.processing' : 'organizationDirectoryReconciliation.save')}
      </Button>
    </div>
  </form>
}

export function LdapSettings({ scope, source, index, template }: SettingsProps) {
  const { t } = useTranslation()
  const [editing, setEditing] = useState(false)
  const [pause, setPause] = useState(false)
  const [loginName, setLoginName] = useState('')
  const password = useRef<HTMLInputElement>(null)
  const heading = useRef<HTMLHeadingElement>(null)
  const id = useId()
  const refresh = useRefreshLdap(scope)
  const active = source.status === 'ACTIVE'
  const editable = !!template && !active && index.canManage
  const config = source.config
  const action = useMutation({
    ...localErrors,
    mutationFn: (kind: 'activate' | 'suspend' | 'check' | 'secret') => {
      if (kind === 'secret') {
        const value = password.current?.value
        if (password.current) password.current.value = ''
        if (!value) throw new Error()
        return api.update(scope.organizationId, source.id, source.version, { action: kind, body: { password: value } })
      }
      return api.update(scope.organizationId, source.id, source.version,
        kind === 'check' ? { action: kind, body: { loginName: loginName.trim() } } : { action: kind })
    },
    onSuccess: () => setLoginName(''),
    onSettled: async (_, __, kind) => { await refresh(kind === 'activate' || kind === 'suspend') },
  })
  const busy = action.isPending
  const evidence = action.isSuccess && action.data.version === source.version ? action.data : source
  const emptyScope = source.diagnostic === 'EMPTY_SCOPE'
  const loginRequired = source.diagnostic === 'LOGIN_REQUIRED'
  const closeEdit = () => { setEditing(false); heading.current?.focus() }
  return <div className="flex min-w-0 flex-col gap-4 text-sm [overflow-wrap:anywhere]">
    <h4 ref={heading} tabIndex={-1} className="font-semibold">{t('organizationLdapConnection.version', { revision: source.version })} · {config?.template}</h4>
    {editing && editable && template ? <LdapEditor scope={scope} templates={[template]} source={source} onCancel={closeEdit} onSaved={closeEdit} /> : <>
      <p>{t('ldapSync.purpose')}</p>
      {template && <p>{template.authority} · {template.url} · {template.stableAttribute}</p>}
      {index.canManage && <dl className="grid gap-x-4 gap-y-1 sm:grid-cols-[minmax(0,14rem)_minmax(0,1fr)]">
        <dt className="text-muted-foreground">{t('ldapSync.peopleBase')}</dt><dd>{config?.baseDn}</dd>
        {index.canManage && config?.bindDn && <><dt className="text-muted-foreground">{t('organizationLdapConnection.fields.bindDn')}</dt><dd>{config.bindDn}</dd></>}
        <dt className="text-muted-foreground">{t('ldapSync.groupBase')}</dt><dd>{config?.groupBaseDn || t('ldapSync.peopleOnly')}</dd>
        {config?.groupBaseDn && <><dt className="text-muted-foreground">{t('ldapSync.memberAttribute')}</dt><dd>{config.memberAttribute} · {template?.groupIdAttribute}</dd></>}
        {attributes.map((field) => config?.[field] && <div key={field} className="contents">
          <dt className="text-muted-foreground">{t(`ldapSync.${field}`)}</dt><dd>{config[field]}</dd>
        </div>)}
      </dl>}
      {editable && !emptyScope && <Button variant="outline" className="self-start" disabled={busy} onClick={() => setEditing(true)}>{t('organizationConnections.edit')}</Button>}
      <div className="flex flex-col gap-2 border-t pt-3">
        <p className="font-medium">{t('organizationLdapConnection.secret')} · {t(source.hasSecret ? 'organizationConnections.secretReady' : 'organizationConnections.secretMissing')}</p>
        {!source.hasSecret && !index.canRotate && <p>{t('ldapSync.secretHandoff')}</p>}
        {active && (index.canManage || index.canRotate) && <p>{t('ldapSync.pauseFirst')}</p>}
        {!active && index.canRotate && index.enabled && source.diagnostic !== 'DISABLED' && <form className="flex flex-wrap items-end gap-2" onSubmit={(event) => {
          event.preventDefault()
          if (!busy && password.current?.value) action.mutate('secret')
        }}>
          <div className="flex min-w-0 flex-1 flex-col gap-1.5">
            <Label htmlFor={`${id}-secret`}>{t('ldapSync.readPassword')}</Label>
            <Input key={source.version} id={`${id}-secret`} type="password" required autoComplete="new-password" maxLength={4096} ref={password} disabled={busy} />
          </div>
          <Button variant="outline" type="submit" disabled={busy}>{t('organizationLdapConnection.writeSecret')}</Button>
        </form>}
      </div>
      <div className="flex flex-col gap-3 border-t pt-3">
        <h4 className="font-semibold">{t('ldapSync.checks')}</h4>
        <dl aria-live="polite" className="grid grid-cols-[minmax(0,1fr)_auto] gap-2">
          {['CONNECTION', 'IDENTITY', 'PEOPLE', 'GROUPS', 'DISABLE'].map((key) => <div key={key} className="contents">
            <dt>{t(`ldapSync.check.${key}`)}</dt><dd>{key === 'GROUPS' && index.canManage && !config?.groupBaseDn ? t('ldapSync.unmapped') :
              t(`ldapSync.check.${source.checks?.[key] ?? 'UNCHECKED'}`, { defaultValue: t('organizationLdapConnection.notRun') })}</dd>
          </div>)}
        </dl>
        {evidence.sample && index.canManage && <p>{t('ldapSync.sample', { sample: evidence.sample })}</p>}
        {source.diagnostic && <p id={`${id}-diagnostic`} role={emptyScope ? 'status' : 'alert'} className={emptyScope ? undefined : 'text-destructive'}>
          {emptyScope ? t('ldapSync.noPeople') : t(source.diagnostic.startsWith('LDAP_') ? `organizationLdapConnection.failure.${source.diagnostic}` : `ldapSync.reason.${source.diagnostic}`, { defaultValue: t('ldapSync.failed') })}
          {evidence.traceId && <> · {t('ldapSync.trace', { trace: evidence.traceId })}</>}</p>}
        {emptyScope && editable && <Button variant="outline" className="self-start" disabled={busy} onClick={() => setEditing(true)}>{t('ldapSync.reviewScope')}</Button>}
        {editable && source.hasSecret && <form className="flex flex-col gap-1.5" onSubmit={(event) => {
          event.preventDefault()
          if (!busy) action.mutate('check')
        }}>
          <Label htmlFor={`${id}-login`}>{t('organizationLdapConnection.sampleLogin', { attribute: config?.loginAttribute })}</Label>
          <div className="flex flex-wrap gap-2"><Input className="max-w-sm" id={`${id}-login`} disabled={busy}
            aria-describedby={loginRequired ? `${id}-diagnostic ${id}-hint` : `${id}-hint`} aria-invalid={loginRequired && !loginName.trim()}
            value={loginName} onChange={(event) => setLoginName(event.target.value)} autoComplete="off" maxLength={512} />
            <Button type="submit" variant="outline" disabled={busy}>{t('ldapSync.checkNow')}</Button>
          </div><p id={`${id}-hint`} className="text-muted-foreground">{t('ldapSync.checkHint')} {t('organizationLdapConnection.sampleHint')}</p>
        </form>}
      </div>
      {busy && <p role="status">{t('dialog.processing')}</p>}
      <LdapError error={action.error} />
      {editable && source.verified && source.hasSecret && <Button className="self-start" disabled={busy} onClick={() => action.mutate('activate')}>
        {t(source.status === 'SUSPENDED' ? 'organizationConnections.action.resume' : 'organizationConnections.action.activate')}
      </Button>}
      {index.canManage && active && <Button className="self-start" variant="outline" disabled={busy} onClick={() => setPause(true)}>{t('ldapSync.pause')}</Button>}
      <ConfirmDialog open={pause && active} onOpenChange={setPause} title={t('ldapSync.pause')} description={t('ldapSync.pauseImpact', { name: config?.name })}
        onConfirm={() => { action.mutate('suspend') }} onCloseAutoFocus={(event) => { event.preventDefault(); heading.current?.focus() }} />
    </>}
  </div>
}

export function LdapSchedule({ scope, source, index, template }: SettingsProps) {
  const { t, i18n } = useTranslation()
  const id = useId()
  const [scheduled, setScheduled] = useState(!!source.intervalMinutes)
  const [interval, setIntervalMinutes] = useState(String(source.intervalMinutes || index.minIntervalMinutes || 15))
  const [automatic, setAutomatic] = useState(!!source.autoSuspend)
  const [confirm, setConfirm] = useState(false)
  const button = useRef<HTMLButtonElement>(null)
  const refresh = useRefreshLdap(scope)
  const save = useMutation({
    ...localErrors,
    mutationFn: () => api.update(scope.organizationId, source.id, source.version, { action: 'schedule',
      body: { intervalMinutes: scheduled ? Number(interval) : 0, autoSuspend: automatic } }),
    onSuccess: async () => { await refresh() },
  })
  const editable = index.canManage && source.status === 'ACTIVE' && source.verified
  const canEnable = index.canSuspendMembers && source.canAutoSuspend
  const canSave = editable && (!automatic || canEnable) && !save.isPending
  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (!canSave) return
    if (automatic && !source.autoSuspend) setConfirm(true)
    else save.mutate()
  }
  return <form onSubmit={submit} className="flex flex-col gap-4 text-sm">
    <p>{t('ldapSync.next', { time: source.nextRun ? formatLocalDateTime(source.nextRun, i18n.language) : '—', zone: Intl.DateTimeFormat().resolvedOptions().timeZone })}</p>
    <fieldset className="flex flex-col gap-3" disabled={!editable || save.isPending}>
      <label className="flex items-center gap-2"><input type="checkbox" checked={scheduled} onChange={(event) => setScheduled(event.target.checked)} />{t('ldapSync.scheduled')}</label>
      {scheduled && <div className="flex max-w-sm flex-col gap-2"><Label htmlFor={id}>{t('ldapSync.interval', { min: index.minIntervalMinutes })}</Label>
        <Input id={id} type="number" min={index.minIntervalMinutes ?? 15} max={525600} required step={1} value={interval} onChange={(event) => setIntervalMinutes(event.target.value)} />
      </div>}
      <label className="flex items-center gap-2"><input type="checkbox" checked={automatic} disabled={!automatic && !canEnable}
        onChange={(event) => setAutomatic(event.target.checked)} />{t('ldapSync.automatic')}</label>
      <p className="text-muted-foreground">{template?.disableAttribute && <> {template.disableAttribute} · </>}{t(source.canAutoSuspend ? 'ldapSync.automaticHint' : 'ldapSync.noSignal')}</p>
      {!index.canSuspendMembers && <p>{t(editable && source.autoSuspend ? 'ldapSync.disableOnly' : 'ldapSync.handoff')}</p>}
    </fieldset>
    {editable && <Button type="submit" ref={button} className="self-start" disabled={!canSave}>
      {t(save.isPending ? 'dialog.processing' : 'namespaceEntitlements.save')}
    </Button>}
    <LdapError error={save.error} />
    <ConfirmDialog open={confirm && automatic && !!canSave} onOpenChange={setConfirm} title={t('ldapSync.automatic')}
      description={t('ldapSync.confirmAuto', { name: source.config?.name })} variant="destructive"
      onConfirm={() => { save.mutate() }} onCloseAutoFocus={(event) => { event.preventDefault(); button.current?.focus() }} />
  </form>
}
