import { useId } from 'react'
import { useTranslation } from 'react-i18next'
import type { GithubSyncRunQuery } from '@/api/client'
import { GithubSyncFilterSelect } from './github-sync-filter-select'
import { GithubSyncRunList } from './github-sync-run-list'
import { useGithubSyncRuns } from './use-github-sync-admin'

const RUN_KINDS = ['DISCOVERY', 'REPOSITORY_SYNC'] as const
const RUN_STATUSES = ['QUEUED', 'LEASED', 'RETRY_WAIT', 'PARTIAL', 'ACQUISITION_COMPLETE', 'FAILED'] as const

export function GithubSyncRunsSection({ visible, search, onChange }: {
  visible: boolean
  search: { runPage?: number; runKind?: GithubSyncRunQuery['kind']; runStatus?: GithubSyncRunQuery['status'] }
  onChange: (changes: { runPage?: number; runId?: string; runKind?: GithubSyncRunQuery['kind']; runStatus?: GithubSyncRunQuery['status'] }) => void
}) {
  const { t } = useTranslation()
  const filterId = useId()
  const page = search.runPage ?? 0
  const runs = useGithubSyncRuns(page, 20, visible, search.runKind, search.runStatus)
  return <div className="space-y-4">
    <div className="flex flex-wrap gap-3 rounded border p-3">
      <GithubSyncFilterSelect id={`${filterId}-kind`} triggerClassName="w-full min-w-40" analyticsId="github.run.kind" label={t('githubSync.runKind')} value={search.runKind} options={RUN_KINDS} labelKeyPrefix="codes" onChange={(runKind) => onChange({ runKind: runKind as GithubSyncRunQuery['kind'] || undefined, runPage: 0 })} />
      <GithubSyncFilterSelect id={`${filterId}-status`} triggerClassName="w-full min-w-40" analyticsId="github.run.status" label={t('githubSync.sourceState')} value={search.runStatus} options={RUN_STATUSES} labelKeyPrefix="codes" onChange={(runStatus) => onChange({ runStatus: runStatus as GithubSyncRunQuery['status'] || undefined, runPage: 0 })} />
    </div>
    <GithubSyncRunList data={runs.data} loading={runs.isLoading} error={runs.error}
      page={page} onPageChange={(runPage) => onChange({ runPage })} onSelectRun={(runId) => onChange({ runId })} />
  </div>
}