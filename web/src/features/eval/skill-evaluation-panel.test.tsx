/** @vitest-environment jsdom */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type {
  EvalDataset,
  EvalDatasetSnapshot,
  EvalLogChunk,
  EvalReport,
  EvalTask,
  SkillVersion,
} from '@/api/types'

const toastMocks = vi.hoisted(() => ({
  success: vi.fn(),
  error: vi.fn(),
}))

const evalApiMocks = vi.hoisted(() => ({
  listDatasets: vi.fn<(skillId: number, signal?: AbortSignal) => Promise<EvalDataset[]>>(),
  getDatasetSnapshot: vi.fn<(datasetId: number, signal?: AbortSignal) => Promise<EvalDatasetSnapshot>>(),
  createCustomDataset: vi.fn(),
  generateAutoDataset: vi.fn(),
  listTasks: vi.fn<(skillId: number, signal?: AbortSignal) => Promise<EvalTask[]>>(),
  getTask: vi.fn(),
  createTask: vi.fn(),
  cancelTask: vi.fn(),
  readTaskLogs: vi.fn<(taskId: number, params?: { offset?: number; maxBytes?: number }) => Promise<EvalLogChunk>>(),
  getTaskReport: vi.fn<(taskId: number, signal?: AbortSignal) => Promise<EvalReport>>(),
  getTaskTrajectory: vi.fn(),
}))

vi.mock('react-i18next', async () => {
  const actual = await vi.importActual<typeof import('react-i18next')>('react-i18next')
  return {
    ...actual,
    useTranslation: () => ({
      t: (key: string, params?: Record<string, unknown>) =>
        params ? `${key}:${JSON.stringify(params)}` : key,
      i18n: { language: 'en' },
    }),
  }
})

vi.mock('@/shared/lib/toast', () => ({
  toast: {
    success: toastMocks.success,
    error: toastMocks.error,
  },
}))

vi.mock('@/shared/lib/date-time', () => ({
  formatLocalDateTime: (value: string) => value,
}))

vi.mock('@/api/client', async () => {
  const { ApiError } = await vi.importActual<typeof import('@/shared/lib/api-error')>(
    '@/shared/lib/api-error',
  )
  return {
    ApiError,
    evalApi: evalApiMocks,
  }
})

import { ApiError } from '@/api/client'
import { SkillEvaluationPanel } from './skill-evaluation-panel'

const SAMPLE_VERSIONS: SkillVersion[] = [
  {
    id: 101,
    version: '1.2.0',
    status: 'PUBLISHED',
    fileCount: 3,
    totalSize: 2048,
    publishedAt: '2026-12-28T08:00:00Z',
    downloadAvailable: true,
  },
]

function renderPanel(overrides: Partial<Parameters<typeof SkillEvaluationPanel>[0]> = {}) {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: {
        retry: false,
      },
    },
  })
  const onRequireLogin = vi.fn()
  const result = render(
    <QueryClientProvider client={queryClient}>
      <SkillEvaluationPanel
        skillId={42}
        skillSlug="weather"
        versions={SAMPLE_VERSIONS}
        selectedVersion="1.2.0"
        canManageEval
        isAuthenticated
        onRequireLogin={onRequireLogin}
        {...overrides}
      />
    </QueryClientProvider>,
  )
  return { ...result, queryClient, onRequireLogin }
}

describe('SkillEvaluationPanel', () => {
  beforeEach(() => {
    toastMocks.success.mockReset()
    toastMocks.error.mockReset()
    Object.values(evalApiMocks).forEach((mockFn) => mockFn.mockReset())
    evalApiMocks.listDatasets.mockResolvedValue([])
    evalApiMocks.listTasks.mockResolvedValue([])
  })

  afterEach(() => {
    cleanup()
  })

  it('renders graceful service-unavailable state when backend eval feature returns HTTP 404', async () => {
    evalApiMocks.listDatasets.mockRejectedValue(new ApiError('Not Found', 404))
    evalApiMocks.listTasks.mockRejectedValue(new ApiError('Not Found', 404))

    renderPanel()

    await waitFor(() => {
      expect(screen.getByText('skillEval.unavailableTitle')).toBeTruthy()
    })
    expect(screen.getByText('skillEval.unavailableDescription')).toBeTruthy()
    expect(screen.queryByText('skillEval.createDatasetTitle')).toBeNull()
  })

  it('prompts unauthenticated viewers to sign in when endpoints return HTTP 401', async () => {
    evalApiMocks.listDatasets.mockRejectedValue(new ApiError('Unauthorized', 401))
    evalApiMocks.listTasks.mockRejectedValue(new ApiError('Unauthorized', 401))

    const { onRequireLogin } = renderPanel({
      canManageEval: false,
      isAuthenticated: false,
    })

    await waitFor(() => {
      expect(screen.getByText('skillEval.loginRequiredTitle')).toBeTruthy()
    })
    fireEvent.click(screen.getByRole('button', { name: 'nav.login' }))
    expect(onRequireLogin).toHaveBeenCalledTimes(1)
  })

  it('hides write forms for read-only viewers while displaying custom and auto dataset badges', async () => {
    evalApiMocks.listDatasets.mockResolvedValue([
      {
        id: 1,
        name: 'manual-smoke',
        source: 'USER_PROVIDED',
        displayType: 'custom',
        schemaVersion: 'v1',
        status: 'FROZEN',
        frozen: true,
        caseCount: 2,
      },
      {
        id: 2,
        name: 'llm-generated',
        source: 'MODEL_GENERATED',
        displayType: 'auto',
        schemaVersion: 'v1',
        status: 'FROZEN',
        frozen: true,
        caseCount: 3,
      },
    ])

    renderPanel({ canManageEval: false })

    await waitFor(() => {
      expect(screen.getByText('manual-smoke')).toBeTruthy()
      expect(screen.getByText('llm-generated')).toBeTruthy()
    })
    expect(screen.getByText('skillEval.readOnlyNotice')).toBeTruthy()
    expect(screen.getByText('skillEval.sourceCustom')).toBeTruthy()
    expect(screen.getByText('skillEval.sourceAuto')).toBeTruthy()
    expect(screen.queryByText('skillEval.createDatasetTitle')).toBeNull()
    expect(screen.queryByText('skillEval.createTaskTitle')).toBeNull()
  })

  it('creates custom and auto datasets and previews frozen dataset snapshots', async () => {
    evalApiMocks.listDatasets
      .mockResolvedValueOnce([])
      .mockResolvedValue([
        {
          id: 10,
          name: 'custom-v1',
          source: 'USER_PROVIDED',
          displayType: 'custom',
          schemaVersion: 'v1',
          status: 'FROZEN',
          frozen: true,
          caseCount: 1,
        },
      ])
    evalApiMocks.createCustomDataset.mockResolvedValue({
      id: 10,
      name: 'custom-v1',
      source: 'USER_PROVIDED',
      displayType: 'custom',
      status: 'FROZEN',
      frozen: true,
      caseCount: 1,
    })
    evalApiMocks.generateAutoDataset.mockResolvedValue({
      id: 11,
      name: 'auto-v1',
      source: 'MODEL_GENERATED',
      displayType: 'auto',
      status: 'FROZEN',
      frozen: true,
      caseCount: 3,
    })
    evalApiMocks.getDatasetSnapshot.mockResolvedValue({
      dataset: { id: 10, name: 'custom-v1', schemaVersion: 'v1', caseCount: 1 },
      snapshot: {
        schemaVersion: 'v1',
        cases: [
          {
            caseId: 'case-1',
            input: 'Check Hefei weather',
            rule: { type: 'CONTAINS', expected: 'weather', weight: 1 },
          },
        ],
      },
    })

    renderPanel()

    await waitFor(() => {
      expect(screen.getByText('skillEval.datasetsEmpty')).toBeTruthy()
    })

    fireEvent.change(screen.getByLabelText('skillEval.datasetNameLabel'), {
      target: { value: 'custom-v1' },
    })
    fireEvent.click(screen.getByRole('button', { name: 'skillEval.fillSampleTemplate' }))
    fireEvent.click(screen.getByRole('button', { name: 'skillEval.submitCustomDataset' }))

    await waitFor(() => {
      expect(evalApiMocks.createCustomDataset).toHaveBeenCalledWith(
        expect.objectContaining({
          skillId: 42,
          name: 'custom-v1',
        }),
      )
    })

    await waitFor(() => {
      expect(screen.getByText('custom-v1')).toBeTruthy()
    })

    fireEvent.click(screen.getByRole('button', { name: 'skillEval.viewSnapshot' }))
    const snapshotDialog = await screen.findByRole('dialog')
    await waitFor(() => {
      expect(within(snapshotDialog).getByText('Check Hefei weather')).toBeTruthy()
    })
    fireEvent.click(within(snapshotDialog).getByRole('button', { name: 'Close' }))

    // Switch to auto dataset tab and submit
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).toBeNull()
    })
    fireEvent.click(screen.getByRole('tab', { name: 'skillEval.modeAutoTab' }))
    fireEvent.change(screen.getByLabelText('skillEval.datasetNameLabel'), {
      target: { value: 'auto-v1' },
    })
    fireEvent.click(screen.getByRole('button', { name: 'skillEval.submitAutoDataset' }))

    await waitFor(() => {
      expect(evalApiMocks.generateAutoDataset).toHaveBeenCalledWith({
        skillId: 42,
        name: 'auto-v1',
        skillVersion: '1.2.0',
        caseCount: 3,
      })
    })
  })

  it('queues tasks, cancels active runs, and renders scoring reports and paginated logs', async () => {
    evalApiMocks.listDatasets.mockResolvedValue([
      {
        id: 10,
        name: 'frozen-suite',
        source: 'USER_PROVIDED',
        displayType: 'custom',
        schemaVersion: 'v1',
        status: 'FROZEN',
        frozen: true,
        caseCount: 2,
      },
    ])
    evalApiMocks.listTasks.mockResolvedValue([
      {
        id: 501,
        skillId: 42,
        skillVersion: '1.2.0',
        datasetId: 10,
        runtimeType: 'opencode',
        status: 'RUNNING',
        timeoutSeconds: 180,
      },
      {
        id: 502,
        skillId: 42,
        skillVersion: '1.2.0',
        datasetId: 10,
        runtimeType: 'recorded',
        status: 'SUCCEEDED',
        reportId: 901,
        timeoutSeconds: 180,
      },
    ])
    evalApiMocks.createTask.mockResolvedValue({
      id: 503,
      skillId: 42,
      status: 'QUEUED',
    })
    evalApiMocks.cancelTask.mockResolvedValue({
      id: 501,
      skillId: 42,
      status: 'CANCELLED',
    })
    evalApiMocks.getTaskReport.mockResolvedValue({
      id: 901,
      taskId: 502,
      overallScore: 0.875,
      passRate: 0.5,
      passedCount: 1,
      totalCount: 2,
      hasLog: true,
      caseResults: [
        {
          caseId: 'case-alpha',
          input: 'Query forecast',
          expected: 'weather',
          actual: 'Hefei weather sunny',
          passed: true,
          score: 1,
          reason: 'Output contains expected substring',
        },
      ],
    })
    evalApiMocks.readTaskLogs
      .mockResolvedValueOnce({
        taskId: 502,
        content: '[slice-1] runner booted',
        offset: 0,
        nextOffset: 23,
        eof: false,
      })
      .mockResolvedValueOnce({
        taskId: 502,
        content: '[slice-2] scoring finished',
        offset: 23,
        nextOffset: 49,
        eof: true,
      })
    evalApiMocks.getTaskTrajectory.mockResolvedValue({
      taskId: 502,
      trajectory: {
        runtime: 'recorded' as unknown as Record<string, never>,
      },
    })

    renderPanel()

    await waitFor(() => {
      expect(screen.getByText('skillEval.taskIdLabel:{"id":501}')).toBeTruthy()
      expect(screen.getByText('skillEval.taskIdLabel:{"id":502}')).toBeTruthy()
    })

    // Create a new task bound to frozen dataset #10
    fireEvent.click(screen.getByRole('button', { name: 'skillEval.submitCreateTask' }))
    await waitFor(() => {
      expect(evalApiMocks.createTask).toHaveBeenCalledWith({
        skillId: 42,
        skillVersion: '1.2.0',
        datasetId: 10,
        autoGenerateDataset: undefined,
        autoCaseCount: undefined,
        runtimeType: 'opencode',
        timeoutSeconds: 900,
      })
    })

    // Cancel active task #501
    fireEvent.click(screen.getByRole('button', { name: 'skillEval.cancelTask' }))
    await waitFor(() => {
      expect(evalApiMocks.cancelTask).toHaveBeenCalledWith(501)
    })

    // Open Report & Logs dialog for completed task #502
    const inspectButtons = screen.getAllByRole('button', { name: 'skillEval.inspectTask' })
    fireEvent.click(inspectButtons[1])

    const dialog = await screen.findByRole('dialog')
    await waitFor(() => {
      expect(within(dialog).getByText('87.5%')).toBeTruthy()
      expect(within(dialog).getByText(/50\.0%/)).toBeTruthy()
      expect(within(dialog).getByText('case-alpha')).toBeTruthy()
      expect(within(dialog).getByText('Hefei weather sunny')).toBeTruthy()
    })

    // Switch to Execution Logs tab inside dialog and load next slice
    fireEvent.click(within(dialog).getByRole('tab', { name: 'skillEval.detailTabLogs' }))
    await waitFor(() => {
      expect(within(dialog).getByText('[slice-1] runner booted')).toBeTruthy()
    })

    fireEvent.click(within(dialog).getByRole('button', { name: 'skillEval.logsLoadMore' }))
    await waitFor(() => {
      expect(within(dialog).getByText('[slice-2] scoring finished')).toBeTruthy()
    })

    // Switch to Agent Trajectory tab inside dialog
    fireEvent.click(within(dialog).getByRole('tab', { name: 'skillEval.detailTabTrajectory' }))
    await waitFor(() => {
      expect(evalApiMocks.getTaskTrajectory).toHaveBeenCalledWith(502, expect.anything())
      expect(within(dialog).getByText(/"runtime": "recorded"/)).toBeTruthy()
    })
  })
})
