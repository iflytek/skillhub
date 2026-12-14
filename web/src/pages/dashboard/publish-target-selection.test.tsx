/** @vitest-environment jsdom */
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const preview = vi.hoisted(() => vi.fn())
const readOverview = vi.hoisted(() => vi.fn())
const publish = vi.hoisted(() => vi.fn())
const searchParams = vi.hoisted(() => ({ value: { namespace: 'team-ai', updateSkill: 'stable-slug' as string | undefined, updateSkillId: undefined as number | undefined } }))
const detail = vi.hoisted(() => vi.fn())
const versionDetail = vi.hoisted(() => vi.fn())

vi.mock('@/features/publish/folder-zip', () => ({ packageFolderAsZip: vi.fn() }))
vi.mock('@/features/publish/package-overview', () => ({ readPackageOverview: readOverview }))
vi.mock('@tanstack/react-router', () => ({ useNavigate: () => vi.fn(), useSearch: () => searchParams.value }))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))
vi.mock('@/shared/hooks/use-skill-queries', () => ({
  useSkillDetail: (...args: unknown[]) => { detail(...args); return { data: { publishedVersion: { version: '1.0.0' }, ownerReadOnly: false } } },
  useSkillVersionDetail: (...args: unknown[]) => { versionDetail(...args); return { data: { version: '1.0.0', parsedMetadataJson: '{}' }, isLoading: false } },
  previewSkillPackage: preview,
  usePublishSkill: () => ({ mutateAsync: publish, isPending: false }),
}))
vi.mock('@/shared/hooks/use-namespace-queries', () => ({ useMyNamespaces: () => ({ data: [{ id: 1, slug: 'team-ai', displayName: 'Team' }], isLoading: false }) }))
vi.mock('@/features/publish/upload-zone', () => ({
  UploadZone: ({ onFileSelect }: { onFileSelect: (file: File) => void }) =>
    <input aria-label="package" type="file" onChange={e => { if (e.target.files?.[0]) onFileSelect(e.target.files[0]) }} />,
}))
vi.mock('@/features/skill/skill-avatar-editor', () => ({ KEEP_AVATAR: { action: 'KEEP', ready: true }, SkillAvatarEditor: () => null }))
vi.mock('@/features/skill/skill-avatar-manager', () => ({ SkillAvatarManager: () => null }))
vi.mock('@/api/client', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/api/client')>(),
  skillAvatarApi: { status: vi.fn().mockResolvedValue({ action: 'KEEP' }) },
}))
vi.mock('@/shared/lib/navigate-after-overlays', () => ({ navigateAfterOverlays: (action: () => void) => action() }))
vi.mock('@/shared/lib/toast', () => ({ toast: { success: vi.fn(), error: vi.fn() } }))
vi.mock('@/features/publish/presentation-editor', () => ({ PresentationEditor: () => null }))

import { PublishPage } from './publish'
import { ApiError } from '@/api/client'

const metadata = { name: 'stable-slug', displayName: 'Stable', version: '2.0.0', description: 'summary' }

function mount() {
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><PublishPage /></QueryClientProvider>)
}

async function submit() {
  fireEvent.change(screen.getByLabelText('package'), { target: { files: [new File(['zip'], 'stable.zip')] } })
  await waitFor(() => expect(preview).toHaveBeenCalled())
  const next = () => document.getElementById('publish-confirm-action') as HTMLButtonElement
  await waitFor(() => expect(next().disabled).toBe(false))
  fireEvent.click(next())
  const confirmation = screen.queryByRole('dialog', { name: 'publish.confirmDetails' })
  if (confirmation) {
    fireEvent.click(Array.from(confirmation.querySelectorAll('button')).find(b => b.textContent === 'publish.confirm')!)
  }
}

function selectionRequired(candidates: unknown[]) {
  return new ApiError('Cannot tell which Skill', 409, 'Cannot tell which Skill', 'Cannot tell which Skill',
    'error.skill.selectionRequired', { slug: 'stable-slug', candidates })
}

beforeEach(() => {
  readOverview.mockReset()
  readOverview.mockResolvedValue({ content: '# docs', source: 'skill' })
  preview.mockReset()
  preview.mockResolvedValue({ ...metadata, shortDescription: 'Package short', overview: '# Package overview' })
  publish.mockReset()
  detail.mockReset()
  versionDetail.mockReset()
  searchParams.value = { namespace: 'team-ai', updateSkill: undefined, updateSkillId: undefined }
})
afterEach(cleanup)

describe('publish target selection (REQ-ADDR-05)', () => {
  it('offers only the server candidates and resubmits with the chosen record', async () => {
    publish
      .mockRejectedValueOnce(selectionRequired([{ skillId: 202, displayName: 'Stable (team)', visibility: 'NAMESPACE_ONLY' }]))
      .mockResolvedValueOnce({ skillId: 202, namespace: 'team-ai', slug: 'stable-slug', version: '2.0.0', status: 'PENDING_REVIEW' })
    mount()
    await submit()

    const dialog = await screen.findByRole('dialog', { name: 'publish.selectTarget.title' })
    const options = Array.from(dialog.querySelectorAll('[data-candidate-skill-id]'))
    expect(options).toHaveLength(1)
    expect(options[0].textContent).toContain('Stable (team)')
    expect(publish.mock.calls[0][0].skillId).toBeUndefined()

    fireEvent.click(options[0])

    await waitFor(() => expect(publish).toHaveBeenCalledTimes(2))
    expect(publish.mock.calls[1][0].skillId).toBe(202)
  })

  it('never resubmits on its own when the selection is cancelled', async () => {
    publish.mockRejectedValueOnce(selectionRequired([{ skillId: 202 }, { skillId: 305 }]))
    mount()
    await submit()

    const dialog = await screen.findByRole('dialog', { name: 'publish.selectTarget.title' })
    fireEvent.click(Array.from(dialog.querySelectorAll('button')).find(b => b.textContent === 'dialog.cancel')!)

    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'publish.selectTarget.title' })).toBeNull())
    expect(publish).toHaveBeenCalledTimes(1)
  })

  it('keeps the chosen record through the warning confirmation', async () => {
    publish
      .mockRejectedValueOnce(selectionRequired([{ skillId: 202 }]))
      .mockRejectedValueOnce(new ApiError('Pre-publish warnings require confirmation before publishing:\n- w', 400,
        'Pre-publish warnings require confirmation before publishing:\n- w'))
      .mockResolvedValueOnce({ skillId: 202, namespace: 'team-ai', slug: 'stable-slug', version: '2.0.0', status: 'PENDING_REVIEW' })
    mount()
    await submit()

    const dialog = await screen.findByRole('dialog', { name: 'publish.selectTarget.title' })
    fireEvent.click(dialog.querySelector('[data-candidate-skill-id]')!)
    const warning = await screen.findByRole('dialog', { name: 'publish.warningConfirmTitle' })
    fireEvent.click(Array.from(warning.querySelectorAll('button')).find(b => b.textContent === 'publish.warningConfirmContinue')!)

    await waitFor(() => expect(publish).toHaveBeenCalledTimes(3))
    expect(publish.mock.calls[2][0]).toMatchObject({ skillId: 202, confirmWarnings: true })
  })

  it('carries the record an update was opened from (REQ-ADDR-07)', async () => {
    searchParams.value = { namespace: 'team-ai', updateSkill: 'stable-slug', updateSkillId: 202 }
    publish.mockResolvedValueOnce({ skillId: 202, namespace: 'team-ai', slug: 'stable-slug', version: '2.0.0', status: 'PENDING_REVIEW' })
    mount()
    await submit()

    await waitFor(() => expect(publish).toHaveBeenCalled())
    expect(publish.mock.calls[0][0].skillId).toBe(202)
    expect(detail).toHaveBeenCalledWith('team-ai', 'stable-slug', expect.anything(), 202)
    expect(versionDetail).toHaveBeenCalledWith('team-ai', 'stable-slug', '1.0.0', expect.anything(), 202)
  })
})
