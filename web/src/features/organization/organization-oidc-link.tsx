import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { organizationDingtalkLinkApi, organizationFeishuLinkApi, organizationOidcLinkApi, workplaceLinkApi, type WorkplaceProvider } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogClose, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

interface OrganizationOidcLinkProps {
  viewerId: string
  hasLinkedOidc?: boolean
  organizationId: string
  organizationName: string
  protocol?: 'oidc' | 'feishu' | 'dingtalk' | WorkplaceProvider
}

function readAuthorizationUrl(value: unknown): URL {
  if (typeof value !== 'string' || !/^https:\/\/[^/?#]/i.test(value) || /[\s\\]/.test(value)) {
    throw new Error('Invalid organization authorization URL')
  }
  const url = new URL(value)
  if (url.protocol !== 'https:' || !url.hostname || url.username || url.password || url.hash) {
    throw new Error('Invalid organization authorization URL')
  }
  return url
}

function linkLabels(protocol: 'oidc' | 'feishu' | 'dingtalk' | WorkplaceProvider) {
  if (protocol === 'oidc') return 'organizationOidcLink'
  if (protocol === 'feishu') return 'organizationFeishuLink'
  if (protocol === 'dingtalk') return 'organizationDingtalkLink'
  return `organizationWorkplace.${protocol}.link`
}

export function OrganizationOidcLink({ viewerId, organizationId, organizationName, hasLinkedOidc,
  protocol = 'oidc' }: OrganizationOidcLinkProps) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const labels = linkLabels(protocol)
  const action = hasLinkedOidc ? `${labels}.openAnother` : `${labels}.open`

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogTrigger asChild>
        <Button variant="outline" size="sm" aria-label={t(hasLinkedOidc ? `${labels}.openAnotherFor` : `${labels}.openFor`, { organizationName })}>
          {t(action)}
        </Button>
      </DialogTrigger>
      <DialogContent hideClose>
        <DialogHeader>
          <DialogTitle>{t(action)}</DialogTitle>
          <DialogDescription className="break-words">
            {t(`${labels}.description`, { organizationName })}
          </DialogDescription>
        </DialogHeader>
        {open ? <OrganizationOidcLinkForm viewerId={viewerId} organizationId={organizationId} protocol={protocol} /> : null}
      </DialogContent>
    </Dialog>
  )
}

function OrganizationOidcLinkForm({ viewerId, organizationId, protocol = 'oidc' }: Pick<OrganizationOidcLinkProps, 'viewerId' | 'organizationId' | 'protocol'>) {
  const { t } = useTranslation()
  const workplace = protocol === 'wecom' ? workplaceLinkApi('wecom') : undefined
  const api = protocol === 'feishu' ? organizationFeishuLinkApi
    : protocol === 'dingtalk' ? organizationDingtalkLinkApi
      : workplace ?? organizationOidcLinkApi
  const oidcStart = protocol === 'feishu' ? organizationFeishuLinkApi.oidcStart
    : protocol === 'dingtalk' ? organizationDingtalkLinkApi.oidcStart
      : workplace?.oidcStart
  const labels = linkLabels(protocol)
  const passwordId = useId()
  const connectionId = useId()
  const errorId = useId()
  const inFlight = useRef<AbortController | null>(null)
  const [selectedHandle, setSelectedHandle] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [oidcSubmitting, setOidcSubmitting] = useState(false)
  const [error, setError] = useState(false)
  const [oidcError, setOidcError] = useState(false)
  const options = useQuery({
    queryKey: ['organizations', viewerId, `${protocol}LinkOptions`, organizationId],
    queryFn: ({ signal }) => api.options(organizationId, signal),
    gcTime: 0,
    staleTime: Infinity,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })

  useEffect(() => () => inFlight.current?.abort(), [])

  const connections = options.data?.connections?.flatMap(option =>
    option.publicHandle && option.displayName
      ? [{ publicHandle: option.publicHandle, displayName: option.displayName }]
      : [],
  ) ?? []
  const selected = connections.length === 1
    ? connections[0]
    : connections.find(connection => connection.publicHandle === selectedHandle)

  async function startOidc() {
    if (!oidcStart || !selected || inFlight.current) return
    const controller = new AbortController()
    inFlight.current = controller
    setOidcError(false)
    setOidcSubmitting(true)
    try {
      const result = await oidcStart(organizationId, selected.publicHandle, controller.signal)
      if (!controller.signal.aborted) window.location.assign(readAuthorizationUrl(result?.authorizationUrl).href)
    } catch {
      if (!controller.signal.aborted) {
        inFlight.current = null
        setOidcSubmitting(false)
        setOidcError(true)
      }
    }
  }

  async function start(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!selected || inFlight.current) return

    const passwordInput = event.currentTarget.elements.namedItem('password')
    if (!(passwordInput instanceof HTMLInputElement) || !passwordInput.value) return
    const password = passwordInput.value
    passwordInput.value = ''
    const controller = new AbortController()
    inFlight.current = controller
    setError(false)
    setSubmitting(true)
    try {
      const result = await api.start(organizationId, selected.publicHandle, password, controller.signal)
      if (!controller.signal.aborted) window.location.assign(readAuthorizationUrl(result?.authorizationUrl).href)
    } catch {
      if (!controller.signal.aborted) {
        inFlight.current = null
        setSubmitting(false)
        setError(true)
      }
    }
  }

  if (options.isPending || options.isError || connections.length === 0) {
    return (
      <>
        {options.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('common.loading')}</p> : null}
        {options.isError ? <p role="alert" className="text-sm text-destructive">{t(`${labels}.optionsError`)}</p> : null}
        {options.isSuccess && connections.length === 0 ? (
          <p role="status" className="text-sm text-muted-foreground">{t(`${labels}.unavailable`)}</p>
        ) : null}
        <DialogFooter>
          <DialogClose asChild><Button variant="outline">{t('dialog.cancel')}</Button></DialogClose>
          {options.isError ? <Button onClick={() => void options.refetch()}>{t('organizations.retry')}</Button> : null}
        </DialogFooter>
      </>
    )
  }

  return (
    <form className="space-y-4" onSubmit={start} aria-busy={submitting || oidcSubmitting}>
      <div className="space-y-2">
        {connections.length === 1 ? (
          <>
            <p className="text-sm font-medium">{t(`${labels}.connection`)}</p>
            <p className="break-words text-sm text-muted-foreground">{selected?.displayName}</p>
          </>
        ) : (
          <>
            <Label htmlFor={connectionId}>{t(`${labels}.connection`)}</Label>
            <Select value={selectedHandle} onValueChange={setSelectedHandle} disabled={submitting || oidcSubmitting}>
              <SelectTrigger id={connectionId}>
                <SelectValue placeholder={t(`${labels}.selectConnection`)} />
              </SelectTrigger>
              <SelectContent>
                {connections.map(connection => (
                  <SelectItem key={connection.publicHandle} value={connection.publicHandle}>{connection.displayName}</SelectItem>
                ))}
              </SelectContent>
            </Select>
          </>
        )}
      </div>
      <div className="space-y-2">
        <Label htmlFor={passwordId}>{t(`${labels}.password`)}</Label>
        <Input id={passwordId} name="password" type="password" autoComplete="current-password" maxLength={1024} required
          disabled={!selected || submitting || oidcSubmitting} aria-invalid={error || undefined}
          aria-describedby={error ? errorId : oidcStart ? `${passwordId}-hint` : undefined}
        />
        {oidcStart ? <p id={`${passwordId}-hint`} className="text-xs text-muted-foreground">{t(`${labels}.passwordHint`)}</p> : null}
        {error ? <p id={errorId} role="alert" className="text-sm text-destructive">{t(`${labels}.startError`)}</p> : null}
      </div>
      {oidcStart ? (
        <div className="space-y-2 border-t border-border pt-4">
          <p className="text-sm font-medium">{t(`${labels}.oidcDivider`)}</p>
          <p className="text-xs text-muted-foreground">{t(`${labels}.oidcDescription`)}</p>
          <Button type="button" variant="outline" className="w-full" disabled={!selected || submitting || oidcSubmitting}
            onClick={() => void startOidc()}>
            {t(oidcSubmitting ? `${labels}.oidcStarting` : `${labels}.oidcStart`)}
          </Button>
          {oidcError ? <p role="alert" className="text-sm text-destructive">{t(`${labels}.oidcStartError`)}</p> : null}
        </div>
      ) : null}
      <DialogFooter>
        <DialogClose asChild><Button type="button" variant="outline">{t('dialog.cancel')}</Button></DialogClose>
        <Button type="submit" disabled={!selected || submitting || oidcSubmitting}>
          {t(submitting ? `${labels}.starting` : `${labels}.start`)}
        </Button>
      </DialogFooter>
    </form>
  )
}
