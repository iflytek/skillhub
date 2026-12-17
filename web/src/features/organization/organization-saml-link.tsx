import { useQuery } from '@tanstack/react-query'
import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { employeeGatewayApi, employeeSamlApi } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

export function OrganizationSamlLink({ viewerId, organizationId, organizationName, protocol = 'saml' }: {
  protocol?: 'gateway' | 'saml'
  viewerId: string
  organizationId: string
  organizationName: string
}) {
  const { t } = useTranslation()
  const api = protocol === 'gateway' ? employeeGatewayApi : employeeSamlApi
  const ns = protocol === 'gateway' ? 'employeeGateway' : 'employeeSaml'
  const id = useId()
  const [open, setOpen] = useState(false)
  const [connection, setConnection] = useState('')
  const [proof, setProof] = useState<'PASSWORD' | 'OIDC'>('PASSWORD')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState(false)
  const flight = useRef<AbortController | null>(null)
  const password = useRef<HTMLInputElement>(null)
  const options = useQuery({
    queryKey: ['organizations', viewerId, `${protocol}LinkOptions`, organizationId],
    queryFn: ({ signal }) => api.options(organizationId, signal),
    gcTime: 0, retry: false, meta: { skipGlobalErrorHandler: true },
  })
  const available = options.isSuccess && options.isFetchedAfterMount ? options.data : []
  const connections = available.filter(option => option.connectionId && option.displayName && (option.passwordAvailable || option.oidcAvailable))
  const selected = connections.find(option => option.connectionId === connection)
  const method = selected?.passwordAvailable && selected?.oidcAvailable ? proof : selected?.oidcAvailable ? 'OIDC' : 'PASSWORD'
  useEffect(() => () => flight.current?.abort(), [])
  useEffect(() => { if (error) password.current?.focus() }, [error])
  function selectConnection(value: string) {
    setConnection(value)
    setProof('PASSWORD')
    setError(false)
    if (password.current) password.current.value = ''
  }
  async function prepare(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!selected?.connectionId || flight.current || (method === 'PASSWORD' && !password.current?.value)) return
    const currentPassword = method === 'PASSWORD' ? password.current?.value : undefined
    if (password.current) password.current.value = ''
    const controller = new AbortController()
    flight.current = controller
    setPending(true)
    setError(false)
    try {
      const result = await api.prepare(organizationId, selected.connectionId, method === 'PASSWORD' ? { method, currentPassword } : { method }, controller.signal)
      if (controller.signal.aborted) return
      const url = new URL(result.authorizationUrl ?? '')
      const localHttp = method === 'OIDC' && url.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname)
      if (url.username || url.password || url.hash || (url.protocol !== 'https:' && !localHttp)) throw new Error('Invalid identity provider URL')
      window.location.assign(url.href)
    } catch {
      if (controller.signal.aborted) return
      flight.current = null
      setError(true)
      setPending(false)
    }
  }
  if (!open && available.length && !connections.length) {
    return <p className="basis-full text-sm text-muted-foreground">{t(`${ns}.noProof`)}</p>
  }
  if (!open && !connections.length) return options.isError ? <div className="flex flex-wrap items-center gap-2">
    <p role="alert" className="text-sm text-destructive">{t(`${ns}.optionsError`)}</p>
    <Button variant="outline" size="sm" disabled={options.isFetching} onClick={() => void options.refetch()}>{t('organizations.retry')}</Button>
  </div> : null
  return <Dialog open={open} onOpenChange={next => {
    if (pending) return
    selectConnection(next && connections.length === 1 ? connections[0].connectionId ?? '' : '')
    setOpen(next)
  }}>
    <DialogTrigger asChild><Button variant="outline" size="sm" className="h-auto min-h-11 max-w-full whitespace-normal py-2 sm:min-h-7"
      aria-label={t(`${ns}.openFor`, { organizationName })}>{t(`${ns}.open`)}</Button></DialogTrigger>
    <DialogContent>
      <DialogHeader>
        <DialogTitle>{t(`${ns}.open`)}</DialogTitle>
        <DialogDescription>{t(`${ns}.prepareDescription`, { organizationName })}</DialogDescription>
      </DialogHeader>
      <form className="space-y-4" onSubmit={prepare} aria-busy={pending}>
        {connections.length > 1 || !selected ? <div className="space-y-2">
          <Label htmlFor={`${id}-connection`}>{t('employeeSaml.connection')}</Label>
          <Select value={connection} onValueChange={selectConnection} disabled={pending}>
            <SelectTrigger id={`${id}-connection`}><SelectValue placeholder={t(`${ns}.chooseConnection`)} /></SelectTrigger>
            <SelectContent>{connections.map(option => <SelectItem key={option.connectionId} value={option.connectionId!}>{option.displayName}</SelectItem>)}</SelectContent>
          </Select>
        </div> : <p className="break-words text-sm font-medium">{selected.displayName}</p>}
        {selected?.passwordAvailable && selected.oidcAvailable && <fieldset className="space-y-1" disabled={pending}>
          <legend className="mb-2 text-sm font-medium">{t('employeeSaml.proof')}</legend>
          {(['PASSWORD', 'OIDC'] as const).map(value => <label key={value} className="flex min-h-10 items-center gap-2 text-sm">
            <input type="radio" name={`${id}-proof`} value={value} checked={method === value}
              onChange={() => { setProof(value); setError(false) }} />{t(`employeeSaml.method.${value}`)}
          </label>)}
        </fieldset>}
        {selected && (method === 'PASSWORD' ? <div className="space-y-2">
          <Label htmlFor={`${id}-password`}>{t('organizationLdapLink.currentPassword')}</Label>
          <Input id={`${id}-password`} ref={password} type="password" autoComplete="current-password" disabled={pending} required />
        </div> : <p className="text-sm text-muted-foreground">{t(`${ns}.oidcProof`)}</p>)}
        {error && <p role="alert" className="text-sm text-destructive">{t('employeeSaml.prepareError')}</p>}
        <DialogFooter>
          <Button type="button" variant="outline" disabled={pending} onClick={() => setOpen(false)}>{t('dialog.cancel')}</Button>
          <Button type="submit" disabled={!selected || pending}>{t(pending ? 'dialog.processing' : 'employeeSaml.continue')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
}
