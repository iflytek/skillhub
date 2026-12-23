import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { Link2, Plus, RotateCcw, Trash2 } from 'lucide-react'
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

type SetupPreset = 'sso' | 'login' | 'domains' | 'directory'

const PRESETS: Array<{ key: SetupPreset; scopes: OrganizationSetupLinkScope[]; secret?: boolean }> = [
  { key: 'sso', scopes: ['DOMAINS', 'LOGIN', 'LOGIN_SECRETS'], secret: true },
  { key: 'login', scopes: ['LOGIN', 'LOGIN_SECRETS'], secret: true },
  { key: 'domains', scopes: ['DOMAINS'] },
  { key: 'directory', scopes: ['DIRECTORY'] },
]

function presetScopes(preset: SetupPreset, canManageSecrets: boolean): OrganizationSetupLinkScope[] {
  const entry = PRESETS.find((item) => item.key === preset) ?? PRESETS[0]
  return entry.scopes.filter((scope) => canManageSecrets || scope !== 'LOGIN_SECRETS')
}

function errorMessage(error: unknown, fallback: string) {
  return error instanceof ApiError && error.message ? error.message : fallback
}

function formatDate(value?: string) {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString()
}

export function OrganizationSetupLinksPanel({
  organizationId,
  canManage = true,
  canManageSecrets = false,
}: {
  organizationId: string
  canManage?: boolean
  canManageSecrets?: boolean
}) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [copied, copy] = useCopyToClipboard()
  const key = ['organizations', organizationId, 'setup-links']
  const linksQuery = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => organizationSetupLinkApi.list(organizationId, signal),
  })
  const [createOpen, setCreateOpen] = useState(false)
  const [preset, setPreset] = useState<SetupPreset>('sso')
  const [recipientLabel, setRecipientLabel] = useState('')
  const [expiresInDays, setExpiresInDays] = useState('7')
  const [created, setCreated] = useState<OrganizationSetupLinkResponse | null>(null)
  const [revoking, setRevoking] = useState<OrganizationSetupLinkResponse | null>(null)
  const [reissuing, setReissuing] = useState<OrganizationSetupLinkResponse | null>(null)

  const createMutation = useMutation({
    mutationFn: () => organizationSetupLinkApi.create(organizationId, {
      scopes: presetScopes(preset, canManageSecrets),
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
  const reissueMutation = useMutation({
    mutationFn: (linkId: string) => organizationSetupLinkApi.reissue(organizationId, linkId),
    onSuccess: (result) => {
      setCreated(result)
      setCreateOpen(true)
      queryClient.invalidateQueries({ queryKey: key })
      toast.success(t('organizationSetupLinks.reissued'))
    },
  })

  const linkUrl = created?.token
    ? `${window.location.origin}${withBasePath(`/enterprise-setup?token=${encodeURIComponent(created.token)}`)}`
    : ''

  const linkStatus = (link: OrganizationSetupLinkResponse) => {
    if (link.status === 'ACTIVE' && link.redeemedAt) return 'USED'
    return link.status ?? 'EXPIRED'
  }
  const links = Array.isArray(linksQuery.data) ? linksQuery.data : []
  const currentLinks = links.filter((link) => link.status === 'ACTIVE')
  const historicalLinks = links.filter((link) => link.status !== 'ACTIVE')
  const renderLink = (link: OrganizationSetupLinkResponse) => {
    const status = linkStatus(link)
    return (
      <li key={link.id} className="flex flex-wrap items-start justify-between gap-3 p-3">
        <div className="min-w-0 space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <span className="text-sm font-medium">{link.recipientLabel || t('organizationSetupLinks.unnamedRecipient')}</span>
            <span className={`inline-flex rounded-full border px-2 py-0.5 text-[11px] font-medium ${
              status === 'ACTIVE'
                ? 'border-emerald-500/20 bg-emerald-500/10 text-emerald-700 dark:text-emerald-400'
                : status === 'USED'
                  ? 'border-sky-500/20 bg-sky-500/10 text-sky-700 dark:text-sky-300'
                  : 'border-border bg-muted text-muted-foreground'
            }`}>{t(`organizationSetupLinks.status.${status}`)}</span>
          </div>
          <p className="text-xs text-muted-foreground">
            {t('organizationSetupLinks.scopesLabel')}：{scopeLabel(link.scopes as OrganizationSetupLinkScope[] | undefined)}
          </p>
          <p className="text-xs text-muted-foreground">
            {t('organizationSetupLinks.expiresAt')}：{formatDate(link.expiresAt)}
            {link.redeemedAt ? ` · ${t('organizationSetupLinks.redeemedAt')}：${formatDate(link.redeemedAt)}` : ''}
          </p>
        </div>
        {canManage ? (
          <div className="flex flex-wrap items-center gap-1">
            {link.status !== 'REVOKED' ? (
              <Button type="button" variant="ghost" size="sm" onClick={() => setReissuing(link)}>
                <RotateCcw className="size-4" aria-hidden="true" />
                {t('organizationSetupLinks.reissue')}
              </Button>
            ) : null}
            {link.status === 'ACTIVE' ? (
              <Button type="button" variant="ghost" size="sm" onClick={() => setRevoking(link)}>
                <Trash2 className="size-4" aria-hidden="true" />
                {t('organizationSetupLinks.revoke')}
              </Button>
            ) : null}
          </div>
        ) : null}
      </li>
    )
  }
  const scopeLabel = (scopes: OrganizationSetupLinkScope[] | undefined) => {
    const values = scopes ?? []
    if (values.length === 3 && values.includes('DOMAINS') && values.includes('LOGIN') && values.includes('LOGIN_SECRETS')) {
      return t('organizationSetupLinks.presets.sso')
    }
    if (values.length === 2 && values.includes('LOGIN') && values.includes('LOGIN_SECRETS')) {
      return t('organizationSetupLinks.presets.login')
    }
    return values.map((scope) => t(`organizationSetupLinks.scope.${scope}`)).join(' / ')
  }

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
          <Button type="button" size="sm" onClick={() => { setCreated(null); setPreset('sso'); setCreateOpen(true) }}>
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
          <div className="space-y-3">
            {currentLinks.length ? (
              <ul className="divide-y divide-border rounded-lg border border-border">{currentLinks.map(renderLink)}</ul>
            ) : (
              <p className="text-sm text-muted-foreground">{t('organizationSetupLinks.noActive')}</p>
            )}
            {historicalLinks.length ? (
              <details className="rounded-lg border border-border bg-muted/20 px-3 py-2">
                <summary className="cursor-pointer text-sm font-medium">
                  {t('organizationSetupLinks.historyTitle', { count: historicalLinks.length })}
                </summary>
                <ul className="mt-2 divide-y divide-border rounded-lg border border-border bg-background">
                  {historicalLinks.map(renderLink)}
                </ul>
              </details>
            ) : null}
          </div>
        )}
      </div>

      <Dialog open={createOpen} onOpenChange={(open) => { setCreateOpen(open); if (!open) setCreated(null) }}>
        <DialogContent className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
          <DialogHeader>
            <DialogTitle>{created ? t('organizationSetupLinks.generatedTitle') : t('organizationSetupLinks.createTitle')}</DialogTitle>
            <DialogDescription>{created ? t('organizationSetupLinks.generatedDescription') : t('organizationSetupLinks.createDescription')}</DialogDescription>
          </DialogHeader>
          {created ? (
            <div className="space-y-4">
              <div className="rounded-lg border border-emerald-500/30 bg-emerald-500/10 p-3 text-sm">
                <div className="flex items-start gap-2">
                  <code className="min-w-0 flex-1 break-all rounded-md border border-border bg-background px-2.5 py-2 text-xs">
                    {linkUrl}
                  </code>
                  <Button type="button" size="sm" variant="outline" onClick={() => copy(linkUrl)}>
                    {copied ? t('organizationSetupLinks.copied') : t('organizationSetupLinks.copy')}
                  </Button>
                </div>
                <p className="mt-2 text-xs text-muted-foreground">
                  {t('organizationSetupLinks.scopesLabel')}：{scopeLabel(created.scopes as OrganizationSetupLinkScope[] | undefined)}
                </p>
              </div>
              <p className="text-xs text-muted-foreground">{t('organizationSetupLinks.expiresAt')}：{formatDate(created.expiresAt)}</p>
              <DialogFooter>
                <Button type="button" variant="outline" onClick={() => { setCreateOpen(false); setCreated(null) }}>
                  {t('dialog.close')}
                </Button>
                <Button type="button" onClick={async () => {
                  await copy(linkUrl)
                  setCreateOpen(false)
                  setCreated(null)
                }}>
                  {t('organizationSetupLinks.copyAndClose')}
                </Button>
              </DialogFooter>
            </div>
          ) : (
            <div className="space-y-4">
              <fieldset className="space-y-2">
                <legend className="text-sm font-medium">{t('organizationSetupLinks.presetLabel')}</legend>
                {PRESETS.map((item) => (
                  <label key={item.key} className="flex cursor-pointer items-start gap-2 rounded-md border p-2.5 text-sm">
                    <input
                      type="radio"
                      name="setup-link-preset"
                      className="mt-0.5 size-4 accent-[hsl(var(--primary))]"
                      checked={preset === item.key}
                      onChange={() => setPreset(item.key)}
                    />
                    <span>
                      <span className="block font-medium">{t(`organizationSetupLinks.presets.${item.key}`)}</span>
                      <span className="block text-xs text-muted-foreground">
                        {t(`organizationSetupLinks.presetDescription.${item.key}`)}
                        {item.secret && !canManageSecrets ? ` · ${t('organizationSetupLinks.secretPermissionRequired')}` : ''}
                      </span>
                    </span>
                  </label>
                ))}
              </fieldset>
              {!canManageSecrets && preset !== 'domains' && preset !== 'directory' ? (
                <p role="status" className="rounded-md border border-amber-500/30 bg-amber-500/10 p-2.5 text-xs text-amber-900 dark:text-amber-200">
                  {t('organizationSetupLinks.secretPermissionNotice')}
                </p>
              ) : null}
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
                  disabled={createMutation.isPending || presetScopes(preset, canManageSecrets).length === 0}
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

      <ConfirmDialog
        open={Boolean(reissuing)}
        onOpenChange={(open) => { if (!open) setReissuing(null) }}
        title={t('organizationSetupLinks.reissueTitle')}
        description={t('organizationSetupLinks.reissueDescription')}
        confirmText={t('organizationSetupLinks.reissue')}
        onConfirm={async () => {
          if (!reissuing?.id) return
          await reissueMutation.mutateAsync(reissuing.id)
          setReissuing(null)
        }}
      />
    </Card>
  )
}
