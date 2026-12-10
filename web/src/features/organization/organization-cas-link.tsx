import { useQuery } from '@tanstack/react-query'
import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationCasLinkApi } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

export function OrganizationCasLink({ viewerId, organizationId, organizationName }: {
  viewerId: string
  organizationId: string
  organizationName: string
}) {
  const { t } = useTranslation()
  const id = useId()
  const inFlight = useRef<AbortController | null>(null)
  const passwordInput = useRef<HTMLInputElement>(null)
  const [open, setOpen] = useState(false)
  const [selectedId, setSelectedId] = useState('')
  const [pending, setPending] = useState(false)
  const [failed, setFailed] = useState(false)
  const options = useQuery({
    queryKey: ['organizations', viewerId, 'casLinkOptions', organizationId],
    queryFn: ({ signal }) => organizationCasLinkApi.options(organizationId, signal),
    gcTime: 0,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const connections = options.isSuccess && options.isFetchedAfterMount ? options.data.flatMap(({ connectionId, displayName }) =>
    connectionId && displayName ? [{ connectionId, displayName }] : []) : []
  const selected = connections.find(({ connectionId }) => connectionId === selectedId)

  useEffect(() => () => inFlight.current?.abort(), [])
  useEffect(() => { if (failed) passwordInput.current?.focus() }, [failed])

  async function prepare(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const input = passwordInput.current
    if (inFlight.current || !selected || !input?.value) return
    const currentPassword = input.value
    input.value = ''
    const controller = new AbortController()
    inFlight.current = controller
    setPending(true)
    setFailed(false)
    try {
      const result = await organizationCasLinkApi.prepare(organizationId, selected.connectionId, { currentPassword }, controller.signal)
      if (controller.signal.aborted) return
      const authorizationUrl = new URL(result?.authorizationUrl ?? '')
      const loopback = ['localhost', '127.0.0.1', '[::1]'].includes(authorizationUrl.hostname)
      // The server approves the upstream host. Browser navigation permits HTTP only for local CAS fixtures.
      if (authorizationUrl.username || authorizationUrl.password || authorizationUrl.hash
        || (authorizationUrl.protocol !== 'https:' && !(authorizationUrl.protocol === 'http:' && loopback))) {
        throw new Error('Invalid CAS authorization URL')
      }
      window.location.assign(authorizationUrl.href)
    } catch {
      if (!controller.signal.aborted) {
        inFlight.current = null
        setPending(false)
        setFailed(true)
      }
    }
  }

  if (!open && !connections.length) return options.isError ? (
    <div className="flex flex-wrap items-center gap-2">
      <p role="alert" className="text-xs text-destructive">{t('organizationCas.optionsError')}</p>
      <Button variant="outline" size="sm" disabled={options.isFetching} onClick={() => void options.refetch()}>{t('organizations.retry')}</Button>
    </div>
  ) : null

  return (
    <Dialog open={open} onOpenChange={(next) => {
      if (inFlight.current) return
      setOpen(next)
      setSelectedId(next && connections.length === 1 ? connections[0].connectionId : '')
      setFailed(false)
    }}>
      <DialogTrigger asChild>
        <Button variant="outline" size="sm" className="h-auto min-h-11 max-w-full whitespace-normal py-2 sm:min-h-7"
          aria-label={t('organizationCas.openFor', { organizationName })}>{t('organizationCas.open')}</Button>
      </DialogTrigger>
      <DialogContent hideClose>
        <DialogHeader>
          <DialogTitle>{t('organizationCas.open')}</DialogTitle>
          <DialogDescription className="break-words">{t('organizationCas.prepareDescription', { organizationName })}</DialogDescription>
        </DialogHeader>
        <form className="space-y-4" aria-busy={pending} onSubmit={(event) => void prepare(event)}>
          {connections.length > 1 || (connections.length === 1 && !selected) ? (
            <div className="space-y-2">
              <Label htmlFor={`${id}-connection`}>{t('organizationCas.connection')}</Label>
              <Select value={selected?.connectionId ?? ''} onValueChange={setSelectedId} disabled={pending}>
                <SelectTrigger id={`${id}-connection`}><SelectValue placeholder={t('organizationCas.chooseConnection')} /></SelectTrigger>
                <SelectContent>{connections.map(({ connectionId, displayName }) => (
                  <SelectItem key={connectionId} value={connectionId}>{displayName}</SelectItem>
                ))}</SelectContent>
              </Select>
            </div>
          ) : selected ? <p className="break-words text-sm font-medium">{selected.displayName}</p> : null}
          {connections.length ? (
            <div className="space-y-2">
              <Label htmlFor={`${id}-password`}>{t('organizationLdapLink.currentPassword')}</Label>
              <Input ref={passwordInput} id={`${id}-password`} autoComplete="current-password" type="password"
                disabled={pending} required aria-describedby={failed ? `${id}-error` : undefined} />
            </div>
          ) : <p role="alert" className="text-sm text-destructive">{t('organizationCas.linkUnavailable')}</p>}
          {failed ? <p id={`${id}-error`} role="alert" className="text-sm text-destructive">{t('organizationCas.prepareError')}</p> : null}
          <DialogFooter className="flex-row flex-wrap justify-end">
            <Button type="button" variant="outline" disabled={pending} onClick={() => setOpen(false)}>{t('dialog.cancel')}</Button>
            <Button type="submit" disabled={pending || !selected}>{t(pending ? 'dialog.processing' : 'organizationCas.prepare')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}