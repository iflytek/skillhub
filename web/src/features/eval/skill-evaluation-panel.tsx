import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import {
  AlertCircle,
  CheckCircle2,
  Clock,
  Database,
  Eye,
  FileCode2,
  Loader2,
  Play,
  RefreshCw,
  ShieldAlert,
  Sparkles,
  Square,
  Terminal,
  XCircle,
} from 'lucide-react'
import { ApiError } from '@/api/client'
import type { EvalDataset, EvalTask, SkillVersion } from '@/api/types'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { toast } from '@/shared/lib/toast'
import { cn } from '@/shared/lib/utils'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/shared/ui/select'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import { Textarea } from '@/shared/ui/textarea'
import {
  isActiveEvalTaskStatus,
  isEvalFeatureUnavailableError,
  useCancelEvalTask,
  useCreateCustomEvalDataset,
  useCreateEvalTask,
  useEvalDatasetSnapshot,
  useEvalDatasets,
  useEvalTaskLogs,
  useEvalTaskReport,
  useEvalTaskTrajectory,
  useEvalTasks,
  useGenerateAutoEvalDataset,
} from './use-eval-queries'

interface SkillEvaluationPanelProps {
  skillId: number
  skillSlug: string
  versions?: SkillVersion[]
  selectedVersion?: string
  canManageEval: boolean
  isAuthenticated: boolean
  onRequireLogin: () => void
}

function buildSampleDatasetTemplate(skillSlug: string): string {
  return JSON.stringify(
    {
      schemaVersion: 'v1',
      cases: [
        {
          caseId: 'case-1',
          input: `Demonstrate the core capability of ${skillSlug} and summarize the final output clearly.`,
          rule: {
            type: 'CONTAINS',
            expected: skillSlug,
            weight: 1.0,
          },
        },
      ],
    },
    null,
    2,
  )
}

function resolveDatasetBadgeLabel(dataset: EvalDataset): 'custom' | 'auto' {
  if (dataset.displayType === 'auto' || dataset.source === 'MODEL_GENERATED') {
    return 'auto'
  }
  return 'custom'
}

export function SkillEvaluationPanel({
  skillId,
  skillSlug,
  versions = [],
  selectedVersion,
  canManageEval,
  isAuthenticated,
  onRequireLogin,
}: SkillEvaluationPanelProps) {
  const { t, i18n } = useTranslation()

  const datasetsQuery = useEvalDatasets(skillId, skillId > 0)
  const tasksQuery = useEvalTasks(skillId, skillId > 0)

  const createCustomMutation = useCreateCustomEvalDataset(skillId)
  const generateAutoMutation = useGenerateAutoEvalDataset(skillId)
  const createTaskMutation = useCreateEvalTask(skillId)
  const cancelTaskMutation = useCancelEvalTask(skillId)

  const defaultVersion = selectedVersion ?? versions[0]?.version ?? ''

  // Dataset creation form state
  const [datasetCreateTab, setDatasetCreateTab] = useState('custom')
  const [customName, setCustomName] = useState('')
  const [customJson, setCustomJson] = useState('')
  const [autoName, setAutoName] = useState('')
  const [autoVersionOverride, setAutoVersionOverride] = useState('')
  const [autoCaseCount, setAutoCaseCount] = useState('3')

  // Task creation form state
  const [taskVersionOverride, setTaskVersionOverride] = useState('')
  const [taskDatasetMode, setTaskDatasetMode] = useState<'existing' | 'auto'>('existing')
  const [selectedDatasetId, setSelectedDatasetId] = useState('')
  const [taskAutoCaseCount, setTaskAutoCaseCount] = useState('3')
  const [taskRuntimeType, setTaskRuntimeType] = useState('opencode')
  const [taskTimeoutSeconds, setTaskTimeoutSeconds] = useState('900')

  // Snapshot & Task detail dialog state
  const [snapshotDataset, setSnapshotDataset] = useState<EvalDataset | null>(null)
  const [inspectedTaskId, setInspectedTaskId] = useState<number | null>(null)
  const [detailTab, setDetailTab] = useState('report')
  const [logOffset, setLogOffset] = useState(0)

  const effectiveAutoVersion = autoVersionOverride || defaultVersion
  const effectiveTaskVersion = taskVersionOverride || defaultVersion

  const frozenDatasets = (datasetsQuery.data ?? []).filter(
    (item) => item.frozen || item.status === 'FROZEN',
  )
  const effectiveDatasetId =
    selectedDatasetId || (frozenDatasets[0]?.id != null ? String(frozenDatasets[0].id) : '')

  const inspectedTask =
    (tasksQuery.data ?? []).find((task) => task.id === inspectedTaskId) ?? null
  const inspectedTaskActive = isActiveEvalTaskStatus(inspectedTask?.status)

  const snapshotQuery = useEvalDatasetSnapshot(
    snapshotDataset?.id ?? null,
    Boolean(snapshotDataset?.id),
  )
  const reportQuery = useEvalTaskReport(
    inspectedTaskId,
    Boolean(inspectedTaskId) && detailTab === 'report' && inspectedTask?.status === 'SUCCEEDED',
  )
  const logsQuery = useEvalTaskLogs(inspectedTaskId, {
    offset: logOffset,
    active: inspectedTaskActive,
    enabled: Boolean(inspectedTaskId) && detailTab === 'logs',
  })
  const trajectoryQuery = useEvalTaskTrajectory(
    inspectedTaskId,
    Boolean(inspectedTaskId) && detailTab === 'trajectory' && !inspectedTaskActive,
  )

  const firstError = datasetsQuery.error ?? tasksQuery.error
  const featureUnavailable =
    isEvalFeatureUnavailableError(datasetsQuery.error) ||
    isEvalFeatureUnavailableError(tasksQuery.error)
  const authRequiredError =
    firstError instanceof ApiError && [401, 403].includes(firstError.status) && !isAuthenticated

  const resolveTaskStatusMeta = (status?: string) => {
    const normalized = status ?? 'PENDING'
    const label = t(`skillEval.status.${normalized}`, { defaultValue: normalized })
    if (normalized === 'SUCCEEDED') {
      return {
        label,
        className: 'badge-soft badge-soft-green',
        icon: <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />,
      }
    }
    if (['FAILED', 'TIMEOUT'].includes(normalized)) {
      return {
        label,
        className: 'badge-soft bg-red-100 text-red-900 dark:bg-red-950/60 dark:text-red-300',
        icon: <XCircle className="h-3.5 w-3.5" aria-hidden="true" />,
      }
    }
    if (normalized === 'CANCELLED') {
      return {
        label,
        className: 'badge-soft bg-secondary text-muted-foreground',
        icon: <Square className="h-3 w-3" aria-hidden="true" />,
      }
    }
    if (['RUNNING', 'SCORING', 'PREPARING'].includes(normalized)) {
      return {
        label,
        className: 'badge-soft badge-soft-blue',
        icon: <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />,
      }
    }
    return {
      label,
      className: 'badge-soft bg-amber-100 text-amber-900 dark:bg-amber-950/60 dark:text-amber-300',
      icon: <Clock className="h-3.5 w-3.5" aria-hidden="true" />,
    }
  }

  const handleRefreshAll = () => {
    void datasetsQuery.refetch()
    void tasksQuery.refetch()
  }

  const handleSubmitCustomDataset = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (!customName.trim()) {
      toast.error(t('skillEval.datasetNameRequired'))
      return
    }
    if (!customJson.trim()) {
      toast.error(t('skillEval.datasetJsonRequired'))
      return
    }
    try {
      const created = await createCustomMutation.mutateAsync({
        name: customName.trim(),
        datasetJson: customJson.trim(),
      })
      setCustomName('')
      setCustomJson('')
      if (created.id != null) {
        setSelectedDatasetId(String(created.id))
      }
      toast.success(
        t('skillEval.datasetCreatedTitle'),
        t('skillEval.datasetCreatedDescription', {
          name: created.name ?? customName.trim(),
          count: created.caseCount ?? 0,
        }),
      )
    } catch (error) {
      toast.error(
        t('skillEval.datasetErrorTitle'),
        error instanceof Error ? error.message : undefined,
      )
    }
  }

  const handleSubmitAutoDataset = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (!autoName.trim()) {
      toast.error(t('skillEval.datasetNameRequired'))
      return
    }
    const parsedCount = Math.min(20, Math.max(1, Number.parseInt(autoCaseCount, 10) || 3))
    try {
      const created = await generateAutoMutation.mutateAsync({
        name: autoName.trim(),
        skillVersion: effectiveAutoVersion || undefined,
        caseCount: parsedCount,
      })
      setAutoName('')
      if (created.id != null) {
        setSelectedDatasetId(String(created.id))
      }
      toast.success(
        t('skillEval.datasetCreatedTitle'),
        t('skillEval.datasetCreatedDescription', {
          name: created.name ?? autoName.trim(),
          count: created.caseCount ?? parsedCount,
        }),
      )
    } catch (error) {
      toast.error(
        t('skillEval.datasetErrorTitle'),
        error instanceof Error ? error.message : undefined,
      )
    }
  }

  const handleSubmitCreateTask = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const timeoutSeconds = Math.min(1800, Math.max(30, Number.parseInt(taskTimeoutSeconds, 10) || 900))
    if (taskDatasetMode === 'existing' && !effectiveDatasetId) {
      toast.error(t('skillEval.taskDatasetRequired'))
      return
    }
    try {
      const created = await createTaskMutation.mutateAsync({
        skillVersion: effectiveTaskVersion || undefined,
        datasetId: taskDatasetMode === 'existing' ? Number(effectiveDatasetId) : undefined,
        autoGenerateDataset: taskDatasetMode === 'auto' ? true : undefined,
        autoCaseCount:
          taskDatasetMode === 'auto'
            ? Math.min(20, Math.max(1, Number.parseInt(taskAutoCaseCount, 10) || 3))
            : undefined,
        runtimeType: taskRuntimeType,
        timeoutSeconds,
      })
      toast.success(
        t('skillEval.taskCreatedTitle'),
        t('skillEval.taskCreatedDescription', { id: created.id ?? 0 }),
      )
    } catch (error) {
      toast.error(
        t('skillEval.taskCreateErrorTitle'),
        error instanceof Error ? error.message : undefined,
      )
    }
  }

  const handleCancelTask = async (task: EvalTask) => {
    if (task.id == null) {
      return
    }
    try {
      await cancelTaskMutation.mutateAsync(task.id)
      toast.success(t('skillEval.taskCancelledTitle'))
    } catch (error) {
      toast.error(
        t('skillEval.taskCancelErrorTitle'),
        error instanceof Error ? error.message : undefined,
      )
    }
  }

  const handleOpenTaskDetail = (task: EvalTask) => {
    if (task.id == null) {
      return
    }
    setInspectedTaskId(task.id)
    setLogOffset(0)
    setDetailTab(task.status === 'SUCCEEDED' ? 'report' : 'logs')
  }

  if (featureUnavailable) {
    return (
      <Card className="p-8 space-y-3">
        <div className="flex items-center gap-2 text-foreground">
          <ShieldAlert className="h-5 w-5 text-muted-foreground" aria-hidden="true" />
          <h3 className="text-base font-semibold font-heading">{t('skillEval.unavailableTitle')}</h3>
        </div>
        <p className="text-sm leading-6 text-muted-foreground">
          {t('skillEval.unavailableDescription')}
        </p>
      </Card>
    )
  }

  if (authRequiredError) {
    return (
      <Card className="p-8 space-y-4">
        <div className="space-y-1">
          <h3 className="text-base font-semibold font-heading text-foreground">
            {t('skillEval.loginRequiredTitle')}
          </h3>
          <p className="text-sm text-muted-foreground">{t('skillEval.loginRequiredDescription')}</p>
        </div>
        <div>
          <Button type="button" onClick={onRequireLogin}>
            {t('nav.login')}
          </Button>
        </div>
      </Card>
    )
  }

  return (
    <div className="space-y-6">
      {/* Header card */}
      <Card className="p-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
          <div className="space-y-1">
            <h2 className="text-lg font-semibold font-heading text-foreground">
              {t('skillEval.title')}
            </h2>
            <p className="text-sm text-muted-foreground">{t('skillEval.subtitle')}</p>
          </div>
          <Button
            type="button"
            variant="outline"
            size="sm"
            className="gap-2 self-start sm:self-auto"
            onClick={handleRefreshAll}
            disabled={datasetsQuery.isFetching || tasksQuery.isFetching}
          >
            <RefreshCw
              className={cn(
                'h-3.5 w-3.5',
                (datasetsQuery.isFetching || tasksQuery.isFetching) && 'animate-spin',
              )}
              aria-hidden="true"
            />
            {t('skillEval.refresh')}
          </Button>
        </div>
        {!canManageEval && (
          <p className="mt-4 rounded-xl border border-border/60 bg-secondary/30 px-4 py-2.5 text-sm text-muted-foreground">
            {t('skillEval.readOnlyNotice')}
          </p>
        )}
      </Card>

      {/* Datasets section */}
      <Card className="p-6 space-y-5">
        <div className="space-y-1">
          <div className="flex items-center gap-2">
            <Database className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
            <h3 className="text-base font-semibold font-heading text-foreground">
              {t('skillEval.datasetsTitle')}
            </h3>
          </div>
          <p className="text-sm text-muted-foreground">{t('skillEval.datasetsSubtitle')}</p>
        </div>

        {datasetsQuery.isLoading ? (
          <p role="status" className="text-sm text-muted-foreground">
            {t('skillEval.datasetsLoading')}
          </p>
        ) : datasetsQuery.error ? (
          <div role="alert" className="flex items-center gap-2 rounded-xl border border-destructive/30 bg-destructive/5 p-4 text-sm text-foreground">
            <AlertCircle className="h-4 w-4 shrink-0 text-destructive" aria-hidden="true" />
            <span>
              {datasetsQuery.error instanceof Error
                ? datasetsQuery.error.message
                : t('skillEval.datasetsLoadError')}
            </span>
          </div>
        ) : (datasetsQuery.data?.length ?? 0) === 0 ? (
          <div className="rounded-xl border border-border/60 bg-secondary/20 p-5 text-sm text-muted-foreground">
            {t('skillEval.datasetsEmpty')}
          </div>
        ) : (
          <div className="divide-y divide-border/50 rounded-xl border border-border/60">
            {datasetsQuery.data!.map((dataset) => {
              const sourceType = resolveDatasetBadgeLabel(dataset)
              const isFrozen = Boolean(dataset.frozen || dataset.status === 'FROZEN')
              return (
                <div
                  key={dataset.id}
                  className="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between"
                >
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-medium text-foreground break-all">{dataset.name}</span>
                      <span
                        className={cn(
                          'badge-soft font-mono',
                          sourceType === 'auto' ? 'badge-soft-blue' : 'bg-secondary text-secondary-foreground',
                        )}
                      >
                        {sourceType === 'auto' ? t('skillEval.sourceAuto') : t('skillEval.sourceCustom')}
                      </span>
                      <span
                        className={cn(
                          'badge-soft',
                          isFrozen ? 'badge-soft-green' : 'bg-secondary text-muted-foreground',
                        )}
                      >
                        {isFrozen ? t('skillEval.frozenBadge') : t('skillEval.draftBadge')}
                      </span>
                    </div>
                    <div className="flex flex-wrap items-center gap-3 text-xs text-muted-foreground">
                      <span>{t('skillEval.caseCountValue', { count: dataset.caseCount ?? 0 })}</span>
                      {dataset.schemaVersion ? (
                        <span className="font-mono">Schema {dataset.schemaVersion}</span>
                      ) : null}
                      {dataset.createdAt ? (
                        <span>{formatLocalDateTime(dataset.createdAt, i18n.language)}</span>
                      ) : null}
                    </div>
                  </div>
                  {isFrozen && dataset.id != null && (
                    <Button
                      type="button"
                      variant="outline"
                      size="sm"
                      data-analytics-id="eval.dataset.snapshot.open"
                      className="gap-1.5 self-start sm:self-auto"
                      onClick={() => setSnapshotDataset(dataset)}
                    >
                      <Eye className="h-3.5 w-3.5" aria-hidden="true" />
                      {t('skillEval.viewSnapshot')}
                    </Button>
                  )}
                </div>
              )
            })}
          </div>
        )}

        {canManageEval && (
          <div className="rounded-xl border border-border/60 bg-secondary/15 p-5 space-y-4">
            <div className="text-sm font-semibold font-heading text-foreground">
              {t('skillEval.createDatasetTitle')}
            </div>

            <Tabs value={datasetCreateTab} onValueChange={setDatasetCreateTab}>
              <TabsList className="max-w-full flex-wrap h-auto">
                <TabsTrigger value="custom">{t('skillEval.modeCustomTab')}</TabsTrigger>
                <TabsTrigger value="auto">{t('skillEval.modeAutoTab')}</TabsTrigger>
              </TabsList>

              <TabsContent value="custom" className="mt-4">
                <form
                  data-analytics-id="eval.dataset.custom.submit"
                  className="space-y-4"
                  onSubmit={(event) => void handleSubmitCustomDataset(event)}
                >
                  <div className="space-y-2">
                    <Label htmlFor="eval-custom-dataset-name">{t('skillEval.datasetNameLabel')}</Label>
                    <Input
                      id="eval-custom-dataset-name"
                      value={customName}
                      onChange={(event) => setCustomName(event.target.value)}
                      placeholder={t('skillEval.datasetNamePlaceholder')}
                      maxLength={128}
                    />
                  </div>
                  <div className="space-y-2">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <Label htmlFor="eval-custom-dataset-json">{t('skillEval.datasetJsonLabel')}</Label>
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        data-analytics-id="eval.dataset.template.fill"
                        className="h-7 px-2.5 text-xs"
                        onClick={() => setCustomJson(buildSampleDatasetTemplate(skillSlug))}
                      >
                        <FileCode2 className="mr-1.5 h-3.5 w-3.5" aria-hidden="true" />
                        {t('skillEval.fillSampleTemplate')}
                      </Button>
                    </div>
                    <Textarea
                      id="eval-custom-dataset-json"
                      value={customJson}
                      onChange={(event) => setCustomJson(event.target.value)}
                      rows={7}
                      className="font-mono text-xs"
                      placeholder={buildSampleDatasetTemplate(skillSlug)}
                    />
                  </div>
                  <Button type="submit" size="sm" disabled={createCustomMutation.isPending}>
                    {createCustomMutation.isPending
                      ? t('skillEval.submittingCustomDataset')
                      : t('skillEval.submitCustomDataset')}
                  </Button>
                </form>
              </TabsContent>

              <TabsContent value="auto" className="mt-4">
                <form
                  data-analytics-id="eval.dataset.auto.submit"
                  className="space-y-4"
                  onSubmit={(event) => void handleSubmitAutoDataset(event)}
                >
                  <div className="grid gap-4 sm:grid-cols-3">
                    <div className="space-y-2">
                      <Label htmlFor="eval-auto-dataset-name">{t('skillEval.datasetNameLabel')}</Label>
                      <Input
                        id="eval-auto-dataset-name"
                        value={autoName}
                        onChange={(event) => setAutoName(event.target.value)}
                        placeholder={t('skillEval.datasetNamePlaceholder')}
                        maxLength={128}
                      />
                    </div>
                    <div className="space-y-2">
                      <Label htmlFor="eval-auto-dataset-version">{t('skillEval.datasetVersionLabel')}</Label>
                      {versions.length > 0 ? (
                        <Select value={effectiveAutoVersion} onValueChange={setAutoVersionOverride}>
                          <SelectTrigger id="eval-auto-dataset-version">
                            <SelectValue />
                          </SelectTrigger>
                          <SelectContent>
                            {versions.map((ver) => (
                              <SelectItem key={ver.id} value={ver.version}>
                                v{ver.version}
                              </SelectItem>
                            ))}
                          </SelectContent>
                        </Select>
                      ) : (
                        <Input
                          id="eval-auto-dataset-version"
                          value={effectiveAutoVersion}
                          onChange={(event) => setAutoVersionOverride(event.target.value)}
                        />
                      )}
                    </div>
                    <div className="space-y-2">
                      <Label htmlFor="eval-auto-case-count">{t('skillEval.datasetCaseCountLabel')}</Label>
                      <Input
                        id="eval-auto-case-count"
                        type="number"
                        min={1}
                        max={20}
                        value={autoCaseCount}
                        onChange={(event) => setAutoCaseCount(event.target.value)}
                      />
                    </div>
                  </div>
                  <Button type="submit" size="sm" className="gap-1.5" disabled={generateAutoMutation.isPending}>
                    <Sparkles className="h-3.5 w-3.5" aria-hidden="true" />
                    {generateAutoMutation.isPending
                      ? t('skillEval.submittingAutoDataset')
                      : t('skillEval.submitAutoDataset')}
                  </Button>
                </form>
              </TabsContent>
            </Tabs>
          </div>
        )}
      </Card>

      {/* Tasks section */}
      <Card className="p-6 space-y-5">
        <div className="space-y-1">
          <div className="flex items-center gap-2">
            <Terminal className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
            <h3 className="text-base font-semibold font-heading text-foreground">
              {t('skillEval.tasksTitle')}
            </h3>
          </div>
          <p className="text-sm text-muted-foreground">{t('skillEval.tasksSubtitle')}</p>
        </div>

        {canManageEval && (
          <form
            data-analytics-id="eval.task.create.submit"
            className="rounded-xl border border-border/60 bg-secondary/15 p-5 space-y-4"
            onSubmit={(event) => void handleSubmitCreateTask(event)}
          >
            <div className="text-sm font-semibold font-heading text-foreground">
              {t('skillEval.createTaskTitle')}
            </div>

            <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
              <div className="space-y-2">
                <Label htmlFor="eval-task-version">{t('skillEval.taskVersionLabel')}</Label>
                {versions.length > 0 ? (
                  <Select value={effectiveTaskVersion} onValueChange={setTaskVersionOverride}>
                    <SelectTrigger id="eval-task-version">
                      <SelectValue />
                    </SelectTrigger>
                    <SelectContent>
                      {versions.map((ver) => (
                        <SelectItem key={ver.id} value={ver.version}>
                          v{ver.version}
                        </SelectItem>
                      ))}
                    </SelectContent>
                  </Select>
                ) : (
                  <Input
                    id="eval-task-version"
                    value={effectiveTaskVersion}
                    onChange={(event) => setTaskVersionOverride(event.target.value)}
                  />
                )}
              </div>

              <div className="space-y-2">
                <Label htmlFor="eval-task-dataset-mode">{t('skillEval.taskDatasetModeLabel')}</Label>
                <Select
                  value={taskDatasetMode}
                  onValueChange={(val) => setTaskDatasetMode(val as 'existing' | 'auto')}
                >
                  <SelectTrigger id="eval-task-dataset-mode">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem value="existing">{t('skillEval.taskDatasetExisting')}</SelectItem>
                    <SelectItem value="auto">{t('skillEval.taskDatasetAuto')}</SelectItem>
                  </SelectContent>
                </Select>
              </div>

              <div className="space-y-2">
                <Label htmlFor="eval-task-runtime">{t('skillEval.taskRuntimeLabel')}</Label>
                <Select value={taskRuntimeType} onValueChange={setTaskRuntimeType}>
                  <SelectTrigger id="eval-task-runtime">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem value="opencode">{t('skillEval.runtimeOpencode')}</SelectItem>
                    <SelectItem value="recorded">{t('skillEval.runtimeRecorded')}</SelectItem>
                  </SelectContent>
                </Select>
              </div>

              <div className="space-y-2">
                <Label htmlFor="eval-task-timeout">{t('skillEval.taskTimeoutLabel')}</Label>
                <Input
                  id="eval-task-timeout"
                  type="number"
                  min={30}
                  max={1800}
                  value={taskTimeoutSeconds}
                  onChange={(event) => setTaskTimeoutSeconds(event.target.value)}
                />
              </div>
            </div>

            {taskDatasetMode === 'existing' ? (
              <div className="space-y-2">
                <Label htmlFor="eval-task-dataset-select">{t('skillEval.taskDatasetSelectLabel')}</Label>
                <Select
                  value={effectiveDatasetId}
                  onValueChange={setSelectedDatasetId}
                  disabled={frozenDatasets.length === 0}
                >
                  <SelectTrigger id="eval-task-dataset-select">
                    <SelectValue placeholder={t('skillEval.taskDatasetSelectPlaceholder')} />
                  </SelectTrigger>
                  <SelectContent>
                    {frozenDatasets.map((ds) => (
                      <SelectItem key={ds.id} value={String(ds.id)}>
                        {ds.name} ({resolveDatasetBadgeLabel(ds)} · {ds.caseCount ?? 0})
                      </SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </div>
            ) : (
              <div className="max-w-xs space-y-2">
                <Label htmlFor="eval-task-auto-cases">{t('skillEval.taskAutoCaseCountLabel')}</Label>
                <Input
                  id="eval-task-auto-cases"
                  type="number"
                  min={1}
                  max={20}
                  value={taskAutoCaseCount}
                  onChange={(event) => setTaskAutoCaseCount(event.target.value)}
                />
              </div>
            )}

            <Button
              type="submit"
              size="sm"
              className="gap-1.5"
              disabled={
                createTaskMutation.isPending ||
                (taskDatasetMode === 'existing' && frozenDatasets.length === 0)
              }
            >
              <Play className="h-3.5 w-3.5" aria-hidden="true" />
              {createTaskMutation.isPending
                ? t('skillEval.submittingCreateTask')
                : t('skillEval.submitCreateTask')}
            </Button>
          </form>
        )}

        {tasksQuery.isLoading ? (
          <p role="status" className="text-sm text-muted-foreground">
            {t('skillEval.tasksLoading')}
          </p>
        ) : tasksQuery.error ? (
          <div role="alert" className="flex items-center gap-2 rounded-xl border border-destructive/30 bg-destructive/5 p-4 text-sm text-foreground">
            <AlertCircle className="h-4 w-4 shrink-0 text-destructive" aria-hidden="true" />
            <span>
              {tasksQuery.error instanceof Error
                ? tasksQuery.error.message
                : t('skillEval.tasksLoadError')}
            </span>
          </div>
        ) : (tasksQuery.data?.length ?? 0) === 0 ? (
          <div className="rounded-xl border border-border/60 bg-secondary/20 p-5 text-sm text-muted-foreground">
            {t('skillEval.tasksEmpty')}
          </div>
        ) : (
          <div className="divide-y divide-border/50 rounded-xl border border-border/60">
            {tasksQuery.data!.map((task) => {
              const statusMeta = resolveTaskStatusMeta(task.status)
              const active = isActiveEvalTaskStatus(task.status)
              return (
                <div
                  key={task.id}
                  className="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between"
                >
                  <div className="min-w-0 space-y-1.5">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-mono text-sm font-semibold text-foreground">
                        {t('skillEval.taskIdLabel', { id: task.id })}
                      </span>
                      <span className={cn('inline-flex items-center gap-1.5', statusMeta.className)}>
                        {statusMeta.icon}
                        <span>{statusMeta.label}</span>
                      </span>
                      {task.skillVersion ? (
                        <span className="rounded-full bg-primary/10 px-2.5 py-0.5 font-mono text-xs text-primary">
                          v{task.skillVersion}
                        </span>
                      ) : null}
                      {task.runtimeType ? (
                        <span className="rounded-full border border-border/60 px-2.5 py-0.5 font-mono text-xs text-muted-foreground">
                          {task.runtimeType}
                        </span>
                      ) : null}
                    </div>

                    <div className="flex flex-wrap items-center gap-3 text-xs text-muted-foreground">
                      {task.datasetId != null ? (
                        <span>{t('skillEval.taskDatasetRef', { id: task.datasetId })}</span>
                      ) : null}
                      {task.timeoutSeconds != null ? (
                        <span>{t('skillEval.taskTimeoutValue', { seconds: task.timeoutSeconds })}</span>
                      ) : null}
                      {task.createdAt ? (
                        <span>{formatLocalDateTime(task.createdAt, i18n.language)}</span>
                      ) : null}
                    </div>

                    {task.statusReason ? (
                      <p className="text-xs text-muted-foreground break-words">{task.statusReason}</p>
                    ) : null}
                  </div>

                  <div className="flex flex-wrap items-center gap-2 self-start sm:self-auto">
                    {active && canManageEval && (
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        data-analytics-id="eval.task.cancel.request"
                        disabled={cancelTaskMutation.isPending}
                        onClick={() => void handleCancelTask(task)}
                      >
                        {cancelTaskMutation.isPending
                          ? t('skillEval.cancellingTask')
                          : t('skillEval.cancelTask')}
                      </Button>
                    )}
                    <Button
                      type="button"
                      variant="outline"
                      size="sm"
                      data-analytics-id="eval.task.detail.open"
                      onClick={() => handleOpenTaskDetail(task)}
                    >
                      {t('skillEval.inspectTask')}
                    </Button>
                  </div>
                </div>
              )
            })}
          </div>
        )}
      </Card>

      {/* Dataset Snapshot Dialog */}
      <Dialog
        open={Boolean(snapshotDataset)}
        onOpenChange={(open) => {
          if (!open) setSnapshotDataset(null)
        }}
      >
        <DialogContent
          closeAnalyticsId="eval.dataset.snapshot.close"
          className="w-[min(calc(100vw-2rem),48rem)] max-h-[calc(100vh-2rem)]"
        >
          <DialogHeader>
            <DialogTitle>
              {t('skillEval.snapshotDialogTitle', { name: snapshotDataset?.name ?? '' })}
            </DialogTitle>
            <DialogDescription>
              {t('skillEval.snapshotDialogDescription', {
                schemaVersion: snapshotQuery.data?.snapshot?.schemaVersion ?? snapshotDataset?.schemaVersion ?? 'v1',
                count:
                  snapshotQuery.data?.snapshot?.cases?.length ??
                  snapshotDataset?.caseCount ??
                  0,
              })}
            </DialogDescription>
          </DialogHeader>

          {snapshotQuery.isLoading ? (
            <p role="status" className="py-6 text-sm text-muted-foreground">
              {t('skillEval.snapshotLoading')}
            </p>
          ) : snapshotQuery.error ? (
            <p role="alert" className="py-6 text-sm text-destructive">
              {snapshotQuery.error instanceof Error
                ? snapshotQuery.error.message
                : t('skillEval.snapshotLoadError')}
            </p>
          ) : (
            <div className="space-y-3">
              {(snapshotQuery.data?.snapshot?.cases ?? []).map((item, idx) => (
                <div
                  key={item.caseId ?? idx}
                  className="rounded-xl border border-border/60 bg-secondary/20 p-4 space-y-2.5"
                >
                  <div className="flex flex-wrap items-center gap-2 text-xs">
                    <span className="font-mono font-semibold text-foreground">
                      {item.caseId ?? `#${idx + 1}`}
                    </span>
                    {item.rule?.type ? (
                      <span className="badge-soft bg-secondary text-secondary-foreground font-mono">
                        {t('skillEval.ruleLabel', { type: item.rule.type })}
                      </span>
                    ) : null}
                    {item.rule?.weight != null ? (
                      <span className="text-muted-foreground">
                        {t('skillEval.weightLabel', { weight: item.rule.weight })}
                      </span>
                    ) : null}
                    {item.rule?.field ? (
                      <span className="font-mono text-muted-foreground">
                        {t('skillEval.fieldLabel', { field: item.rule.field })}
                      </span>
                    ) : null}
                  </div>
                  <div className="space-y-1">
                    <div className="text-xs font-medium text-muted-foreground">
                      {t('skillEval.inputLabel')}
                    </div>
                    <pre className="whitespace-pre-wrap break-words rounded-lg bg-background p-3 font-mono text-xs text-foreground">
                      {item.input}
                    </pre>
                  </div>
                  <div className="space-y-1">
                    <div className="text-xs font-medium text-muted-foreground">
                      {t('skillEval.expectedLabel')}
                    </div>
                    <pre className="whitespace-pre-wrap break-words rounded-lg bg-background p-3 font-mono text-xs text-foreground">
                      {item.rule?.expected}
                    </pre>
                  </div>
                </div>
              ))}
            </div>
          )}
        </DialogContent>
      </Dialog>

      {/* Task Report & Execution Logs Dialog */}
      <Dialog
        open={inspectedTaskId != null}
        onOpenChange={(open) => {
          if (!open) setInspectedTaskId(null)
        }}
      >
        <DialogContent
          closeAnalyticsId="eval.task.detail.close"
          className="w-[min(calc(100vw-2rem),54rem)] max-h-[calc(100vh-2rem)]"
        >
          <DialogHeader>
            <DialogTitle>
              {t('skillEval.detailDialogTitle', { id: inspectedTaskId ?? 0 })}
            </DialogTitle>
            <DialogDescription>
              {t('skillEval.detailDialogDescription', {
                version: inspectedTask?.skillVersion ?? '—',
                runtime: inspectedTask?.runtimeType ?? '—',
              })}
            </DialogDescription>
          </DialogHeader>

          <Tabs value={detailTab} onValueChange={setDetailTab}>
            <TabsList className="max-w-full flex-wrap h-auto">
              <TabsTrigger value="report">{t('skillEval.detailTabReport')}</TabsTrigger>
              <TabsTrigger value="logs">{t('skillEval.detailTabLogs')}</TabsTrigger>
              <TabsTrigger value="trajectory">{t('skillEval.detailTabTrajectory')}</TabsTrigger>
            </TabsList>

            <TabsContent value="report" className="mt-4 space-y-4">
              {inspectedTaskActive ? (
                <p role="status" className="py-6 text-sm text-muted-foreground">
                  {t('skillEval.reportPending')}
                </p>
              ) : inspectedTask?.status !== 'SUCCEEDED' ? (
                <div className="rounded-xl border border-border/60 bg-secondary/20 p-4 space-y-1 text-sm">
                  <p className="font-medium text-foreground">{t('skillEval.reportNotAvailable')}</p>
                  {inspectedTask?.statusReason ? (
                    <p className="text-muted-foreground">{inspectedTask.statusReason}</p>
                  ) : null}
                </div>
              ) : reportQuery.isLoading ? (
                <p role="status" className="py-6 text-sm text-muted-foreground">
                  {t('skillEval.reportLoading')}
                </p>
              ) : reportQuery.data ? (
                <div className="space-y-4">
                  <div className="grid gap-3 sm:grid-cols-2">
                    <div className="rounded-xl border border-border/60 bg-secondary/20 p-4">
                      <div className="text-xs uppercase tracking-[0.14em] text-muted-foreground">
                        {t('skillEval.overallScoreLabel')}
                      </div>
                      <div className="mt-1.5 text-2xl font-bold font-heading text-foreground">
                        {((reportQuery.data.overallScore ?? 0) * 100).toFixed(1)}%
                      </div>
                    </div>
                    <div className="rounded-xl border border-border/60 bg-secondary/20 p-4">
                      <div className="text-xs uppercase tracking-[0.14em] text-muted-foreground">
                        {t('skillEval.passRateLabel')}
                      </div>
                      <div className="mt-1.5 text-2xl font-bold font-heading text-foreground">
                        {((reportQuery.data.passRate ?? 0) * 100).toFixed(1)}%
                        <span className="ml-2 text-xs font-normal text-muted-foreground">
                          ({t('skillEval.passedCasesValue', {
                            passed: reportQuery.data.passedCount ?? 0,
                            total: reportQuery.data.totalCount ?? 0,
                          })})
                        </span>
                      </div>
                    </div>
                  </div>

                  <div className="space-y-3">
                    {(reportQuery.data.caseResults ?? []).map((caseItem, idx) => (
                      <div
                        key={caseItem.caseId ?? idx}
                        className="rounded-xl border border-border/60 bg-secondary/15 p-4 space-y-2.5"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex items-center gap-2">
                            <span className="font-mono text-xs font-semibold text-foreground">
                              {caseItem.caseId ?? `#${idx + 1}`}
                            </span>
                            <span
                              className={cn(
                                'badge-soft inline-flex items-center gap-1',
                                caseItem.passed
                                  ? 'badge-soft-green'
                                  : 'bg-red-100 text-red-900 dark:bg-red-950/60 dark:text-red-300',
                              )}
                            >
                              {caseItem.passed ? (
                                <CheckCircle2 className="h-3 w-3" aria-hidden="true" />
                              ) : (
                                <XCircle className="h-3 w-3" aria-hidden="true" />
                              )}
                              {caseItem.passed
                                ? t('skillEval.casePassed')
                                : t('skillEval.caseFailed')}
                            </span>
                          </div>
                          <span className="font-mono text-xs text-muted-foreground">
                            {t('skillEval.caseScoreValue', {
                              score: (caseItem.score ?? 0).toFixed(2),
                            })}
                          </span>
                        </div>

                        {caseItem.input ? (
                          <div className="space-y-1">
                            <div className="text-xs font-medium text-muted-foreground">
                              {t('skillEval.inputLabel')}
                            </div>
                            <pre className="whitespace-pre-wrap break-words rounded-lg bg-background p-2.5 font-mono text-xs text-foreground">
                              {caseItem.input}
                            </pre>
                          </div>
                        ) : null}

                        <div className="grid gap-2.5 sm:grid-cols-2">
                          <div className="space-y-1">
                            <div className="text-xs font-medium text-muted-foreground">
                              {t('skillEval.expectedLabel')}
                            </div>
                            <pre className="whitespace-pre-wrap break-words rounded-lg bg-background p-2.5 font-mono text-xs text-foreground">
                              {caseItem.expected ?? ''}
                            </pre>
                          </div>
                          <div className="space-y-1">
                            <div className="text-xs font-medium text-muted-foreground">
                              {t('skillEval.actualLabel')}
                            </div>
                            <pre className="whitespace-pre-wrap break-words rounded-lg bg-background p-2.5 font-mono text-xs text-foreground">
                              {caseItem.actual ?? ''}
                            </pre>
                          </div>
                        </div>

                        {caseItem.reason ? (
                          <p className="text-xs text-muted-foreground">
                            <span className="font-medium text-foreground">
                              {t('skillEval.reasonLabel')}:{' '}
                            </span>
                            {caseItem.reason}
                          </p>
                        ) : null}
                      </div>
                    ))}
                  </div>
                </div>
              ) : (
                <p className="py-6 text-sm text-muted-foreground">
                  {t('skillEval.reportNotAvailable')}
                </p>
              )}
            </TabsContent>

            <TabsContent value="logs" className="mt-4 space-y-3">
              {logsQuery.isLoading ? (
                <p role="status" className="py-6 text-sm text-muted-foreground">
                  {t('skillEval.logsLoading')}
                </p>
              ) : (
                <>
                  <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
                    <span>
                      {t('skillEval.logsOffsetInfo', {
                        offset: logsQuery.data?.offset ?? logOffset,
                        nextOffset: logsQuery.data?.nextOffset ?? logOffset,
                      })}{' '}
                      ·{' '}
                      {logsQuery.data?.eof && !inspectedTaskActive
                        ? t('skillEval.logsComplete')
                        : t('skillEval.logsStreaming')}
                    </span>
                    <div className="flex items-center gap-2">
                      {logOffset > 0 && (
                        <Button
                          type="button"
                          variant="outline"
                          size="sm"
                          onClick={() => setLogOffset(0)}
                        >
                          {t('skillEval.logsResetStart')}
                        </Button>
                      )}
                      {logsQuery.data &&
                        !logsQuery.data.eof &&
                        (logsQuery.data.nextOffset ?? 0) > logOffset && (
                          <Button
                            type="button"
                            variant="outline"
                            size="sm"
                            onClick={() => setLogOffset(logsQuery.data?.nextOffset ?? 0)}
                          >
                            {t('skillEval.logsLoadMore')}
                          </Button>
                        )}
                    </div>
                  </div>
                  <pre className="code-block max-h-96 overflow-auto whitespace-pre-wrap break-words p-4 font-mono text-xs leading-5">
                    {logsQuery.data?.content || t('skillEval.logsEmpty')}
                  </pre>
                </>
              )}
            </TabsContent>

            <TabsContent value="trajectory" className="mt-4 space-y-3">
              {inspectedTaskActive ? (
                <p role="status" className="py-6 text-sm text-muted-foreground">
                  {t('skillEval.trajectoryPending')}
                </p>
              ) : trajectoryQuery.isLoading ? (
                <p role="status" className="py-6 text-sm text-muted-foreground">
                  {t('skillEval.trajectoryLoading')}
                </p>
              ) : trajectoryQuery.data?.trajectory ? (
                <pre className="code-block max-h-96 overflow-auto whitespace-pre-wrap break-words p-4 font-mono text-xs leading-5">
                  {JSON.stringify(trajectoryQuery.data.trajectory, null, 2)}
                </pre>
              ) : (
                <p className="py-6 text-sm text-muted-foreground">
                  {t('skillEval.trajectoryNotAvailable')}
                </p>
              )}
            </TabsContent>
          </Tabs>
        </DialogContent>
      </Dialog>
    </div>
  )
}
