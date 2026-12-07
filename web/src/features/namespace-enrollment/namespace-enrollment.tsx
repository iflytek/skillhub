import { useQuery, useQueryClient } from '@tanstack/react-query'
import { Plus } from 'lucide-react'
import { useId, useRef, useState, type MouseEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { NamespaceEnrollmentApi, type EnrollmentPolicy } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { EnrollmentError, EnrollmentLoading, EnrollmentStatus, ENROLLMENT_META } from './enrollment-ui'
import { BackfillDialog } from './enrollment-backfill'
import { RuleDialog, type RuleAction } from './enrollment-rule'
import { EnrollmentHistory, type EnrollmentHistoryView } from './enrollment-history'

export type ManagedEnrollmentPolicy = EnrollmentPolicy & { id: number; version: number }
export type EnrollmentScope = {
  organizationId?: string
  queryKey: readonly ['namespace-enrollment', string, string | null]
  api: NamespaceEnrollmentApi
  refresh: (accessChanged?: boolean) => Promise<void>
}

type Props = { actorId: string; organizationId?: string }
type DialogState = { kind: 'create' } | { kind: RuleAction | 'backfill'; policyId: number }
type HistoryState = { policyId: number; view: EnrollmentHistoryView; runId?: string }

export function NamespaceEnrollment(props: Props) {
  return <EnrollmentWorkspace key={JSON.stringify([props.actorId, props.organizationId])} {...props} />
}

function EnrollmentWorkspace({ actorId, organizationId }: Props) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const headingId = useId()
  const heading = useRef<HTMLHeadingElement>(null)
  const opener = useRef<HTMLButtonElement>(null)
  const [dialog, setDialog] = useState<DialogState | null>(null)
  const [history, setHistory] = useState<HistoryState | null>(null)
  const api = new NamespaceEnrollmentApi(organizationId)
  const queryKey = ['namespace-enrollment', actorId, organizationId ?? null] as const
  const policies = useQuery({
    queryKey: [...queryKey, 'policies'],
    queryFn: ({ signal }) => api.list(signal),
    refetchOnWindowFocus: true,
    retry: false,
    meta: ENROLLMENT_META,
  })
  async function refresh(accessChanged = false) {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey }),
      ...(accessChanged ? [queryClient.invalidateQueries({ queryKey: ['namespaces'] }),
        queryClient.invalidateQueries({ queryKey: ['skills'] })] : []),
    ])
  }
  const scope: EnrollmentScope = { organizationId, queryKey, api, refresh }
  const records = (policies.data?.policies ?? []).filter((policy): policy is ManagedEnrollmentPolicy =>
    typeof policy.id === 'number' && typeof policy.version === 'number')
  const enabled = policies.data?.enabled === true
  const dialogPolicy = dialog && 'policyId' in dialog ? records.find((policy) => policy.id === dialog.policyId) : undefined
  const historyPolicy = history ? records.find((policy) => policy.id === history.policyId) : undefined

  function openDialog(event: MouseEvent<HTMLButtonElement>, next: DialogState) {
    opener.current = event.currentTarget
    setDialog(next)
  }
  function returnFocus() {
    const button = opener.current
    if (button?.isConnected && !button.disabled) button.focus({ preventScroll: true })
    else heading.current?.focus({ preventScroll: true })
  }

  return (
    <section data-testid="namespace-enrollment" aria-labelledby={headingId} className="flex min-w-0 flex-col gap-6">
      <header className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          {organizationId === undefined
            ? <h1 id={headingId} ref={heading} tabIndex={-1} className="text-balance text-2xl font-semibold">{t('namespaceEnrollment.title')}</h1>
            : <h2 id={headingId} ref={heading} tabIndex={-1} className="text-balance text-xl font-semibold">{t('namespaceEnrollment.title')}</h2>}
          <p className="mt-1 max-w-[68ch] text-pretty text-sm text-muted-foreground">
            {t(organizationId === undefined ? 'namespaceEnrollment.platformIntro' : 'namespaceEnrollment.organizationIntro')}
          </p>
        </div>
        {policies.isSuccess ? (
          <Button data-testid="enrollment-create" onClick={(event) => openDialog(event, { kind: 'create' })}>
            <Plus aria-hidden="true" className="size-4" />{t('namespaceEnrollment.actions.create')}
          </Button>
        ) : null}
      </header>
      {policies.isPending ? <EnrollmentLoading /> : null}
      {policies.isError ? <EnrollmentError error={policies.error} onRetry={() => void policies.refetch()} /> : null}
      {policies.isSuccess ? (
        <>
          {!enabled ? (
            <p role="status" className="rounded-lg border bg-muted/30 px-4 py-3 text-sm text-foreground">
              {t('namespaceEnrollment.featureDisabled')}
            </p>
          ) : null}
          {records.length === 0 ? <p className="border-t pt-4 text-sm text-muted-foreground">{t('namespaceEnrollment.empty')}</p> : (
            <ul className="divide-y rounded-lg border">
              {records.map((policy) => {
                const archived = policy.status === 'ARCHIVED'
                const active = policy.status === 'ACTIVE'
                const manageable = policy.manageable === true && !archived
                const targetNames = (policy.targets ?? []).map((target) => target.displayName || target.slug || target.id)
                return (
                  <li key={policy.id} className="flex min-w-0 flex-col gap-4 p-4 sm:p-5">
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <div className="min-w-0">
                        <h3 className="break-words font-semibold">{t('namespaceEnrollment.ruleName', { id: policy.id })}</h3>
                        <p className="mt-0.5 text-sm text-muted-foreground">
                          {t('namespaceEnrollment.audience.' + policy.audience, { defaultValue: t('namespaceEnrollment.unknown') })}
                          {' · '}{t('namespaceEnrollment.version', { version: policy.version })}
                        </p>
                      </div>
                      <EnrollmentStatus status={policy.status} />
                    </div>
                    <dl className="grid min-w-0 gap-2 text-sm sm:grid-cols-[minmax(8rem,12rem)_minmax(0,1fr)]">
                      <dt className="font-medium">{t('namespaceEnrollment.targets')}</dt>
                      <dd className="min-w-0 break-words">{targetNames.join(', ') || t('namespaceEnrollment.unknown')}</dd>
                      {policy.audience === 'EXTERNAL_SOURCES' ? (
                        <>
                          <dt className="font-medium">{t('namespaceEnrollment.sources')}</dt>
                          <dd className="min-w-0 break-words">{(policy.sources ?? []).map((source) => source.label || source.id).join(', ')}</dd>
                        </>
                      ) : null}
                      <dt className="font-medium">{t('namespaceEnrollment.role')}</dt>
                      <dd>{t('members.roleMember')}</dd>
                    </dl>
                    {policy.manageable !== true ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.readOnly')}</p> : (
                      <div className="flex flex-wrap items-center gap-2">
                        {manageable ? (
                          <>
                            {active ? (
                              <Button variant="outline" data-testid={'enrollment-pause-' + policy.id} onClick={(event) => openDialog(event, { kind: 'pause', policyId: policy.id })}>
                                {t('namespaceEnrollment.actions.pause')}
                              </Button>
                            ) : (
                              <Button disabled={!enabled} data-testid={(policy.status === 'PAUSED' ? 'enrollment-resume-' : 'enrollment-enable-') + policy.id}
                                onClick={(event) => openDialog(event, { kind: 'enable', policyId: policy.id })}>
                                {t(policy.status === 'PAUSED' ? 'namespaceEnrollment.actions.resume' : 'namespaceEnrollment.actions.enable')}
                              </Button>
                            )}
                            <Button variant="outline" data-testid={'enrollment-backfill-' + policy.id} disabled={!enabled || !active}
                              onClick={(event) => openDialog(event, { kind: 'backfill', policyId: policy.id })}>
                              {t('namespaceEnrollment.actions.backfill')}
                            </Button>
                            <Button variant="ghost" data-testid={'enrollment-edit-' + policy.id} onClick={(event) => openDialog(event, { kind: 'edit', policyId: policy.id })}>
                              {t('namespaceEnrollment.actions.edit')}
                            </Button>
                            <Button variant="ghost" data-testid={'enrollment-archive-' + policy.id} onClick={(event) => openDialog(event, { kind: 'archive', policyId: policy.id })}>
                              {t('namespaceEnrollment.actions.archive')}
                            </Button>
                          </>
                        ) : null}
                        {(['runs', 'grants', 'work', 'audit'] as const).map((view) => (
                          <Button key={view} variant="ghost" aria-expanded={history?.policyId === policy.id && history.view === view}
                            data-testid={'enrollment-' + (view === 'runs' ? 'backfill-results' : view) + '-' + policy.id}
                            onClick={() => setHistory((current) => current?.policyId === policy.id && current.view === view ? null : { policyId: policy.id, view })}>
                            {t('namespaceEnrollment.history.' + view)}
                          </Button>
                        ))}
                      </div>
                    )}
                    {history && historyPolicy?.id === policy.id && policy.manageable === true ? (
                      <EnrollmentHistory key={history.policyId + ':' + history.view + ':' + (history.runId ?? '')} scope={scope} policy={historyPolicy}
                        view={history.view} initialRunId={history.runId} canIssue={enabled && active} />
                    ) : null}
                  </li>
                )
              })}
            </ul>
          )}
        </>
      ) : null}
      {policies.isSuccess && dialog?.kind === 'create' ? (
        <RuleDialog scope={scope} action="create" onClose={() => setDialog(null)} returnFocus={returnFocus} />
      ) : null}
      {policies.isSuccess && dialog && dialog.kind !== 'create' && dialogPolicy?.manageable === true ? (
        dialog.kind === 'backfill' ? (
          <BackfillDialog key={dialogPolicy.id} scope={scope} policy={dialogPolicy}
            canIssue={enabled && dialogPolicy.status === 'ACTIVE'} onClose={() => setDialog(null)} returnFocus={returnFocus}
            onConfirmed={(runId) => { setDialog(null); setHistory({ policyId: dialogPolicy.id, view: 'runs', runId }) }} />
        ) : (
          <RuleDialog key={dialog.kind + ':' + dialogPolicy.id} scope={scope} action={dialog.kind} policy={dialogPolicy}
            enabled={enabled} onClose={() => setDialog(null)} returnFocus={returnFocus} />
        )
      ) : null}
    </section>
  )
}
