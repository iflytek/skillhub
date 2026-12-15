import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { organizationCasBindingApi, organizationLdapBindingApi } from '@/api/client'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Pagination } from '@/shared/components/pagination'
import { Button } from '@/shared/ui/button'

const PAGE_SIZE = 20

type Props = { organizationId: string; connectionId: string; viewerId: string; canManage: boolean; protocol: 'LDAP' | 'CAS' }

export function OrganizationLoginBindings({ organizationId, connectionId, viewerId, canManage, protocol }: Props) {
  const { t } = useTranslation()
  const isCas = protocol === 'CAS'
  const api = isCas ? organizationCasBindingApi : organizationLdapBindingApi
  const labels = isCas ? 'organizationCasBinding' : 'organizationLdapBinding'
  const id = useId()
  const queryClient = useQueryClient()
  const listTrigger = useRef<HTMLButtonElement>(null)
  const revokeTrigger = useRef<HTMLButtonElement>(null)
  const [expanded, setExpanded] = useState(false)
  const [page, setPage] = useState(0)
  const [target, setTarget] = useState<{ id: string; name: string }>()
  const [notice, setNotice] = useState<'revoked' | 'revokeError'>()
  const queryKey = ['organizations', viewerId, 'detail', organizationId, 'login-connections', isCas ? 'cas-bindings' : 'ldap-bindings', connectionId] as const
  const list = useQuery({
    queryKey: [...queryKey, page],
    queryFn: ({ signal }) => api.list(organizationId, connectionId, page, PAGE_SIZE, signal),
    enabled: expanded,
    meta: { skipGlobalErrorHandler: true },
  })
  const totalPages = Math.ceil((list.data?.total ?? 0) / PAGE_SIZE)

  return (
    <div className="flex flex-col gap-3">
      <Button ref={listTrigger} variant="outline" size="sm" className="self-start" aria-expanded={expanded}
        aria-controls={id} onClick={() => setExpanded(!expanded)}>{t(`${labels}.title`)}</Button>
      <div id={id} hidden={!expanded}>
        {expanded ? (
          <div className="flex flex-col gap-2 border-t border-border pt-3">
            {notice ? <p role={notice === 'revoked' ? 'status' : 'alert'} className="text-sm text-muted-foreground">{t(`${labels}.${notice}`)}</p> : null}
            {list.isPending ? <p role="status" className="text-sm text-muted-foreground">{t('organizations.loading')}</p> : null}
            {list.error ? (
              <div className="flex flex-wrap items-center gap-2">
                <p role="alert" className="text-sm text-destructive">{t('organizationLdapBinding.listError')}</p>
                <Button size="sm" variant="outline" onClick={() => void list.refetch()}>{t('organizations.retry')}</Button>
              </div>
            ) : null}
            {list.isSuccess && !list.data.items?.length ? <p className="text-sm text-muted-foreground">{t(`${labels}.empty`)}</p> : null}
            {list.isSuccess && !!list.data.items?.length ? (
              <ul className="divide-y divide-border">
                {list.data.items.map(({ id: bindingId, displayName, userId, status }) => {
                  const name = displayName || userId || t('organizationDirectoryEmployees.unnamed')
                  return (
                    <li key={bindingId} className="flex flex-wrap items-center justify-between gap-2 py-2">
                      <div className="min-w-0 text-sm">
                        <p className="break-words font-medium">{name}</p>
                        {userId && userId !== name ? <p className="break-all text-xs text-muted-foreground">{userId}</p> : null}
                        {status ? <p className="text-xs text-muted-foreground">{t(`organizationLdapBinding.status.${status}`, { defaultValue: status })}</p> : null}
                      </div>
                      {canManage && bindingId && status === 'ACTIVE' ? (
                        <Button size="sm" variant="outline" aria-haspopup="dialog" onClick={(event) => {
                          revokeTrigger.current = event.currentTarget
                          setNotice(undefined)
                          setTarget({ id: bindingId, name })
                        }}>{t('organizationLdapBinding.revoke')}</Button>
                      ) : null}
                    </li>
                  )
                })}
              </ul>
            ) : null}
            {totalPages > 1 || page > 0 ? (
              <Pagination compact page={page} totalPages={Math.max(page + 1, totalPages)} disabled={list.isFetching} onPageChange={setPage} />
            ) : null}
          </div>
        ) : null}
      </div>
      {canManage && target ? (
        <ConfirmDialog open variant="destructive" title={t(`${labels}.revokeTitle`)}
          description={t(`${labels}.revokeDescription`, { name: target.name })} confirmText={t('organizationLdapBinding.revoke')}
          onOpenChange={(open) => { if (!open) setTarget(undefined) }} onCloseAutoFocus={(event) => {
            event.preventDefault()
            if (revokeTrigger.current?.isConnected) revokeTrigger.current.focus()
            else listTrigger.current?.focus()
          }} onConfirm={async () => {
            try {
              await api.revoke(organizationId, connectionId, target.id)
              setNotice('revoked')
            } catch {
              setNotice('revokeError')
            }
            await Promise.all([
              queryClient.invalidateQueries({ queryKey }),
              queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, isCas ? 'casLinkOptions' : 'ldapLinkOptions', organizationId] }),
              ...isCas ? [] : ['ldap-directory', 'namespace-entitlements', 'directory-employees'].map((key) =>
                queryClient.invalidateQueries({ queryKey: ['organizations', viewerId, 'detail', organizationId, key] })),
            ])
          }} />
      ) : null}
    </div>
  )
}
