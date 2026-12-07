import { useMutation, useQuery } from '@tanstack/react-query'
import { useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { EnrollmentImpact, EnrollmentImpactRequest, EnrollmentPolicy, EnrollmentTarget } from '@/api/client'
import { Pagination } from '@/shared/components/pagination'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'
import { DialogFooter } from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { EnrollmentChoice, EnrollmentDialog, EnrollmentError, EnrollmentLoading, ENROLLMENT_META, ENROLLMENT_PAGE_SIZE, usePreviewExpired } from './enrollment-ui'
import type { EnrollmentScope, ManagedEnrollmentPolicy } from './namespace-enrollment'

export type RuleAction = 'edit' | 'enable' | 'pause' | 'archive'
type Audience = NonNullable<EnrollmentPolicy['audience']>
const MAX_RULE_SELECTION = 50

type Props = {
  scope: EnrollmentScope
  onClose: () => void
  returnFocus: () => void
} & ({ action: 'create'; policy?: undefined; enabled?: undefined; predecessor?: ManagedEnrollmentPolicy } | {
  action: RuleAction
  policy: ManagedEnrollmentPolicy
  enabled: boolean
  predecessor?: undefined
})

export function RuleDialog(props: Props) {
  const { scope, policy, action, predecessor, onClose, returnFocus } = props
  const { t, i18n } = useTranslation()
  const formId = useId()
  const reviewHeading = useRef<HTMLHeadingElement>(null)
  const [baseVersion] = useState(policy?.version)
  const [predecessorVersion] = useState(predecessor?.version)
  const [audience, setAudience] = useState<Audience | undefined>(() =>
    policy?.audience ?? (scope.organizationId === undefined ? undefined : 'ORGANIZATION'))
  const [targets, setTargets] = useState<EnrollmentTarget[]>(policy?.targets ?? [])
  const [sourceIds, setSourceIds] = useState(() => (policy?.sources ?? []).flatMap((source) => source.id ? [source.id] : []))
  const [confirmAll, setConfirmAll] = useState(false)
  const [impact, setImpact] = useState<EnrollmentImpact | null>(null)
  const [targetSearch, setTargetSearch] = useState('')
  const [targetPage, setTargetPage] = useState(0)
  const configuring = action === 'create' || action === 'edit'
  const previewing = action === 'archive' || action === 'edit'
  const changed = policy?.version !== baseVersion || predecessor?.version !== predecessorVersion
  const sourceQuery = useQuery({
    queryKey: [...scope.queryKey, 'sources', i18n.resolvedLanguage],
    queryFn: ({ signal }) => scope.api.sources(signal),
    enabled: action === 'create' && audience === 'EXTERNAL_SOURCES',
    retry: false,
    meta: ENROLLMENT_META,
  })
  const targetQuery = useQuery({
    queryKey: [...scope.queryKey, 'targets', targetSearch.trim(), targetPage],
    queryFn: ({ signal }) => scope.api.targets(targetSearch.trim(), targetPage, ENROLLMENT_PAGE_SIZE, signal),
    enabled: configuring && !impact,
    retry: false,
    meta: ENROLLMENT_META,
  })
  const save = useMutation({
    mutationFn: async () => {
      const targetNamespaceIds = targets.flatMap((target) => typeof target.id === 'number' ? [target.id] : [])
      const sources = audience === 'EXTERNAL_SOURCES' ? sourceIds : []
      if (action === 'create' && audience) {
        await scope.api.create({
          audience, targetNamespaceIds, sourceIds: sources, role: 'MEMBER', confirmAllAccounts: audience === 'ALL_ACCOUNTS' && confirmAll,
          ...(predecessor && { predecessorPolicyId: predecessor.id, predecessorPolicyVersion: predecessorVersion }),
        })
      } else if (policy && baseVersion !== undefined) {
        if (action === 'enable') await scope.api.enable(policy.id, { version: baseVersion })
        else if (action === 'pause') await scope.api.pause(policy.id, { version: baseVersion })
        else if (impact?.previewId) await scope.api.applyImpact(policy.id, { version: baseVersion, previewId: impact.previewId, confirmed: true })
      }
      await scope.refresh(previewing)
      onClose()
    },
    meta: ENROLLMENT_META,
  })
  const preview = useMutation({
    mutationFn: (request: EnrollmentImpactRequest) => {
      if (!policy) throw new Error('Impact needs an enrollment policy')
      return scope.api.previewImpact(policy.id, request)
    },
    onSuccess: (result) => {
      setImpact(result)
      requestAnimationFrame(() => reviewHeading.current?.focus())
    },
    meta: ENROLLMENT_META,
  })

  function toggleTarget(target: EnrollmentTarget, checked: boolean) {
    setTargets((current) => checked ? [...current, target] : current.filter((entry) => entry.id !== target.id))
  }
  function toggleSource(id: string, checked: boolean) {
    setSourceIds((current) => checked ? [...current, id] : current.filter((entry) => entry !== id))
  }
  function changeAudience(next: Audience) {
    setAudience(next)
    setConfirmAll(false)
    setSourceIds([])
  }
  function submit() {
    if (busy || changed || !canSubmit || (impact?.expiresAt && Date.parse(impact.expiresAt) <= Date.now())) return
    if (previewing && !impact && baseVersion !== undefined) {
      preview.mutate({
        version: baseVersion,
        action: action === 'archive' ? 'ARCHIVE' : 'UPDATE',
        targetNamespaceIds: action === 'archive' ? [] : targets.flatMap((target) => typeof target.id === 'number' ? [target.id] : []),
        sourceIds: action === 'archive' || audience !== 'EXTERNAL_SOURCES' ? [] : sourceIds,
      })
    } else {
      save.mutate()
    }
  }

  const targetItems = targetQuery.data?.items ?? []
  const sourceItems = action === 'edit' ? policy.sources ?? [] : sourceQuery.data ?? []
  const busy = save.isPending || preview.isPending
  const error = preview.error || save.error
  const resuming = action === 'enable' && policy.status === 'PAUSED'
  const titleKey = predecessor ? 'createSuccessor' : resuming ? 'resume' : action
  const expired = usePreviewExpired(impact?.expiresAt)
  const validConfig = !!audience && targets.length > 0
    && (audience !== 'EXTERNAL_SOURCES' || sourceIds.length > 0 && (action === 'edit' || sourceQuery.isSuccess))
    && (action !== 'create' || audience !== 'ALL_ACCOUNTS' || confirmAll)
  const edited = action !== 'edit' || targets.length !== policy.targets?.length || sourceIds.length !== policy.sources?.length
    || targets.some((target) => !policy.targets?.some((original) => original.id === target.id))
  const canSubmit = impact ? !!impact.previewId && !expired
    : configuring ? validConfig && edited : action !== 'enable' || props.enabled
  const primaryText = impact ? action === 'archive' ? 'confirmArchive' : 'confirmChanges'
    : previewing ? 'previewImpact' : action === 'create' ? 'createDraft' : resuming ? 'resume' : action
  const primaryTestId = impact ? 'enrollment-impact-confirm' : previewing ? 'enrollment-impact-preview'
    : action === 'create' ? 'enrollment-create-draft' : 'enrollment-lifecycle-confirm'

  return (
    <EnrollmentDialog title={t('namespaceEnrollment.dialog.' + titleKey)} description={t('namespaceEnrollment.dialog.' + titleKey + 'Help')}
      busy={busy} onClose={onClose} returnFocus={returnFocus}>
      <form id={formId} className="flex min-w-0 flex-col gap-4" onSubmit={(event) => { event.preventDefault(); submit() }}>
        {configuring && !impact ? (
          <fieldset disabled={busy || changed} className="flex min-w-0 flex-col gap-4">
            {predecessor ? (
              <p className="text-sm">
                <span className="font-medium">{t('namespaceEnrollment.replacement.predecessor')}</span>{' · '}
                {t('namespaceEnrollment.ruleRevision', { id: predecessor.id, version: predecessorVersion })}
              </p>
            ) : null}
            {action === 'create' && scope.organizationId === undefined ? (
              <fieldset className="min-w-0">
                <legend className="mb-1 text-sm font-semibold">{t('namespaceEnrollment.audience.label')}</legend>
                <EnrollmentChoice type="radio" name={formId + '-audience'} data-testid="enrollment-audience-external"
                  checked={audience === 'EXTERNAL_SOURCES'} onChange={() => changeAudience('EXTERNAL_SOURCES')}>
                  {t('namespaceEnrollment.audience.EXTERNAL_SOURCES')}
                </EnrollmentChoice>
                <EnrollmentChoice type="radio" name={formId + '-audience'} data-testid="enrollment-audience-all"
                  checked={audience === 'ALL_ACCOUNTS'} onChange={() => changeAudience('ALL_ACCOUNTS')}>
                  {t('namespaceEnrollment.audience.ALL_ACCOUNTS')}
                </EnrollmentChoice>
              </fieldset>
            ) : (
              <p className="text-sm"><span className="font-medium">{t('namespaceEnrollment.audience.label')}</span>{' · '}
                {t('namespaceEnrollment.audience.' + audience, { defaultValue: t('namespaceEnrollment.unknown') })}
              </p>
            )}
            {audience === 'ALL_ACCOUNTS' && action === 'create' ? (
              <div className="rounded-lg border bg-muted/30 px-3 py-2">
                <EnrollmentChoice data-testid="enrollment-confirm-all" checked={confirmAll} onChange={(event) => setConfirmAll(event.target.checked)}
                  description={t('namespaceEnrollment.allAccountsHelp')}>
                  {t('namespaceEnrollment.allAccountsConfirm')}
                </EnrollmentChoice>
              </div>
            ) : null}
            {audience === 'EXTERNAL_SOURCES' ? (
              <fieldset className="min-w-0">
                <legend className="mb-1 text-sm font-semibold">{t('namespaceEnrollment.sources')}</legend>
                <p className="text-sm text-muted-foreground">{t(action === 'edit' ? 'namespaceEnrollment.editSourcesHelp' : 'namespaceEnrollment.sourcesHelp')}</p>
                {sourceIds.length >= MAX_RULE_SELECTION ? <p role="status" className="text-sm text-muted-foreground">{t('namespaceEnrollment.sourceLimit', { count: MAX_RULE_SELECTION })}</p> : null}
                {action === 'create' && sourceQuery.isPending ? <EnrollmentLoading /> : null}
                {action === 'create' && sourceQuery.error ? <EnrollmentError error={sourceQuery.error} onRetry={() => void sourceQuery.refetch()} /> : null}
                {sourceQuery.isSuccess && sourceItems.length === 0 ? <p className="mt-2 text-sm text-muted-foreground">{t('namespaceEnrollment.noSources')}</p> : null}
                {sourceItems.map((source) => {
                  const id = source.id
                  return id ? (
                    <EnrollmentChoice key={id} data-testid={'enrollment-source-' + id} checked={sourceIds.includes(id)}
                      disabled={!sourceIds.includes(id) && sourceIds.length >= MAX_RULE_SELECTION}
                      onChange={(event) => toggleSource(id, event.target.checked)}
                      description={t('namespaceEnrollment.sourceKind.' + source.kind, { defaultValue: t('namespaceEnrollment.unknown') }) + ' · ' + id}>
                      {source.label || id}
                    </EnrollmentChoice>
                  ) : null
                })}
              </fieldset>
            ) : null}
            <fieldset className="flex min-w-0 flex-col gap-2">
              <legend className="mb-1 text-sm font-semibold">{t('namespaceEnrollment.targets')}</legend>
              <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.targetsHelp')}</p>
              {targets.length >= MAX_RULE_SELECTION ? <p role="status" className="text-sm text-muted-foreground">{t('namespaceEnrollment.targetLimit', { count: MAX_RULE_SELECTION })}</p> : null}
              {targets.length > 0 ? (
                <div className="rounded-lg border px-3 py-2">
                  <p className="text-sm font-medium">{t('namespaceEnrollment.selectedTargets', { count: targets.length })}</p>
                  {targets.map((target) => (
                    <EnrollmentChoice key={target.id} data-testid={'enrollment-selected-target-' + target.id} checked
                      onChange={() => toggleTarget(target, false)} description={target.slug ? '@' + target.slug : undefined}>
                      {target.displayName || target.slug || target.id}
                    </EnrollmentChoice>
                  ))}
                </div>
              ) : null}
              <Label htmlFor={formId + '-target-search'}>{t('namespaceEnrollment.targetSearch')}</Label>
              <Input id={formId + '-target-search'} data-testid="enrollment-target-search" type="search"
                value={targetSearch} maxLength={100} onChange={(event) => { setTargetSearch(event.target.value); setTargetPage(0) }} />
              {targetQuery.isPending ? <EnrollmentLoading /> : null}
              {targetQuery.error ? <EnrollmentError error={targetQuery.error} onRetry={() => void targetQuery.refetch()} /> : null}
              {targetQuery.isSuccess && targetItems.length === 0 ? <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.noTargets')}</p> : null}
              {targetItems.map((target) => {
                const selected = targets.some((entry) => entry.id === target.id)
                return typeof target.id === 'number' ? (
                  <EnrollmentChoice key={target.id} data-testid={'enrollment-target-' + target.id} checked={selected}
                    disabled={!selected && targets.length >= MAX_RULE_SELECTION}
                    onChange={(event) => toggleTarget(target, event.target.checked)} description={target.slug ? '@' + target.slug : undefined}>
                    {target.displayName || target.slug || target.id}
                  </EnrollmentChoice>
                ) : null
              })}
              <Pagination page={targetPage} totalPages={Math.ceil((targetQuery.data?.total ?? 0) / ENROLLMENT_PAGE_SIZE)} onPageChange={setTargetPage} mobileCompact />
            </fieldset>
            <p className="text-sm text-muted-foreground">{t('namespaceEnrollment.fixedRole')}</p>
          </fieldset>
        ) : null}
        {policy && !configuring && !impact ? (
          <div className="rounded-lg border px-3 py-2 text-sm">
            <p className="font-medium">{t('namespaceEnrollment.ruleName', { id: policy.id })}</p>
            <p className="break-words text-muted-foreground">{(policy.targets ?? []).map((target) => target.displayName || target.slug || target.id).join(', ')}</p>
            <p className="text-muted-foreground">{t('namespaceEnrollment.audience.' + policy.audience, { defaultValue: t('namespaceEnrollment.unknown') })}</p>
          </div>
        ) : null}
        {impact ? (
          <section data-testid="enrollment-impact" className="flex flex-col gap-2 rounded-lg border px-4 py-3 text-sm">
            <h3 ref={reviewHeading} tabIndex={-1} className="font-semibold">{t('namespaceEnrollment.impact.title')}</h3>
            <dl className="grid grid-cols-[minmax(0,1fr)_auto] gap-x-3 gap-y-1">
              <dt>{t('namespaceEnrollment.impact.accounts')}</dt><dd className="tabular-nums">{impact.affectedAccounts ?? 0}</dd>
              <dt>{t('namespaceEnrollment.impact.grants')}</dt><dd className="tabular-nums">{impact.affectedGrants ?? 0}</dd>
              <dt>{t('namespaceEnrollment.impact.source')}</dt><dd>{t('namespaceEnrollment.accessSource.DEFAULT_ENROLLMENT')}</dd>
            </dl>
            <p>{t('namespaceEnrollment.impact.help')}</p>
            {impact.expiresAt ? <p className="text-muted-foreground">{t('namespaceEnrollment.expires', { time: formatLocalDateTime(impact.expiresAt, i18n.language) })}</p> : null}
          </section>
        ) : null}
        {changed || expired ? <p role="alert" className="text-sm text-destructive">{t(changed ? 'namespaceEnrollment.changed' : 'namespaceEnrollment.expired')}</p> : null}
        {error ? <EnrollmentError error={error} /> : null}
        <DialogFooter className="items-stretch sm:items-center sm:justify-end">
          <Button type="button" variant="outline" disabled={busy} onClick={onClose}>{t('dialog.cancel')}</Button>
          {impact && !changed ? (
            <Button type="button" variant="outline" disabled={busy} onClick={() => { setImpact(null); save.reset(); preview.reset() }}>
              {t(action === 'archive' ? 'namespaceEnrollment.actions.refreshImpact' : 'namespaceEnrollment.actions.backToChanges')}
            </Button>
          ) : null}
          <Button type="submit" variant={impact && action === 'archive' ? 'destructive' : 'default'} data-testid={primaryTestId}
            disabled={busy || changed || !canSubmit}>
            {busy ? t('dialog.processing') : t('namespaceEnrollment.actions.' + primaryText)}
          </Button>
        </DialogFooter>
      </form>
    </EnrollmentDialog>
  )
}
