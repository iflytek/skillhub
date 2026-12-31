import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ApiError, evalApi } from '@/api/client'
import type {
  CreateCustomEvalDatasetInput,
  CreateEvalTaskInput,
  EvalTask,
  GenerateAutoEvalDatasetInput,
} from '@/api/types'

const ACTIVE_TASK_STATUSES = new Set([
  'PENDING',
  'PREPARING',
  'QUEUED',
  'RUNNING',
  'SCORING',
])

const DEFAULT_LOG_SLICE_BYTES = 65_536

export function isActiveEvalTaskStatus(status?: string): boolean {
  return Boolean(status && ACTIVE_TASK_STATUSES.has(status))
}

export function isEvalFeatureUnavailableError(error: unknown): boolean {
  return error instanceof ApiError && error.status === 404
}

function shouldRetryEvalQuery(failureCount: number, error: unknown): boolean {
  if (error instanceof ApiError && [400, 401, 403, 404].includes(error.status)) {
    return false
  }
  return failureCount < 1
}

export const evalKeys = {
  all: ['eval'] as const,
  datasets: (skillId: number) => ['eval', 'datasets', skillId] as const,
  datasetSnapshot: (datasetId: number) => ['eval', 'dataset-snapshot', datasetId] as const,
  tasks: (skillId: number) => ['eval', 'tasks', skillId] as const,
  taskDetail: (taskId: number) => ['eval', 'task', taskId] as const,
  taskLogs: (taskId: number, offset: number, maxBytes: number) =>
    ['eval', 'task-logs', taskId, offset, maxBytes] as const,
  taskReport: (taskId: number) => ['eval', 'task-report', taskId] as const,
  taskTrajectory: (taskId: number) => ['eval', 'task-trajectory', taskId] as const,
}

export function useEvalDatasets(skillId: number, enabled = true) {
  return useQuery({
    queryKey: evalKeys.datasets(skillId),
    queryFn: ({ signal }) => evalApi.listDatasets(skillId, signal),
    enabled: enabled && skillId > 0,
    retry: shouldRetryEvalQuery,
    meta: { skipGlobalErrorHandler: true },
  })
}

export function useEvalDatasetSnapshot(datasetId: number | null, enabled = true) {
  return useQuery({
    queryKey: evalKeys.datasetSnapshot(datasetId ?? 0),
    queryFn: ({ signal }) => evalApi.getDatasetSnapshot(datasetId!, signal),
    enabled: enabled && Boolean(datasetId && datasetId > 0),
    retry: shouldRetryEvalQuery,
    meta: { skipGlobalErrorHandler: true },
  })
}

export function useEvalTasks(skillId: number, enabled = true) {
  return useQuery({
    queryKey: evalKeys.tasks(skillId),
    queryFn: ({ signal }) => evalApi.listTasks(skillId, signal),
    enabled: enabled && skillId > 0,
    retry: shouldRetryEvalQuery,
    meta: { skipGlobalErrorHandler: true },
    refetchInterval: (query) => {
      const items = query.state.data as EvalTask[] | undefined
      return items?.some((task) => isActiveEvalTaskStatus(task.status)) ? 2_000 : false
    },
  })
}

export function useEvalTaskLogs(
  taskId: number | null,
  options?: { offset?: number; maxBytes?: number; active?: boolean; enabled?: boolean },
) {
  const offset = options?.offset ?? 0
  const maxBytes = options?.maxBytes ?? DEFAULT_LOG_SLICE_BYTES
  const active = options?.active ?? false
  const enabled = (options?.enabled ?? true) && Boolean(taskId && taskId > 0)

  return useQuery({
    queryKey: evalKeys.taskLogs(taskId ?? 0, offset, maxBytes),
    queryFn: ({ signal }) => evalApi.readTaskLogs(taskId!, { offset, maxBytes }, signal),
    enabled,
    retry: shouldRetryEvalQuery,
    meta: { skipGlobalErrorHandler: true },
    refetchInterval: active ? 2_000 : false,
  })
}

export function useEvalTaskReport(taskId: number | null, enabled = true) {
  return useQuery({
    queryKey: evalKeys.taskReport(taskId ?? 0),
    queryFn: ({ signal }) => evalApi.getTaskReport(taskId!, signal),
    enabled: enabled && Boolean(taskId && taskId > 0),
    retry: shouldRetryEvalQuery,
    meta: { skipGlobalErrorHandler: true },
  })
}

export function useEvalTaskTrajectory(taskId: number | null, enabled = true) {
  return useQuery({
    queryKey: evalKeys.taskTrajectory(taskId ?? 0),
    queryFn: ({ signal }) => evalApi.getTaskTrajectory(taskId!, signal),
    enabled: enabled && Boolean(taskId && taskId > 0),
    retry: shouldRetryEvalQuery,
    meta: { skipGlobalErrorHandler: true },
  })
}

export function useCreateCustomEvalDataset(skillId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (input: Omit<CreateCustomEvalDatasetInput, 'skillId'>) =>
      evalApi.createCustomDataset({ ...input, skillId }),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: evalKeys.datasets(skillId) })
    },
  })
}

export function useGenerateAutoEvalDataset(skillId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (input: Omit<GenerateAutoEvalDatasetInput, 'skillId'>) =>
      evalApi.generateAutoDataset({ ...input, skillId }),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: evalKeys.datasets(skillId) })
    },
  })
}

export function useCreateEvalTask(skillId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (input: Omit<CreateEvalTaskInput, 'skillId'>) =>
      evalApi.createTask({ ...input, skillId }),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: evalKeys.tasks(skillId) })
      void queryClient.invalidateQueries({ queryKey: evalKeys.datasets(skillId) })
    },
  })
}

export function useCancelEvalTask(skillId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (taskId: number) => evalApi.cancelTask(taskId),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: (_data, taskId) => {
      void queryClient.invalidateQueries({ queryKey: evalKeys.tasks(skillId) })
      void queryClient.invalidateQueries({ queryKey: evalKeys.taskDetail(taskId) })
      void queryClient.invalidateQueries({ queryKey: ['eval', 'task-logs', taskId] })
    },
  })
}
