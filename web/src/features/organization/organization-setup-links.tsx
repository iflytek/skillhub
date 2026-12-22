import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { Link2, Plus, Trash2 } from 'lucide-react'
import { useState } from 'react'
import {
  ApiError,
  organizationSetupLinkApi,
  type OrganizationSetupLinkResponse,
  type OrganizationSetupLinkScope,
} from '@/api/client'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { withBasePath } from '@/shared/lib/base-path'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'

const ALL_SCOPES: OrganizationSetupLinkScope[] = [
  'DOMAINS',
  'LOGIN',
  'LOGIN_SECRETS',
  'DIRECTORY',
  'DIRECTORY_SECRETS',
]

function errorMessage(error: unknown, fallback: string) {
  return error instanceof ApiError && error.message ? error.message : fallback
}

function formatDate(value?: string) {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString()
}

export function OrganizationSetupLinksPanel({ organizationId, canManage = true }: { organizationId: string; canManage?: boolean }) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [copied, copy] = useCopyToClipboard()
  const key = ['organizations', organizationId, 'setup-links']
  const linksQuery = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => organizationSetupLinkApi.list(organizationId, signal),
  })
  const [createOpen, setCreateOpen] = useState(false)
  const [selectedScopes, setSelectedScopes] = useState<Set<OrganizationSetupLinkScope>>(
    new Set(['DOMAINS', 'LOGIN']),
  )
  const [recipientLabel, setRecipientLabel] = useState('')
  const [expiresInDays, setExpiresInDays] = useState('7')
  const [created, setCreated] = useState<OrganizationSetupLinkResponse | null>(null)
  const [revoking, setRevoking] = useState<OrganizationSetupLinkResponse | null>(null)

  const createMutation = useMutation({
    mutationFn: () => organizationSetupLinkApi.create(organizationId, {
      scopes: Array.from(selectedScopes),
      recipientLabel: recipientLabel.trim() || undefined,
      expiresInDays: Number(expiresInDays),
    }),
    onSuccess: (result) => {
      setCreated(result)
      queryClient.invalidateQueries({ queryKey: key })
      toast.success(t('organizationSetupLinks.created'))
    },
  })
  const revokeMutation = useMutation({
    mutationFn: (linkId: string) => organizationSetupLinkApi.revoke(organizationId, linkId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: key })
      toast.success(t('organizationSetupLinks.revoked'))
    },
  })

  function toggleScope(scope: OrganizationSetupLinkScope) {
    setSelectedScopes((current) => {
      const next = new Set(current)
      if (next.has(scope)) next.delete(scope)
      else next.add(scope)
      return next
    })
  }

  const linkUrl = created?.token
    ? `${window.location.origin}${withBasePath(`/enterprise-setup?token=${encodeURIComponent(created.token)}`)}`
    : ''

  return (
    <Card className="p-5">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 space-y-1">
          <div className="flex items-center gap-2">
            <Link2 className="size-4 text-muted-foreground" aria-hidden="true" />
            <h2 className="text-base font-semibold">{t('organizationSetupLinks.title')}</h2>
          </div>
          <p className="text-sm text-muted-foreground">{t('organizationSetupLinks.description')}</p>
        </div>
        {canManage ? (
          <Button type="button" size="sm" onClick={() => { setCreated(null); setCreateOpen(true) }}>
            <Plus className="size-4" aria-hidden="true" />
            {t('organizationSetupLinks.create')}
          </Button>
        ) : null}
      </div>

      <div className="mt-4">
        {linksQuery.isLoading ? (
          <p className="text-sm text-muted-foreground">{t('organizationSetupLinks.loading')}</p>
        ) : linksQuery.isError ? (
          <p className="text-sm text-destructive" role="alert">
            {errorMessage(linksQuery.error, t('organizationSetupLinks.loadError'))}
          </p>
        ) : !linksQuery.data?.length ? (
          <p className="text-sm text-muted-foreground">{t('organizationSetupLinks.empty')}</p>
        ) : (
          <ul className="divide-y divide-border rounded-lg border border-border">
            {linksQuery.data.map((link) => (
              <li key={link.id} className="flex flex-wrap items-start justify-between gap-3 p-3">
                <div className="min-w-0 space-y-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-sm font-medium">{link.recipientLabel || t('organizationSetupLinks.unnamedRecipient')}</span>
                    <span className={`inline-flex rounded-full border px-2 py-0.5 text-[11px] font-medium ${
                      link.status === 'ACTIVE'
                        ? 'border-emerald-500/20 bg-emerald-500/10 text-emerald-700 dark:text-emerald-400'
                        : 'border-border bg-muted text-muted-foreground'
                    }`}>{t(`organizationSetupLinks.status.${link.status ?? 'EXPIRED'}`)}</span>
                  </div>
                  <p className="text-xs text-muted-foreground">
                    {t('organizationSetupLinks.scopesLabel')}：{(link.scopes ?? []).map((scope) => t(`organizationSetupLinks.scope.${scope}`)).join(' / ')}
                  </p>
                  <p className="text-xs text-muted-foreground">
                    {t('organizationSetupLinks.expiresAt')}：{formatDate(link.expiresAt)} · {t('organizationSetupLinks.lastUsedAt')}：{formatDate(link.lastUsedAt)}
                  </p>
                </div>
                {canManage && link.status === 'ACTIVE' ? (
                  <Button type="button" variant="ghost" size="sm" onClick={() => setRevoking(link)}>
                    <Trash2 className="size-4" aria-hidden="true" />
                    {t('organizationSetupLinks.revoke')}
                  </Button>
                ) : null}
              </li>
            ))}
          </ul>
        )}
      </div>

      <Dialog open={createOpen} onOpenChange={(open) => { setCreateOpen(open); if (!open) setCreated(null) }}>
        <DialogContent className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
          <DialogHeader>
            <DialogTitle>{t('organizationSetupLinks.createTitle')}</DialogTitle>
            <DialogDescription>{t('organizationSetupLinks.createDescription')}</DialogDescription>
          </DialogHeader>
          {created ? (
            <div className="space-y-4">
              <div className="rounded-lg border border-emerald-500/30 bg-emerald-500/10 p-3 text-sm">
                <p className="font-medium">{t('organizationSetupLinks.generatedTitle')}</p>
                <p className="mt-1 text-xs text-muted-foreground">{t('organizationSetupLinks.generatedDescription')}</p>
                <div className="mt-3 flex items-start gap-2">
                  <code className="min-w-0 flex-1 break-all rounded-md border border-border bg-background px-2.5 py-2 text-xs">
                    {linkUrl}
                  </code>
                  <Button type="button" size="sm" variant="outline" onClick={() => copy(linkUrl)}>
                    {copied ? t('organizationSetupLinks.copied') : t('organizationSetupLinks.copy')}
                  </Button>
                </div>
              </div>
              <p className="text-xs text-muted-foreground">{t('organizationSetupLinks.expiresAt')}：{formatDate(created.expiresAt)}</p>
              <DialogFooter>
                <Button type="button" onClick={() => { setCreateOpen(false); setCreated(null) }}>
                  {t('dialog.close')}
                </Button>
              </DialogFooter>
            </div>
          ) : (
            <div className="space-y-4">
              <fieldset className="space-y-2">
                <legend className="text-sm font-medium">{t('organizationSetupLinks.scopesLabel')}</legend>
                {ALL_SCOPES.map((scope) => (
                  <label key={scope} className="flex items-start gap-2 rounded-md border border-border p-2.5 text-sm">
                    <input
                      type="checkbox"
                      className="mt-0.5 size-4 accent-[hsl(var(--primary))]"
                      checked={selectedScopes.has(scope)}
                      onChange={() => toggleScope(scope)}
                    />
                    <span>
                      <span className="block font-medium">{t(`organizationSetupLinks.scope.${scope}`)}</span>
                      <span className="block text-xs text-muted-foreground">{t(`organizationSetupLinks.scopeDescription.${scope}`)}</span>
                    </span>
                  </label>
                ))}
              </fieldset>
              <div className="space-y-1.5">
                <Label htmlFor="setup-link-recipient">{t('organizationSetupLinks.recipientLabel')}</Label>
                <Input
                  id="setup-link-recipient"
                  value={recipientLabel}
                  onChange={(event) => setRecipientLabel(event.target.value)}
                  placeholder={t('organizationSetupLinks.recipientPlaceholder')}
                  maxLength={200}
                />
              </div>
              <div className="space-y-1.5">
                <Label htmlFor="setup-link-expiry">{t('organizationSetupLinks.expiryLabel')}</Label>
                <Input
                  id="setup-link-expiry"
                  type="number"
                  min={1}
                  max={30}
                  value={expiresInDays}
                  onChange={(event) => setExpiresInDays(event.target.value)}
                />
                <p className="text-xs text-muted-foreground">{t('organizationSetupLinks.expiryHint')}</p>
              </div>
              {createMutation.isError ? (
                <p className="text-sm text-destructive" role="alert">
                  {errorMessage(createMutation.error, t('organizationSetupLinks.error'))}
                </p>
              ) : null}
              <DialogFooter>
                <Button type="button" variant="outline" onClick={() => setCreateOpen(false)}>
                  {t('dialog.cancel')}
                </Button>
                <Button
                  type="button"
                  disabled={createMutation.isPending || selectedScopes.size === 0}
                  onClick={() => createMutation.mutate()}
                >
                  {createMutation.isPending ? t('dialog.processing') : t('organizationSetupLinks.generate')}
                </Button>
              </DialogFooter>
            </div>
          )}
        </DialogContent>
      </Dialog>

      <ConfirmDialog
        open={Boolean(revoking)}
        onOpenChange={(open) => { if (!open) setRevoking(null) }}
        title={t('organizationSetupLinks.revokeTitle')}
        description={t('organizationSetupLinks.revokeDescription')}
        confirmText={t('organizationSetupLinks.revoke')}
        variant="destructive"
        onConfirm={async () => {
          if (!revoking?.id) return
          await revokeMutation.mutateAsync(revoking.id)
          setRevoking(null)
        }}
      />
    </Card>
  )
}
