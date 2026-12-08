import { useQuery, useQueryClient } from '@tanstack/react-query'
import { Fragment, useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationLdapLinkApi } from '@/api/client'
import type { User } from '@/api/types'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectGroup, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

type Props = { viewer: Pick<User, 'userId' | 'displayName' | 'email'>; organizationId: string; organizationName: string }
type Review = { attempt: string; accountName: string; connectionId: string; connectionName: string }

export function OrganizationLdapLink({ viewer, organizationId, organizationName }: Props) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const id = useId()
  const inFlight = useRef<AbortController | null>(null)
  const usernameInput = useRef<HTMLInputElement>(null)
  const passwordInput = useRef<HTMLInputElement>(null)
  const currentPasswordInput = useRef<HTMLInputElement>(null)
  const confirmation = useRef<HTMLHeadingElement>(null)
  const noticeElement = useRef<HTMLParagraphElement>(null)
  const [open, setOpen] = useState(false)
  const [selectedId, setSelectedId] = useState('')
  const [review, setReview] = useState<Review>()
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState<'linked' | 'cancelError'>()
  const queryKey = ['organizations', viewer.userId, 'ldapLinkOptions', organizationId] as const
  const platformAccount = viewer.displayName.trim() || viewer.email?.trim()
  const options = useQuery({
    queryKey,
    queryFn: ({ signal }) => organizationLdapLinkApi.options(organizationId, signal),
    retry: false,
    gcTime: 0,
    meta: { skipGlobalErrorHandler: true },
  })
  const connections = options.isFetchedAfterMount && !options.error
    ? options.data?.flatMap(({ connectionId, displayName }) => connectionId && displayName ? [{ connectionId, displayName }] : []) ?? []
    : []
  const selected = selectedId ? connections.find(({ connectionId }) => connectionId === selectedId)
    : connections.length === 1 ? connections[0] : undefined
  const reviewAvailable = review && connections.some(({ connectionId }) => connectionId === review.connectionId)

  useEffect(() => () => inFlight.current?.abort(), [])
  useEffect(() => { if (review) confirmation.current?.focus() }, [review])

  async function prepare(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const username = usernameInput.current?.value.trim()
    const directoryPassword = passwordInput.current
    const platformPassword = currentPasswordInput.current
    if (!selected || inFlight.current || !directoryPassword || !platformPassword) return
    if (!username || !directoryPassword.value || !platformPassword.value) {
      setError('organizationLdapLink.prepareError')
      return
    }
    const body = { username, password: directoryPassword.value, currentPassword: platformPassword.value }
    directoryPassword.value = ''
    platformPassword.value = ''
    const controller = new AbortController()
    inFlight.current = controller
    setPending(true)
    setError('')
    try {
      const result = await organizationLdapLinkApi.prepare(organizationId, selected.connectionId, body, controller.signal)
      if (controller.signal.aborted) return
      if (!result.attempt || !result.accountName) throw new Error()
      setReview({ attempt: result.attempt, accountName: result.accountName, connectionId: selected.connectionId, connectionName: selected.displayName })
    } catch {
      if (!controller.signal.aborted) setError('organizationLdapLink.prepareError')
    } finally {
      if (!controller.signal.aborted) {
        inFlight.current = null
        setPending(false)
      }
    }
  }

  function close() {
    setOpen(false)
    setSelectedId('')
    setError('')
  }

  async function complete(action: 'confirm' | 'cancel') {
    if (inFlight.current) return
    if (!review) {
      close()
      return
    }
    const controller = new AbortController()
    inFlight.current = controller
    setPending(true)
    setError('')
    try {
      await organizationLdapLinkApi.complete(organizationId, review.connectionId, action, { attempt: review.attempt }, controller.signal)
      if (controller.signal.aborted) return
      close()
      if (action === 'confirm') {
        setNotice('linked')
        void queryClient.invalidateQueries({ queryKey })
      }
    } catch {
      if (controller.signal.aborted) return
      if (action === 'confirm') setError('organizationLdapLink.confirmError')
      else {
        close()
        setNotice('cancelError')
      }
    } finally {
      if (!controller.signal.aborted) {
        inFlight.current = null
        setReview(undefined)
        setPending(false)
      }
    }
  }

  return (
    <>
      {connections.length > 0 || open ? (
        <Dialog open={open} onOpenChange={(next) => {
          if (next) {
            setNotice(undefined)
            setOpen(true)
          } else void complete('cancel')
        }}>
          {connections.length > 0 ? (
            <DialogTrigger asChild>
              <Button variant="outline" size="sm" className="h-auto min-h-11 max-w-full whitespace-normal py-2 sm:min-h-7"
                aria-label={t('organizationLdapLink.openFor', { organizationName })}>
                {t('organizationLdapLink.open')}
              </Button>
            </DialogTrigger>
          ) : null}
          <DialogContent hideClose className="max-h-[calc(100dvh-2rem)] grid-cols-1 p-4 sm:p-6" onCloseAutoFocus={(event) => {
            if (noticeElement.current) {
              event.preventDefault()
              noticeElement.current.focus()
            }
          }}>
            <DialogHeader className="text-left">
              <DialogTitle>{t('organizationLdapLink.open')}</DialogTitle>
              <DialogDescription className="break-words text-muted-foreground">{t('organizationLdapLink.description', { organizationName })}</DialogDescription>
            </DialogHeader>
            {review ? (
              <div className="flex flex-col gap-4" aria-busy={pending}>
                <div className="flex flex-col gap-2">
                  <h3 ref={confirmation} tabIndex={-1}
                    className="w-fit max-w-full break-words rounded-sm font-medium focus:outline focus:outline-2 focus:outline-offset-2 focus:outline-ring">
                    {t('organizationLdapLink.review')}
                  </h3>
                  <p className="break-words text-sm text-muted-foreground">
                    {t('organizationLdapLink.reviewAccount', { accountName: review.accountName, connectionName: review.connectionName })}
                  </p>
                  {platformAccount ? (
                    <p className="break-words text-sm font-medium">
                      {t('organizationLdapLink.platformAccount', { accountName: platformAccount })}
                    </p>
                  ) : null}
                </div>
                {!reviewAvailable ? <p role="alert" className="text-sm text-destructive">{t('organizationLdapLink.unavailable')}</p> : null}
                <DialogFooter className="flex-col items-stretch sm:flex-wrap sm:justify-end [&>button]:h-auto [&>button]:min-h-11 [&>button]:whitespace-normal [&>button]:py-2">
                  <Button type="button" variant="outline" disabled={pending} onClick={() => void complete('cancel')}>{t('dialog.cancel')}</Button>
                  <Button type="button" disabled={pending || !reviewAvailable} onClick={() => void complete('confirm')}>
                    {t(pending ? 'dialog.processing' : 'organizationLdapLink.confirm')}
                  </Button>
                </DialogFooter>
              </div>
            ) : (
              <form className="flex flex-col gap-4" onSubmit={(event) => void prepare(event)} aria-busy={pending}>
                {connections.length === 0 ? (
                  <p role="alert" className="text-sm text-destructive">{t('organizationLdapLink.unavailable')}</p>
                ) : null}
                {connections.length > 1 ? (
                  <div className="flex flex-col gap-1.5">
                    <Label htmlFor={`${id}-connection`}>{t('organizationLdapLink.connection')}</Label>
                    <Select value={selectedId} disabled={pending} onValueChange={setSelectedId}>
                      <SelectTrigger id={`${id}-connection`}><SelectValue placeholder={t('organizationLdapLink.selectConnection')} /></SelectTrigger>
                      <SelectContent>
                        <SelectGroup>
                          {connections.map(({ connectionId, displayName }) => <SelectItem key={connectionId} value={connectionId}>{displayName}</SelectItem>)}
                        </SelectGroup>
                      </SelectContent>
                    </Select>
                  </div>
                ) : selected ? <p className="break-words text-sm font-medium">{selected.displayName}</p> : null}
                {selected ? (
                  <Fragment key={selected.connectionId}>
                    <div className="flex flex-col gap-1.5">
                      <Label htmlFor={`${id}-username`}>{t('login.ldapUsername')}</Label>
                      <Input id={`${id}-username`} ref={usernameInput} autoComplete="off" required maxLength={512} disabled={pending} />
                    </div>
                    <div className="flex flex-col gap-1.5">
                      <Label htmlFor={`${id}-password`}>{t('login.ldapPassword')}</Label>
                      <Input id={`${id}-password`} ref={passwordInput} type="password" autoComplete="off" required maxLength={4096} disabled={pending} />
                    </div>
                    <div className="flex flex-col gap-1.5">
                      <Label htmlFor={`${id}-current`}>{t('organizationLdapLink.currentPassword')}</Label>
                      <Input id={`${id}-current`} ref={currentPasswordInput} type="password" autoComplete="current-password" required maxLength={128} disabled={pending} />
                    </div>
                  </Fragment>
                ) : null}
                {error ? <p role="alert" className="text-sm text-destructive">{t(error)}</p> : null}
                <DialogFooter className="flex-col items-stretch sm:flex-wrap sm:justify-end [&>button]:h-auto [&>button]:min-h-11 [&>button]:whitespace-normal [&>button]:py-2">
                  <Button type="button" variant="outline" disabled={pending} onClick={close}>{t('dialog.cancel')}</Button>
                  <Button type="submit" disabled={pending || !selected}>{t(pending ? 'dialog.processing' : 'organizationLdapLink.prepare')}</Button>
                </DialogFooter>
              </form>
            )}
          </DialogContent>
        </Dialog>
      ) : null}
      {notice ? <p ref={noticeElement} tabIndex={-1} role={notice === 'linked' ? 'status' : 'alert'}
        className="basis-full text-sm text-muted-foreground">{t(`organizationLdapLink.${notice}`)}</p> : null}
    </>
  )
}
