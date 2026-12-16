import { KeyRound } from 'lucide-react'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'
import { useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { buildApiUrl, organizationDirectoryConnectionApi as api, type OrganizationDirectoryConnection } from '@/api/client'
import type { FeishuDirectoryIndex } from '@/api/client'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { CopyButton } from '@/shared/components/copy-button'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { directoryEmployeeAccessKey, invalidateDirectorySourceEmployees } from './organization-directory-employee-queries'

const labels = 'organizationDirectoryConnections'
const workspace = 'organizationDirectoryWorkspace'

export function scimConnectionsKey(viewerId: string, organizationId: string) {
  return ['organizations', viewerId, 'detail', organizationId, 'directory-connections'] as const
}

export type ScimConnection = Omit<OrganizationDirectoryConnection, 'bootstrapToken'>
export type ScimCredentials = { endpoint: string; token: string }

type Scope = {
  viewerId: string
  organizationId: string
  canManage: boolean
  canRotateSecret: boolean
}

type Action = 'activate' | 'suspend' | 'disable' | 'rotateSecret'

export function ScimCredentialFields({ endpoint, token }: { endpoint: string; token?: string }) {
  const { t } = useTranslation()
  const publicEndpoint = /^https?:\/\//i.test(endpoint)
    ? endpoint
    : new URL(buildApiUrl(endpoint), window.location.origin).href

  return (
    <dl className="space-y-4">
      <div className="space-y-2">
        <dt className="text-sm font-medium">{t(`${labels}.endpoint`)}</dt>
        <dd className="flex flex-wrap items-center gap-2">
          <code className="min-w-0 flex-1 rounded-md bg-muted p-2 text-xs [overflow-wrap:anywhere]">{publicEndpoint}</code>
          <CopyButton text={publicEndpoint} ariaLabel={t(`${workspace}.copyEndpoint`)} />
        </dd>
      </div>
      {token ? (
        <div className="space-y-2">
          <dt className="text-sm font-medium">{t(`${workspace}.tokenLabel`)}</dt>
          <dd className="flex flex-wrap items-center gap-2">
            <code className="min-w-0 flex-1 rounded-md bg-muted p-2 text-xs [overflow-wrap:anywhere]">{token}</code>
            <CopyButton text={token} ariaLabel={t(`${workspace}.copyToken`)} />
          </dd>
          <dd className="text-sm text-muted-foreground">{t(`${labels}.tokenHint`)}</dd>
        </div>
      ) : null}
    </dl>
  )
}

export function updateScimConnection(queryClient: ReturnType<typeof useQueryClient>, viewerId: string,
  organizationId: string, connection: ScimConnection) {
  const key = scimConnectionsKey(viewerId, organizationId)
  queryClient.setQueryData<ScimConnection[]>(key, (current) => {
    const items = current ?? []
    if (items.some((item) => item.id === connection.id)) {
      return items.map((item) => item.id === connection.id ? connection : item)
    }
    return [...items, connection]
  })
  return Promise.all([
    queryClient.invalidateQueries({ queryKey: key, exact: true }),
    queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId) }),
  ])
}

export function OrganizationDirectoryConnections({ viewerId, organizationId, canManage, canRotateSecret, items, receipts }: Scope & {
  receipts?: FeishuDirectoryIndex['receipts']
  items: ScimConnection[]
}) {
  const { t, i18n } = useTranslation()
  const queryClient = useQueryClient()
  const [selectedId, setSelectedId] = useState<string>()
  const [disableId, setDisableId] = useState<string>()
  const [credentials, setCredentials] = useState<ScimCredentials>()
  const trigger = useRef<HTMLButtonElement>(null)
  const disableTrigger = useRef<HTMLButtonElement>(null)
  const settingsHeading = useRef<HTMLHeadingElement>(null)
  const settingsHeadingId = useId()
  const selected = items.find((item) => item.id === selectedId)
  const toDisable = canManage && items.find((item) => item.id === disableId && item.status !== 'DISABLED')

  const action = useMutation({
    mutationFn: async ({ connectionId, kind }: { connectionId: string; kind: Action }) => {
      const { bootstrapToken, ...connection } = await api[kind](organizationId, connectionId)
      if (kind === 'rotateSecret' && bootstrapToken) {
        setCredentials({ endpoint: connection.scimBaseUrl, token: bootstrapToken })
      }
      return connection
    },
    onSuccess: async (connection, { kind }) => {
      const scope = { viewerId, organizationId }
      await Promise.all([
        updateScimConnection(queryClient, viewerId, organizationId, connection),
        ...(kind !== 'rotateSecret' ? [
          invalidateDirectorySourceEmployees(queryClient, scope, connection.id),
          queryClient.invalidateQueries({ queryKey: directoryEmployeeAccessKey(scope) }),
        ] : []),
      ])
      toast.success(t(`${labels}.saved`))
    },
    onError: (error) => toast.error(t('organizations.failed'), error.message),
  })

  const busy = action.isPending
  const closeSettings = () => {
    setSelectedId(undefined)
    setCredentials(undefined)
  }

  return (
    <>
      {items.map((item, index) => {
        const receipt = receipts?.find((entry) => entry.connectionId === item.id)
        const activateLabel = item.status === 'SUSPENDED' ? 'resume' : 'activate'
        return (
          <div key={item.id} className="flex flex-wrap items-center justify-between gap-3 px-4 py-4 sm:px-5">
            <div className="flex min-w-0 items-start gap-3">
              <span className="grid size-9 shrink-0 place-items-center rounded-lg bg-muted text-muted-foreground">
                <KeyRound className="size-4" aria-hidden="true" />
              </span>
              <div className="min-w-0 space-y-1">
                <h3 id={`organization-directory-source-${item.id}`} tabIndex={-1} className="scroll-mt-24 text-sm font-semibold">
                  {t(`${labels}.scim`)}
                  {items.length > 1 ? <span className="ml-1 text-muted-foreground">{index + 1}</span> : null}
                </h3>
                <p className="text-xs text-muted-foreground">{t(`${workspace}.scimMode`)}</p>
                {receipts ? <p className="text-xs text-muted-foreground">{receipt?.receivedAt
                  ? t(`${workspace}.received`, { date: formatLocalDateTime(receipt.receivedAt, i18n.language), http: receipt.httpStatus })
                  : t(`${workspace}.noReceipt`)}</p> : null}
              </div>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <span className="rounded-full bg-muted px-2.5 py-1 text-xs font-medium">
                {t(`${labels}.status.${item.status}`, { defaultValue: item.status })}
              </span>
              {canManage && (item.status === 'DRAFT' || item.status === 'SUSPENDED') ? (
                <Button size="sm" disabled={busy} onClick={() => action.mutate({ connectionId: item.id, kind: 'activate' })}>
                  {t(`${labels}.${activateLabel}`)}
                </Button>
              ) : null}
              {canManage && item.status === 'ACTIVE' ? (
                <Button size="sm" variant="outline" disabled={busy} onClick={() => action.mutate({ connectionId: item.id, kind: 'suspend' })}>
                  {t(`${labels}.suspend`)}
                </Button>
              ) : null}
              <Button size="sm" variant="ghost" aria-haspopup="dialog" disabled={busy}
                onClick={(event) => {
                  trigger.current = event.currentTarget
                  setSelectedId(item.id)
                }}>
                {t(`${workspace}.sourceSettings`)}
              </Button>
            </div>
          </div>
        )
      })}

      <Dialog open={!!selected} onOpenChange={(open) => { if (!open && !busy) closeSettings() }}>
        <DialogContent hideClose={busy} aria-labelledby={settingsHeadingId}
          onCloseAutoFocus={(event) => {
            event.preventDefault()
            if (trigger.current?.isConnected && !trigger.current.disabled) trigger.current.focus()
          }}>
          <DialogHeader>
            <DialogTitle id={settingsHeadingId} ref={settingsHeading} tabIndex={-1}>
              {t(credentials ? `${labels}.tokenTitle` : `${labels}.scim`)}
            </DialogTitle>
            <DialogDescription>{t(`${workspace}.scimMode`)}</DialogDescription>
          </DialogHeader>
          {selected ? <>
            <ScimCredentialFields
              endpoint={credentials && canRotateSecret ? credentials.endpoint : selected.scimBaseUrl}
              token={canRotateSecret ? credentials?.token : undefined} />
            <p className="text-sm text-muted-foreground">{t(`${labels}.secretVersion`, { version: selected.secretVersion })}</p>
            <DialogFooter className="sm:justify-end">
              {canManage && selected.status !== 'DISABLED' && !credentials ? (
                <Button size="sm" variant="ghost" className="text-destructive" disabled={busy}
                  onClick={(event) => {
                    disableTrigger.current = event.currentTarget
                    setDisableId(selected.id)
                  }}>
                  {t(`${labels}.disable`)}
                </Button>
              ) : null}
              {canRotateSecret && !credentials ? (
                <Button size="sm" variant="outline" disabled={busy} onClick={() => action.mutate({ connectionId: selected.id, kind: 'rotateSecret' })}>
                  {t(busy ? 'dialog.processing' : `${labels}.rotate`)}
                </Button>
              ) : null}
              <Button size="sm" disabled={busy} onClick={closeSettings}>{t('dialog.close')}</Button>
            </DialogFooter>
          </> : null}
        </DialogContent>
      </Dialog>
      <ConfirmDialog open={!!toDisable} variant="destructive" onOpenChange={(open) => { if (!open) setDisableId(undefined) }}
        title={t(`${workspace}.disableTitle`)} description={t(`${workspace}.disableImpact`)}
        confirmText={t(`${labels}.disable`)}
        onCloseAutoFocus={(event) => {
          event.preventDefault()
          if (disableTrigger.current?.isConnected && !disableTrigger.current.disabled) disableTrigger.current.focus()
          else settingsHeading.current?.focus()
        }}
        onConfirm={async () => {
          if (!toDisable || busy) return false
          try {
            await action.mutateAsync({ connectionId: toDisable.id, kind: 'disable' })
            return true
          } catch {
            return false
          }
        }} />
    </>
  )
}
