import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { AlertTriangle, CheckCircle2, ShieldCheck } from 'lucide-react'
import { ApiError, organizationLoginPolicyApi } from '@/api/client'
import { onboardingOverviewKey } from './organization-onboarding-overview-key'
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

interface OrganizationLoginPolicyCardProps {
  viewerId: string
  organizationId: string
  organizationSlug?: string
}

function policyErrorMessage(error: unknown, fallback: string) {
  if (error instanceof ApiError && error.message) return error.message
  return fallback
}

export function OrganizationLoginPolicyCard({ viewerId, organizationId, organizationSlug }: OrganizationLoginPolicyCardProps) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [preview, setPreview] = useState<boolean | null>(null)
  const key = ['organizations', organizationId, 'login-policy', viewerId]
  const policyQuery = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => organizationLoginPolicyApi.get(organizationId, signal),
  })
  const mutation = useMutation({
    mutationFn: (body: { enabled: boolean; expectedVersion: number }) =>
      organizationLoginPolicyApi.update(organizationId, body),
    onSuccess: (updated) => {
      queryClient.setQueryData(key, updated)
      queryClient.invalidateQueries({ queryKey: key })
      queryClient.invalidateQueries({ queryKey: onboardingOverviewKey(viewerId, organizationId) })
      toast.success(t('organizationLoginPolicy.saved'))
    },
  })

  if (policyQuery.isLoading) {
    return (
      <Card className="p-5">
        <p className="text-sm text-muted-foreground">{t('organizationLoginPolicy.loading')}</p>
      </Card>
    )
  }
  if (policyQuery.isError || !policyQuery.data) {
    return (
      <Card className="p-5">
        <p className="text-sm text-destructive" role="alert">
          {policyErrorMessage(policyQuery.error, t('organizationLoginPolicy.loadError'))}
        </p>
      </Card>
    )
  }

  const policy = policyQuery.data
  const state = policy.state ?? 'OPTIONAL'
  const suspended = state === 'SUSPENDED' || state === 'EMERGENCY_SUSPENDED'
  const stateLabel = t(`organizationLoginPolicy.state.${state}`, { defaultValue: state })
  const reason = policy.suspendedReason
  const reasonLabel = reason ? t(`organizationLoginPolicy.reason.${reason}`, { defaultValue: reason }) : null
  const returnTo = typeof window !== 'undefined' ? window.location.pathname + window.location.search : ''
  const loginHref = organizationSlug
    ? withBasePath(`/login?${new URLSearchParams({ organization: organizationSlug, returnTo })}`)
    : null
  const canAct = Boolean(policy.canManage && policy.enterpriseSessionVerified)
  const blockedLabel = policy.blockedReason
    ? t(`organizationLoginPolicy.blocked.${policy.blockedReason}`, { defaultValue: policy.blockedReason })
    : null

  function update(enabled: boolean) {
    if (!policy) return
    mutation.mutate({ enabled, expectedVersion: policy.version ?? 0 })
  }

  return (
    <>
    <Card className="p-5">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <ShieldCheck className="size-4 text-muted-foreground" aria-hidden="true" />
            <h2 className="text-base font-semibold">{t('organizationLoginPolicy.title')}</h2>
            <span className={`inline-flex items-center rounded-full border px-2 py-0.5 text-[11px] font-medium ${
              state === 'REQUIRED'
                ? 'border-emerald-500/20 bg-emerald-500/10 text-emerald-700 dark:text-emerald-400'
                : suspended
                  ? 'border-amber-500/20 bg-amber-500/10 text-amber-800 dark:text-amber-300'
                  : 'border-border bg-muted text-muted-foreground'
            }`}>{stateLabel}</span>
          </div>
          <p className="text-sm text-muted-foreground">{t('organizationLoginPolicy.description')}</p>
        </div>
        {policy.canManage ? (
          <div className="flex flex-wrap gap-2">
            {policy.enterpriseSessionVerified ? (
              <span className="inline-flex items-center gap-1 text-xs text-emerald-700 dark:text-emerald-400">
                <CheckCircle2 className="size-3.5" aria-hidden="true" />
                {t('organizationLoginPolicy.verifiedSession')}
              </span>
            ) : loginHref ? (
              <a className="btn btn-outline h-8 px-3 text-xs" href={loginHref}>
                {t('organizationLoginPolicy.verifySession')}
              </a>
            ) : null}
          </div>
        ) : null}
      </div>

      {suspended ? (
        <div className="mt-4 flex gap-3 rounded-lg border border-amber-500/30 bg-amber-500/10 p-3 text-sm text-amber-900 dark:text-amber-200">
          <AlertTriangle className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
          <div className="min-w-0">
            <p className="font-medium">
              {state === 'EMERGENCY_SUSPENDED'
                ? t('organizationLoginPolicy.emergencySuspended')
                : t('organizationLoginPolicy.autoSuspended')}
            </p>
            {reasonLabel ? <p className="mt-1 break-words text-xs opacity-90">{reasonLabel}</p> : null}
          </div>
        </div>
      ) : null}

      <div className="mt-4 grid gap-2 text-sm sm:grid-cols-3">
        <div className="rounded-lg border border-border bg-muted/20 px-3 py-2">
          <div className="text-xs text-muted-foreground">{t('organizationLoginPolicy.membersLabel')}</div>
          <div className="mt-1 text-lg font-semibold">{policy.activeMemberCount ?? 0}</div>
        </div>
        <div className="rounded-lg border border-border bg-muted/20 px-3 py-2">
          <div className="text-xs text-muted-foreground">{t('organizationLoginPolicy.unboundLabel')}</div>
          <div className="mt-1 text-lg font-semibold">{policy.unboundMemberCount ?? 0}</div>
        </div>
        <div className="rounded-lg border border-border bg-muted/20 px-3 py-2">
          <div className="text-xs text-muted-foreground">{t('organizationLoginPolicy.activeConnectionsLabel')}</div>
          <div className="mt-1 text-lg font-semibold">{policy.connections?.length ?? 0}</div>
        </div>
      </div>

      {blockedLabel && state !== 'REQUIRED' ? (
        <p className="mt-3 text-xs text-amber-800 dark:text-amber-300">{blockedLabel}</p>
      ) : null}
      <p className="mt-3 text-xs text-muted-foreground">{t('organizationLoginPolicy.machineCredentialsNotice')}</p>

      {policy.canManage ? (
        <div className="mt-4 flex flex-wrap gap-2">
          {state === 'REQUIRED' ? (
            <Button
              type="button"
              variant="outline"
              disabled={mutation.isPending || !policy.enterpriseSessionVerified}
              onClick={() => setPreview(false)}
            >
              {t('organizationLoginPolicy.disable')}
            </Button>
          ) : (
            <Button
              type="button"
              disabled={mutation.isPending || !canAct || !policy.eligible}
              onClick={() => setPreview(true)}
            >
              {state === 'OPTIONAL' ? t('organizationLoginPolicy.enable') : t('organizationLoginPolicy.reenable')}
            </Button>
          )}
          {state !== 'OPTIONAL' && state !== 'REQUIRED' ? (
            <Button
              type="button"
              variant="outline"
              disabled={mutation.isPending || !policy.enterpriseSessionVerified}
              onClick={() => setPreview(false)}
            >
              {t('organizationLoginPolicy.disable')}
            </Button>
          ) : null}
        </div>
      ) : null}
      {mutation.isError ? (
        <p className="mt-3 text-sm text-destructive" role="alert">
          {policyErrorMessage(mutation.error, t('organizationLoginPolicy.updateError'))}
        </p>
      ) : null}
    </Card>
    <Dialog open={preview !== null} onOpenChange={(open) => { if (!open) setPreview(null) }}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>
            {preview ? t('organizationLoginPolicy.previewTitleEnable') : t('organizationLoginPolicy.previewTitleDisable')}
          </DialogTitle>
          <DialogDescription>{t('organizationLoginPolicy.previewDescription')}</DialogDescription>
        </DialogHeader>
        <div className="space-y-3 text-sm">
          <div className="grid gap-2 sm:grid-cols-3">
            <div className="rounded-lg border border-border bg-muted/20 px-3 py-2">
              <div className="text-xs text-muted-foreground">{t('organizationLoginPolicy.membersLabel')}</div>
              <div className="mt-1 font-semibold">{policy.activeMemberCount ?? 0}</div>
            </div>
            <div className="rounded-lg border border-border bg-muted/20 px-3 py-2">
              <div className="text-xs text-muted-foreground">{t('organizationLoginPolicy.unboundLabel')}</div>
              <div className="mt-1 font-semibold">{policy.unboundMemberCount ?? 0}</div>
            </div>
            <div className="rounded-lg border border-border bg-muted/20 px-3 py-2">
              <div className="text-xs text-muted-foreground">{t('organizationLoginPolicy.activeConnectionsLabel')}</div>
              <div className="mt-1 font-semibold">{policy.connections?.length ?? 0}</div>
            </div>
          </div>
          {policy.connections?.length ? (
            <ul className="divide-y divide-border rounded-lg border border-border text-xs">
              {policy.connections.map((connection) => (
                <li key={connection.id} className="flex items-center justify-between gap-2 px-3 py-2">
                  <span className="break-words font-medium">{connection.displayName}</span>
                  <span className="text-muted-foreground">{connection.protocol} · {t(`organizationConnections.status.${connection.status}`, { defaultValue: connection.status })}</span>
                </li>
              ))}
            </ul>
          ) : null}
          <p className="text-xs text-muted-foreground">{t('organizationLoginPolicy.machineCredentialsNotice')}</p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" onClick={() => setPreview(null)}>
            {t('dialog.cancel')}
          </Button>
          <Button
            type="button"
            disabled={mutation.isPending || (preview === true && (!policy.eligible || !policy.enterpriseSessionVerified))}
            onClick={() => {
              if (preview === null) return
              update(preview)
              setPreview(null)
            }}
          >
            {preview ? t('organizationLoginPolicy.enable') : t('organizationLoginPolicy.disable')}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
    </>
  )
}
