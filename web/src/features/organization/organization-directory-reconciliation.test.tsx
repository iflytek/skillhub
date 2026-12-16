// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/shared/lib/api-error'
import { OrganizationDirectoryWorkspace } from './organization-directory-workspace'

const api = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  schedule: vi.fn(),
  createProfile: vi.fn(),
  changeSource: vi.fn(),
  runs: vi.fn(),
  preview: vi.fn(),
  apply: vi.fn(),
  scimList: vi.fn(),
}))

vi.mock('@/api/client', () => ({
  organizationDirectoryReconciliationApi: api,
  organizationDirectoryConnectionApi: { list: api.scimList },
  organizationLdapDirectoryApi: { list: async () => ({ enabled: false, sources: [] }) },
}))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'en' } }),
}))

const prefix = 'organizationDirectoryReconciliation.'
const workspace = 'organizationDirectoryWorkspace.'
const source = { id: 'connection-a', groupId: 'group-a', status: 'ACTIVE' }
const ready = {
  id: 'run-a',
  status: 'READY',
  createdAt: '2026-11-27T10:00:00Z',
  groupName: 'Directory test group',
  changes: [
    { action: 'ADD', resource: 'USER', label: 'New directory user' },
    { action: 'REMOVE', resource: 'MEMBERSHIP', label: 'Former group member' },
  ],
}

let queryClient: QueryClient

function renderDirectory(canManage = true, view: 'sources' | 'runs' = 'sources') {
  return render(
    <QueryClientProvider client={queryClient}>
      <OrganizationDirectoryWorkspace viewerId="viewer-a" organizationId="org-a" canManage={canManage}
        canPreauthorize={false}
        canRotateSecret={false} view={view}
        historyLink={<a href="?section=identity&view=feishu-history">Open Feishu history</a>}
        backToSourcesLink={<a href="?section=identity&view=directory">Back to directory sources</a>} />
    </QueryClientProvider>,
  )
}

function action(name: string) {
  return screen.findByRole<HTMLButtonElement>('button', { name })
}

async function openApply() {
  const trigger = await action(prefix + 'reviewApply')
  await waitFor(() => expect(trigger.disabled).toBe(false))
  fireEvent.click(trigger)
  return within(await screen.findByRole('dialog', { name: prefix + 'confirmTitle' }))
}

beforeEach(() => {
  vi.resetAllMocks()
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  api.list.mockResolvedValue({ enabled: true, sources: [source] })
  api.runs.mockResolvedValue([])
  api.scimList.mockResolvedValue([])
})

afterEach(() => {
  cleanup()
  queryClient.clear()
})

describe('Feishu directory workspace', () => {
  it('hides the panel when the reconciliation pilot is disabled', async () => {
    api.list.mockResolvedValue({ enabled: false, sources: [] })
    renderDirectory()
    await screen.findByText(workspace + 'empty')
    expect(screen.queryByRole('heading', { name: workspace + 'feishu' })).toBeNull()
    expect(screen.queryByRole('link', { name: 'Open Feishu history' })).toBeNull()
    fireEvent.click(await action(workspace + 'addSource'))
    expect(screen.queryByRole('button', { name: new RegExp(workspace + 'feishu') })).toBeNull()
    expect(within(screen.getByRole('dialog')).getByText(workspace + 'feishuUnavailable')).toBeTruthy()
    expect(api.runs).not.toHaveBeenCalled()
  })

  it('shows saved history only for the Feishu source and keeps it accessible to read-only administrators', async () => {
    api.runs.mockResolvedValue([ready, { ...ready, id: 'previous', status: 'APPLIED' }])
    const sources = renderDirectory(false)
    expect(await screen.findByRole('link', { name: 'Open Feishu history' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: prefix + 'preview' })).toBeNull()
    sources.unmount()
    queryClient.clear()
    api.runs.mockClear()
    api.scimList.mockClear()

    renderDirectory(false, 'runs')
    expect(await screen.findByText(prefix + 'runStatus.APPLIED')).toBeTruthy()
    expect(screen.getByRole('heading', { name: workspace + 'feishu' })).toBeTruthy()
    expect(screen.getByRole('link', { name: 'Back to directory sources' })).toBeTruthy()
    expect(api.runs).toHaveBeenCalledExactlyOnceWith('org-a', source.id)
    expect(api.scimList).not.toHaveBeenCalled()
    expect(screen.queryAllByRole('button')).toEqual([])
  })

  it('creates a single draft, reports unacceptable access and lets the administrator retry and activate', async () => {
    const draft = { ...source, status: 'DRAFT' }
    api.list.mockResolvedValue({ enabled: true, sources: [] })
    api.create.mockRejectedValueOnce(new ApiError('Invalid group', 400, 'Could not read that directory group'))
      .mockImplementationOnce(async () => {
        api.list.mockResolvedValue({ enabled: true, sources: [draft] })
        return draft
      })
    api.changeSource.mockRejectedValueOnce(new ApiError('Invalid scope', 400, 'Grant access to this group'))
      .mockResolvedValueOnce(draft)
      .mockImplementationOnce(async () => {
        api.list.mockResolvedValue({ enabled: true, sources: [source] })
        return source
      })

    renderDirectory()
    fireEvent.click(await action(workspace + 'addSource'))
    fireEvent.click(await screen.findByRole('button', { name: new RegExp(workspace + 'feishu') }))
    const editor = within(await screen.findByRole('dialog', { name: prefix + 'create' }))
    const save = editor.getByRole<HTMLButtonElement>('button', { name: prefix + 'save' })
    expect(save.disabled).toBe(true)
    const input = editor.getByRole('textbox', { name: prefix + 'groupId' })
    expect(editor.getAllByRole('textbox')).toEqual([input])
    fireEvent.change(input, { target: { value: 'wrong-group' } })
    fireEvent.click(save)
    expect((await editor.findByRole('alert')).textContent).toBe('Could not read that directory group')
    expect(input.getAttribute('aria-invalid')).toBe('true')
    fireEvent.change(input, { target: { value: ' group-a ' } })
    expect(editor.queryByRole('alert')).toBeNull()
    fireEvent.click(save)
    await screen.findByText('organizationDirectoryConnections.status.DRAFT')
    expect(api.create.mock.calls).toEqual([['org-a', 'wrong-group'], ['org-a', source.groupId]])
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(api.runs).not.toHaveBeenCalled()

    fireEvent.click(await action(workspace + 'sourceSettings'))
    fireEvent.click(await action(prefix + 'test'))
    expect((await screen.findByRole('alert')).textContent).toBe('Grant access to this group')
    expect(screen.queryByRole('button', { name: prefix + 'preview' })).toBeNull()
    fireEvent.click(await action(prefix + 'test'))
    await screen.findByText(prefix + 'tested')
    fireEvent.click(await action('dialog.close'))
    fireEvent.click(await action('organizationDirectoryConnections.activate'))

    await action(prefix + 'preview')
    expect(api.changeSource.mock.calls).toEqual([
      ['org-a', source.id, 'test'],
      ['org-a', source.id, 'test'],
      ['org-a', source.id, 'activate'],
    ])
  })

  it('requires a confirmation for the exact run, persists its result and shows a no-change rerun', async () => {
    const applied = { ...ready, status: 'APPLIED' }
    const replay = { ...ready, id: 'run-b', status: 'NO_CHANGES', changes: [] }
    api.preview.mockImplementationOnce(async () => {
      api.runs.mockResolvedValue([ready])
      return ready
    }).mockImplementationOnce(async () => {
      api.runs.mockResolvedValue([replay, applied])
      return replay
    })
    api.apply.mockImplementationOnce(async () => {
      api.runs.mockResolvedValue([applied])
      return applied
    })

    const view = renderDirectory()
    fireEvent.click(await action(prefix + 'preview'))
    expect(await action(prefix + 'reviewApply')).toBeTruthy()
    expect(screen.queryByText('Former group member')).toBeNull()
    expect(api.preview).toHaveBeenCalledExactlyOnceWith('org-a', source.id)
    expect(api.apply).not.toHaveBeenCalled()
    let dialog = await openApply()
    expect(dialog.getByText('Former group member')).toBeTruthy()
    expect(dialog.getByText(workspace + 'removeImpact')).toBeTruthy()
    fireEvent.click(dialog.getByRole('button', { name: 'dialog.cancel' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(api.apply).not.toHaveBeenCalled()
    dialog = await openApply()
    fireEvent.click(dialog.getByRole('button', { name: prefix + 'apply' }))
    await screen.findByText(prefix + 'runStatus.APPLIED')
    expect(api.apply).toHaveBeenCalledExactlyOnceWith('org-a', source.id, ready.id)
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()

    view.unmount()
    queryClient.clear()
    renderDirectory()
    await screen.findByText(prefix + 'runStatus.APPLIED')
    fireEvent.click(await action(prefix + 'preview'))
    await screen.findByText(prefix + 'runStatus.NO_CHANGES')
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
    expect(api.apply).toHaveBeenCalledTimes(1)
  })

  it('requires a new preview after a conflict and displays a failed read without offering apply', async () => {
    api.runs.mockResolvedValue([ready])
    api.apply.mockRejectedValueOnce(new ApiError('Stale preview', 409))
    const failed = { ...ready, id: 'run-b', status: 'FAILED', changes: [], errorCode: 'INCOMPLETE' }
    const refreshed = { ...ready, id: 'run-c' }
    api.preview.mockImplementationOnce(async () => {
      api.runs.mockResolvedValue([failed, ready])
      return failed
    }).mockImplementationOnce(async () => {
      api.runs.mockResolvedValue([refreshed, failed, ready])
      return refreshed
    })

    renderDirectory()
    const dialog = await openApply()
    fireEvent.click(dialog.getByRole('button', { name: prefix + 'apply' }))
    await screen.findByText(prefix + 'error.STALE_PREVIEW')
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
    const previewButton = await action(prefix + 'preview')
    await waitFor(() => expect(previewButton.disabled).toBe(false))
    fireEvent.click(previewButton)
    await screen.findByText(prefix + 'error.INCOMPLETE')
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
    await waitFor(() => expect(previewButton.disabled).toBe(false))
    fireEvent.click(previewButton)
    expect(await action(prefix + 'reviewApply')).toBeTruthy()
    expect(api.apply).toHaveBeenCalledTimes(1)
  })

  it('keeps a server-rejected preview unavailable when navigating to history and back', async () => {
    api.runs.mockResolvedValue([ready])
    api.apply.mockRejectedValueOnce(new ApiError('Stale preview', 409))
    const sources = renderDirectory()
    const dialog = await openApply()
    fireEvent.click(dialog.getByRole('button', { name: prefix + 'apply' }))
    await screen.findByText(prefix + 'error.STALE_PREVIEW')
    sources.unmount()

    const history = renderDirectory(true, 'runs')
    expect(await screen.findByText(prefix + 'runStatus.FAILED')).toBeTruthy()
    expect(screen.getByText(prefix + 'error.STALE_PREVIEW')).toBeTruthy()
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
    history.unmount()

    renderDirectory()
    await screen.findByText(prefix + 'error.STALE_PREVIEW')
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
    expect(api.apply).toHaveBeenCalledTimes(1)
  })

  it('distinguishes a forbidden apply from an expired preview', async () => {
    api.runs.mockResolvedValue([ready])
    api.apply.mockRejectedValueOnce(new ApiError('Forbidden', 403))
    renderDirectory()
    const dialog = await openApply()
    fireEvent.click(dialog.getByRole('button', { name: prefix + 'apply' }))
    expect(await screen.findByText('apiError.forbidden')).toBeTruthy()
    expect(screen.queryByText(prefix + 'error.STALE_PREVIEW')).toBeNull()
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
  })

  it('allows recovery from a suspended source and does not expose paused previews for application', async () => {
    api.runs.mockResolvedValue([ready])
    const suspended = { ...source, status: 'SUSPENDED' }
    api.changeSource.mockImplementationOnce(async () => {
      api.list.mockResolvedValue({ enabled: true, sources: [suspended] })
      api.runs.mockResolvedValue([{ ...ready, status: 'FAILED', errorCode: 'STALE_PREVIEW' }])
      return suspended
    }).mockImplementationOnce(async () => {
      api.list.mockResolvedValue({ enabled: true, sources: [source] })
      return source
    })

    renderDirectory()
    await action(prefix + 'reviewApply')
    fireEvent.click(await action(workspace + 'sourceSettings'))
    fireEvent.click(await action('organizationDirectoryConnections.suspend'))
    await screen.findByText('organizationDirectoryConnections.status.SUSPENDED')
    const close = await action('dialog.close')
    await waitFor(() => expect(close.disabled).toBe(false))
    fireEvent.click(close)
    const resume = await action('organizationDirectoryConnections.resume')
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
    expect(screen.queryByRole('button', { name: prefix + 'preview' })).toBeNull()
    await waitFor(() => expect(resume.disabled).toBe(false))
    fireEvent.click(resume)
    expect(await action(prefix + 'preview')).toBeTruthy()
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
    expect(api.changeSource.mock.calls).toEqual([
      ['org-a', source.id, 'suspend'],
      ['org-a', source.id, 'activate'],
    ])
    expect(api.apply).not.toHaveBeenCalled()
  })

  it('requires explicit confirmation of the scope and original population for complete removals', async () => {
    const empty = { ...ready, requiresRemovalReview: true, originalMembers: 3, removedRelationships: 4 }
    api.runs.mockResolvedValue([empty])
    api.apply.mockResolvedValueOnce({ ...empty, status: 'APPLIED' })
    renderDirectory()
    let dialog = await openApply()
    const confirm = dialog.getByRole<HTMLButtonElement>('button', { name: prefix + 'apply' })
    expect(confirm.disabled).toBe(true)
    fireEvent.click(dialog.getByRole('checkbox'))
    expect(confirm.disabled).toBe(false)
    fireEvent.click(dialog.getByRole('button', { name: 'dialog.cancel' }))
    expect(api.apply).not.toHaveBeenCalled()
    dialog = await openApply()
    expect(dialog.getByRole<HTMLInputElement>('checkbox').checked).toBe(false)
    fireEvent.click(dialog.getByRole('checkbox'))
    fireEvent.click(dialog.getByRole('button', { name: prefix + 'apply' }))
    await waitFor(() => expect(api.apply).toHaveBeenCalledExactlyOnceWith('org-a', source.id, ready.id, {
      groupId: source.groupId, originalMembers: 3, removedRelationships: 4,
    }))
  })

  it('starts and pauses only the selected source schedule with the Feishu pilot disabled', async () => {
    const ldap = { ...source, protocol: 'LDAP' }
    const other = { ...source, id: 'wecom-source', protocol: 'WECOM' }
    const index = { enabled: false, schedulingEnabled: true, sources: [ldap, other] }
    api.list.mockResolvedValue(index)
    api.schedule.mockImplementationOnce(async () => {
      api.list.mockResolvedValue({ ...index, sources: [{ ...ldap, intervalMinutes: 45 }, other] })
      return { ...ldap, intervalMinutes: 45 }
    }).mockResolvedValueOnce(ldap)
    renderDirectory()
    fireEvent.click((await screen.findAllByRole('button', { name: workspace + 'sourceSettings' }))[0])
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '45' } })
    fireEvent.click(await action(workspace + 'startSchedule'))
    const pause = await action(workspace + 'pauseSchedule')
    await waitFor(() => expect(pause.disabled).toBe(false))
    fireEvent.click(pause)
    await waitFor(() => expect(api.schedule.mock.calls).toEqual([['org-a', source.id, 45], ['org-a', source.id, undefined]]))
    expect(api.apply).not.toHaveBeenCalled()
  })

  it('offers no write actions to an observer of scheduled changes', async () => {
    api.list.mockResolvedValue({ enabled: false, schedulingEnabled: true, sources: [{ ...source, protocol: 'DINGTALK' }] })
    api.runs.mockResolvedValue([{ ...ready, scheduled: true }])
    renderDirectory(false)
    await screen.findByText(workspace + 'pendingTitle')
    expect(screen.queryByRole('button', { name: workspace + 'sourceSettings' })).toBeNull()
    expect(screen.queryByRole('button', { name: prefix + 'reviewApply' })).toBeNull()
    expect(screen.queryByRole('button', { name: prefix + 'preview' })).toBeNull()
  })
})
