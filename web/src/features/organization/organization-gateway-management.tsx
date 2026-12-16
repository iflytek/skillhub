import { useMutation } from '@tanstack/react-query'
import { Plus } from 'lucide-react'
import { Fragment, useId, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationConnectionApi, type GatewayConnectionConfiguration, type OrganizationLoginConnection } from '@/api/client'
import { toRouterPath } from '@/shared/lib/base-path'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Textarea } from '@/shared/ui/textarea'

type Revision = NonNullable<OrganizationLoginConnection['latestRevision']>
type VerificationKey = NonNullable<GatewayConnectionConfiguration['keys']>[number]

export function GatewayConfigurationDetails({ configuration }: { configuration: GatewayConnectionConfiguration }) {
  const { t } = useTranslation()
  return <>
    <dt className="text-muted-foreground">{t('organizationConnections.issuer')}</dt><dd className="break-all">{configuration.issuer}</dd>
    <dt className="text-muted-foreground">{t('organizationGateway.audience')}</dt><dd className="break-all">{configuration.audience}</dd>
    <dt className="text-muted-foreground">{t('organizationGateway.loginUrl')}</dt><dd className="break-all">{configuration.loginUrl}</dd>
    {configuration.keys?.map(key => <Fragment key={key.kid}>
      <dt className="text-muted-foreground">{t('organizationGateway.kid')}</dt><dd className="break-all">{key.kid}</dd>
      <dt className="text-muted-foreground">{t('organizationGateway.expires')}</dt><dd>{key.expiresAt}</dd>
      <dt className="text-muted-foreground">{t('organizationGateway.publicKey')}</dt><dd className="break-all font-mono text-xs">{key.publicKey}</dd>
    </Fragment>)}
  </>
}

export function GatewayTrial({ organizationId, connectionId, revision, page }: {
  organizationId: string; connectionId: string; revision: string; page: number
}) {
  const { t } = useTranslation()
  const trial = useMutation({
    mutationFn: async () => {
      const query = new URLSearchParams({ section: 'identity', view: 'login', gatewayConnection: connectionId, gatewayPage: String(page) })
      const returnTo = toRouterPath(window.location.pathname, '?' + query)
      const response = await organizationConnectionApi.gatewayTrial(organizationId, connectionId, { revision, returnTo })
      const destination = new URL(response.authorizationUrl)
      if (destination.protocol !== 'https:' || destination.username || destination.password || destination.hash) throw new Error('Invalid gateway URL')
      window.location.assign(destination.href)
    }, retry: false, gcTime: 0, meta: { skipGlobalErrorHandler: true },
  })
  return <>
    <Button type="button" variant="outline" size="sm" className="min-h-11 sm:min-h-0" disabled={trial.isPending || trial.isSuccess} onClick={() => trial.mutate()}>
      {t(trial.isPending ? 'dialog.processing' : 'organizationGateway.trial')}
    </Button>
    {trial.isError && <p role="alert" className="text-sm text-destructive">{t('organizationSamlAdmin.trialError')}</p>}
  </>
}

function KeyFields({ index, initial }: { index: number; initial?: VerificationKey }) {
  const { t } = useTranslation()
  const id = useId()
  return <fieldset className="space-y-2">
    <legend className="text-sm font-medium">RS256 · {index + 1}</legend>
    <Label htmlFor={`${id}-kid`}>{t('organizationGateway.kid')}</Label>
    <Input id={`${id}-kid`} name={`kid-${index}`} required maxLength={128} pattern="[A-Za-z0-9._\-]+" defaultValue={initial?.kid} />
    <Label htmlFor={`${id}-key`}>{t('organizationGateway.publicKey')}</Label>
    <Textarea id={`${id}-key`} name={`key-${index}`} required maxLength={2048} spellCheck={false} className="font-mono text-xs" defaultValue={initial?.publicKey} />
    <Label htmlFor={`${id}-expiry`}>{t('organizationGateway.expires')}</Label>
    <Input id={`${id}-expiry`} type="datetime-local" step="1" name={`expires-${index}`} required defaultValue={initial?.expiresAt?.slice(0, 19)} />
  </fieldset>
}

function verificationKey(form: FormData, index: number): VerificationKey {
  const kid = String(form.get(`kid-${index}`))
  const publicKey = String(form.get(`key-${index}`)).replace(/\s/g, '')
  const expiresAt = new Date(`${form.get(`expires-${index}`)}Z`)
  if (!/^[a-zA-Z0-9+/]+={0,2}$/.test(publicKey) || expiresAt.getTime() <= Date.now()) throw new Error('Invalid public key or expiry')
  return { kid, publicKey, expiresAt: expiresAt.toISOString() }
}

export function GatewayEditor({ organizationId, connectionId, draft, restore, onSaved }: {
  organizationId: string; connectionId?: string; draft?: Revision; restore?: Revision; onSaved: (id: string) => Promise<void>
}) {
  const { t } = useTranslation()
  const id = useId()
  const [editing, setEditing] = useState<{ revision?: Revision; expected?: string }>()
  const [overlap, setOverlap] = useState(false)
  const config = editing?.revision?.gatewayConfiguration
  const stale = editing?.expected !== draft?.id
  const save = useMutation({
    mutationFn: async (form: FormData) => {
      const keys = [verificationKey(form, 0)]
      if (overlap) keys.push(verificationKey(form, 1))
      const configuration = { issuer: String(form.get('issuer')), audience: String(form.get('audience')), loginUrl: String(form.get('loginUrl')), keys }
      if (connectionId) {
        if (!editing?.expected || stale) throw new Error('Draft changed')
        await organizationConnectionApi.reviseGateway(organizationId, connectionId, { expectedRevisionId: editing.expected, configuration })
        return connectionId
      }
      const result = await organizationConnectionApi.createGateway(organizationId, { displayName: String(form.get('name')).trim(), configuration })
      if (!result.id) throw new Error('Missing connection ID')
      return result.id
    },
    onSuccess: async (connection) => { await onSaved(connection); setEditing(undefined) },
    retry: false, gcTime: 0, meta: { skipGlobalErrorHandler: true },
  })
  const label = t(restore ? 'organizationGateway.restore' : draft ? 'organizationConnections.edit' : 'organizationGateway.create')
  return <Dialog open={!!editing} onOpenChange={open => {
    if (save.isPending) return
    save.reset()
    const revision = restore ?? draft
    setOverlap(revision?.gatewayConfiguration?.keys?.length === 2)
    setEditing(open ? { revision, expected: draft?.id } : undefined)
  }}>
    <DialogTrigger asChild><Button size={draft ? 'sm' : 'default'} variant="outline" className="min-h-11 sm:min-h-0">
      {!draft && <Plus className="size-4" aria-hidden="true" />}{label}
    </Button></DialogTrigger>
    <DialogContent className="max-h-[90dvh] overflow-y-auto">
      <DialogHeader><DialogTitle>{label}</DialogTitle><DialogDescription>{t('organizationGateway.help')}</DialogDescription></DialogHeader>
      <form className="space-y-4" autoComplete="off" aria-busy={save.isPending} onSubmit={event => {
        event.preventDefault()
        if (!stale && !save.isPending) save.mutate(new FormData(event.currentTarget))
      }}>
        <fieldset className="space-y-2" disabled={save.isPending || stale}>
          {!draft && <><Label htmlFor={`${id}-name`}>{t('organizationConnections.name')}</Label><Input id={`${id}-name`} name="name" required maxLength={128} /></>}
          <Label htmlFor={`${id}-issuer`}>{t('organizationConnections.issuer')}</Label>
          <Input id={`${id}-issuer`} name="issuer" type="url" required readOnly={!!draft} defaultValue={config?.issuer} maxLength={1024} />
          <Label htmlFor={`${id}-audience`}>{t('organizationGateway.audience')}</Label>
          <Input id={`${id}-audience`} name="audience" required readOnly={!!draft} defaultValue={config?.audience} maxLength={256} />
          <Label htmlFor={`${id}-url`}>{t('organizationGateway.loginUrl')}</Label>
          <Input id={`${id}-url`} name="loginUrl" type="url" required defaultValue={config?.loginUrl} maxLength={1024} />
          <KeyFields index={0} initial={config?.keys?.[0]} />
          {overlap && <KeyFields index={1} initial={config?.keys?.[1]} />}
          <Button type="button" size="sm" variant="outline" onClick={() => setOverlap(!overlap)}>{t(overlap ? 'organizationGateway.remove' : 'organizationGateway.add')}</Button>
        </fieldset>
        {(save.isError || stale) && <p role="alert" className="text-sm text-destructive">{t(stale ? 'organizationConnections.staleDraft' : 'organizationGateway.invalid')}</p>}
        <DialogFooter>
          <Button type="button" variant="outline" disabled={save.isPending} onClick={() => setEditing(undefined)}>{t('dialog.cancel')}</Button>
          <Button type="submit" disabled={save.isPending || stale}>{t(save.isPending ? 'dialog.processing' : 'organizationConnections.saveDraft')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
}
