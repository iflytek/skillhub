import { useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, platformOrganizationLoginPolicyApi, type OrganizationLoginPolicyResponse } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'

export function AdminOrganizationLoginPolicyPage() {
  const { t } = useTranslation()
  const [organizationId, setOrganizationId] = useState('')
  const [reason, setReason] = useState('')
  const [result, setResult] = useState<OrganizationLoginPolicyResponse | null>(null)
  const suspend = useMutation({
    mutationFn: () => platformOrganizationLoginPolicyApi.suspend(organizationId.trim(), reason.trim()),
    onSuccess: setResult,
  })
  const restore = useMutation({
    mutationFn: () => platformOrganizationLoginPolicyApi.restore(organizationId.trim(), reason.trim()),
    onSuccess: setResult,
  })
  const pending = suspend.isPending || restore.isPending
  const error = suspend.error ?? restore.error
  const canSubmit = Boolean(organizationId.trim() && reason.trim()) && !pending

  return (
    <div className="mx-auto w-full max-w-3xl space-y-6 px-4 py-8">
      <div className="space-y-1">
        <h1 className="text-2xl font-semibold">{t('adminOrganizationLoginPolicy.title')}</h1>
        <p className="text-sm text-muted-foreground">{t('adminOrganizationLoginPolicy.description')}</p>
      </div>
      <Card className="space-y-4 p-5">
        <div className="space-y-1.5">
          <Label htmlFor="admin-policy-organization">{t('adminOrganizationLoginPolicy.organizationLabel')}</Label>
          <Input
            id="admin-policy-organization"
            value={organizationId}
            onChange={(event) => setOrganizationId(event.target.value)}
            placeholder={t('adminOrganizationLoginPolicy.organizationPlaceholder')}
          />
        </div>
        <div className="space-y-1.5">
          <Label htmlFor="admin-policy-reason">{t('adminOrganizationLoginPolicy.reasonLabel')}</Label>
          <Input
            id="admin-policy-reason"
            value={reason}
            onChange={(event) => setReason(event.target.value)}
            placeholder={t('adminOrganizationLoginPolicy.reasonPlaceholder')}
            maxLength={500}
          />
        </div>
        <div className="flex flex-wrap gap-2">
          <Button type="button" disabled={!canSubmit} onClick={() => suspend.mutate()}>
            {t('adminOrganizationLoginPolicy.suspend')}
          </Button>
          <Button type="button" variant="outline" disabled={!canSubmit} onClick={() => restore.mutate()}>
            {t('adminOrganizationLoginPolicy.restore')}
          </Button>
        </div>
        {error instanceof ApiError && error.message ? (
          <p className="text-sm text-destructive" role="alert">{error.message}</p>
        ) : error ? (
          <p className="text-sm text-destructive" role="alert">{t('adminOrganizationLoginPolicy.error')}</p>
        ) : null}
        {result ? (
          <div className="rounded-lg border border-border bg-muted/30 p-3 text-sm" role="status">
            <p className="font-medium">{t('adminOrganizationLoginPolicy.resultTitle')}</p>
            <p className="mt-1 text-muted-foreground">
              {t('adminOrganizationLoginPolicy.resultState')}：{result.state}
            </p>
          </div>
        ) : null}
      </Card>
    </div>
  )
}
