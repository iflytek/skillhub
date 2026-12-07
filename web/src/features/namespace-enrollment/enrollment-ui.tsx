import { useEffect, useId, useReducer, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError } from '@/shared/lib/api-error'
import { cn } from '@/shared/lib/utils'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/shared/ui/dialog'

export const ENROLLMENT_PAGE_SIZE = 20
export const ENROLLMENT_META = { skipGlobalErrorHandler: true }

export function usePreviewExpired(expiresAt?: string) {
  const [, markExpired] = useReducer((count: number) => count + 1, 0)
  const deadline = expiresAt ? Date.parse(expiresAt) : undefined
  useEffect(() => {
    if (deadline === undefined || !Number.isFinite(deadline)) return
    const remaining = deadline - Date.now()
    if (remaining <= 0) return
    const timer = window.setTimeout(markExpired, Math.min(remaining, 2_147_483_647))
    return () => window.clearTimeout(timer)
  }, [deadline])
  return deadline !== undefined && deadline <= Date.now()
}

export function EnrollmentError({ error, onRetry }: { error: Error; onRetry?: () => void }) {
  const { t } = useTranslation()
  const status = error instanceof ApiError ? error.status : undefined
  const denied = status === 401 || status === 403
  const serverMessage = error instanceof ApiError && status !== undefined && status >= 400 && status < 500
    && error.serverMessage && error.serverMessage !== `HTTP ${status}` ? error.serverMessage : undefined
  return (
    <div className="flex flex-wrap items-start gap-2">
      <p role="alert" className="min-w-0 break-words text-sm text-destructive">
        {denied ? t('namespaceEnrollment.forbidden') : serverMessage || t('namespaceEnrollment.requestFailed')}
      </p>
      {!denied && onRetry ? <Button variant="outline" size="sm" onClick={onRetry}>{t('namespaceEnrollment.actions.tryAgain')}</Button> : null}
    </div>
  )
}

export function EnrollmentLoading() {
  const { t } = useTranslation()
  return <p role="status" className="text-sm text-muted-foreground">{t('common.loading')}</p>
}

export function EnrollmentStatus({ status }: { status?: string }) {
  const { t } = useTranslation()
  return (
    <span className={cn('inline-block rounded-md bg-muted px-2 py-0.5 text-xs font-medium text-foreground', {
      'bg-success/10 text-success': status === 'ACTIVE' || status === 'EFFECTIVE' || status === 'GRANTED' || status === 'COMPLETED',
      'bg-destructive/10 text-destructive': status === 'FAILED' || status === 'REVOKED' || status === 'STOPPED',
    })}>
      {status ? t('namespaceEnrollment.status.' + status, { defaultValue: t('namespaceEnrollment.unknown') }) : t('namespaceEnrollment.unknown')}
    </span>
  )
}

export function EnrollmentChoice({ children, description, type = 'checkbox', ...props }: {
  children: ReactNode
  description?: string
  type?: 'checkbox' | 'radio'
} & Omit<React.ComponentPropsWithoutRef<'input'>, 'children' | 'type'>) {
  const descriptionId = useId()
  return (
    <label className="flex min-h-9 items-start gap-2 py-1.5 text-sm">
      <input {...props} type={type} aria-describedby={description ? descriptionId : undefined}
        className="mt-0.5 size-4 shrink-0 accent-primary focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring" />
      <span className="min-w-0 break-words">
        {children}
        {description ? <span id={descriptionId} className="mt-0.5 block text-xs text-muted-foreground">{description}</span> : null}
      </span>
    </label>
  )
}

export function EnrollmentDialog({ title, description, busy, onClose, returnFocus, contentClassName, children }: {
  title: string
  description: string
  busy?: boolean
  onClose: () => void
  returnFocus?: () => void
  contentClassName?: string
  children: ReactNode
}) {
  return (
    <Dialog open onOpenChange={(open) => { if (!open && !busy) onClose() }}>
      <DialogContent hideClose aria-busy={busy}
        className={cn('max-h-[calc(100dvh-2rem)] w-[min(calc(100vw-2rem),42rem)] p-4 sm:p-6 [&_button]:h-auto [&_button]:min-h-8 [&_button]:whitespace-normal [&_button]:py-1', contentClassName)}
        onCloseAutoFocus={(event) => { if (returnFocus) { event.preventDefault(); returnFocus() } }}
        onEscapeKeyDown={(event) => { if (busy) event.preventDefault() }}
        onPointerDownOutside={(event) => event.preventDefault()}>
        <DialogHeader className="text-left">
          <DialogTitle className="break-words">{title}</DialogTitle>
          <DialogDescription>{description}</DialogDescription>
        </DialogHeader>
        {children}
      </DialogContent>
    </Dialog>
  )
}
