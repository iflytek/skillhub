/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import type { ReactNode } from 'react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { SkillSuite, SkillSuiteVersion } from '@/api/types'
import { SuiteDetailPage } from './suite-detail'

const mocks = vi.hoisted(() => ({
  navigate: vi.fn(),
  detail: { data: undefined as SkillSuite | undefined, isLoading: false, error: null as Error | null },
  versions: [] as SkillSuiteVersion[],
  submit: { mutateAsync: vi.fn(), isPending: false },
  suiteLabels: [] as Array<{ slug: string; type: string; displayName: string }>,
  toastSuccess: vi.fn(),
  toastError: vi.fn(),
}))
const originalRuntimeConfig = window.__SKILLHUB_RUNTIME_CONFIG__
const originalExecCommand = Object.getOwnPropertyDescriptor(document, 'execCommand')

vi.mock('@/shared/lib/toast', () => ({
  toast: { success: mocks.toastSuccess, error: mocks.toastError },
}))

vi.mock('@tanstack/react-router', () => ({
  useNavigate: () => mocks.navigate,
  useParams: () => ({ namespace: 'global', slug: 'care-workflow' }),
  useSearch: () => ({ version: '1.0.0' }),
  Link: ({ children, params, search, ...props }: {
    children: ReactNode
    params: { namespace: string; slug: string }
    search?: { returnTo?: string; version?: string }
    className?: string
  }) => (
    <a
      href={`/space/${params.namespace}/${params.slug}?version=${encodeURIComponent(search?.version ?? '')}&returnTo=${encodeURIComponent(search?.returnTo ?? '')}`}
      className={props.className}
    >
      {children}
    </a>
  ),
}))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'en', resolvedLanguage: 'en' } }),
}))
vi.mock('@/features/skill/markdown-renderer', () => ({
  MarkdownRenderer: ({ content }: { content: string }) => <div data-testid="suite-overview">{content}</div>,
}))
vi.mock('@/features/skill/skill-instructions', () => ({
  SkillInstructions: ({ namespace, slug, version, available }: {
    namespace: string
    slug: string
    version?: string
    available: boolean
  }) => (
    <div data-testid="suite-entry-instructions">
      {available
        ? `SKILL.md @${namespace}/${slug}@${version}`
        : 'suite.entryGuideUnavailable'}
    </div>
  ),
}))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: null, hasRole: () => false }) }))
vi.mock('@/shared/hooks/use-label-queries', () => ({
  useSuiteLabels: () => ({ data: mocks.suiteLabels }),
}))
vi.mock('@/shared/hooks/use-suite-queries', () => ({
  useSuiteDetail: () => mocks.detail,
  useSuiteVersions: () => ({ data: mocks.versions }),
  useSubmitSuite: () => mocks.submit,
}))

function suite(): SkillSuite {
  return {
    id: 1,
    versionId: 10,
    namespace: 'global',
    slug: 'care-workflow',
    displayName: 'Care Workflow',
    createdBy: 'owner-1',
    createdAt: '2026-09-15T10:00:00Z',
    publishedAt: '2026-09-15T11:00:00Z',
    changelog: 'Initial workflow release',
    summary: 'A short description for discovery.',
    overview: '## Workflow\n\nRun the entry skill first.',
    version: '1.0.0',
    status: 'PUBLISHED',
    visibility: 'PUBLIC',
    suiteStatus: 'ACTIVE',
    hidden: false,
    allowedActions: [],
    available: false,
    members: [
      {
        skillId: 11,
        skillVersionId: 110,
        namespace: 'global',
        slug: 'medical-records',
        displayName: 'Medical Records',
        summary: 'Structures medical records.',
        version: '1.0.0',
        fingerprint: 'sha256:available',
        position: 0,
        entry: true,
        browsable: true,
      },
      {
        namespace: 'global',
        slug: 'deleted-helper',
        version: '2.0.0',
        fingerprint: 'sha256:deleted',
        position: 1,
        entry: false,
        browsable: false,
        blockingReason: 'DELETED',
      },
    ],
  }
}

function versions(): SkillSuiteVersion[] {
  return [{
    id: 10,
    version: '1.0.0',
    status: 'PUBLISHED',
    visibility: 'PUBLIC',
    createdBy: 'owner-1',
    createdByName: 'Suite Owner',
    createdAt: '2026-09-15T10:00:00Z',
    publishedAt: '2026-09-15T11:00:00Z',
    changelog: 'Initial workflow release',
  }]
}

describe('SuiteDetailPage', () => {
  afterEach(() => {
    cleanup()
    vi.clearAllMocks()
    vi.unstubAllGlobals()
    if (originalExecCommand) {
      Object.defineProperty(document, 'execCommand', originalExecCommand)
    } else {
      Reflect.deleteProperty(document, 'execCommand')
    }
    mocks.suiteLabels = []
    mocks.versions = []
    window.__SKILLHUB_RUNTIME_CONFIG__ = originalRuntimeConfig
  })

  it('shows Suite labels and separates overview, instructions, members, and versions', () => {
    mocks.detail = { data: suite(), isLoading: false, error: null }
    mocks.versions = versions()
    mocks.suiteLabels = [{ slug: 'healthcare', type: 'RECOMMENDED', displayName: '医疗健康' }]

    render(<SuiteDetailPage />)

    expect(screen.getByText('医疗健康')).not.toBeNull()
    expect(screen.getAllByRole('tab')).toHaveLength(4)
    expect(screen.getByTestId('suite-overview').textContent).toContain('Run the entry skill first.')
    expect(screen.getByTestId('suite-overview').textContent).not.toContain('Structures medical records.')
  })

  it('keeps the entry skill out of the header and surfaces it in the Instructions tab', () => {
    mocks.detail = { data: suite(), isLoading: false, error: null }

    render(<SuiteDetailPage />)

    // Header no longer carries an entry-skill card.
    expect(document.querySelectorAll('[data-analytics-id="suite.entry.card"]')).toHaveLength(0)
    expect(screen.queryByRole('button', { name: 'suite.viewEntryInstructions' })).toBeNull()

    // The Instructions tab exists and is the entry skill's only surface.
    const instructionsTab = screen.getByRole('tab', { name: 'suite.tabInstructions' })
    fireEvent.click(instructionsTab)

    expect(screen.getByText('suite.entryGuideTitle')).not.toBeNull()
    expect(screen.getByTestId('suite-entry-instructions').textContent)
      .toContain('SKILL.md @global/medical-records@1.0.0')
    expect(screen.getByText('Structures medical records.')).not.toBeNull()
  })

  it('lists members in pinned order and marks the entry step without repeating its summary', () => {
    mocks.detail = { data: suite(), isLoading: false, error: null }

    render(<SuiteDetailPage />)

    const steps = screen.getAllByRole('listitem')
    expect(steps[0].textContent).toContain('Medical Records')
    expect(steps[0].textContent).toContain('suite.entryRoleHint')
    expect(steps[0].textContent).not.toContain('Structures medical records.')
    expect(steps[1].textContent).toContain('deleted-helper')
  })

  it('does not load the entry SKILL.md until the Instructions tab is opened', () => {
    mocks.detail = { data: suite(), isLoading: false, error: null }

    render(<SuiteDetailPage />)

    // Instructions content is lazy: no SKILL.md surface while on another tab.
    expect(screen.queryByTestId('suite-entry-instructions')).toBeNull()

    fireEvent.click(screen.getByRole('tab', { name: 'suite.tabInstructions' }))
    expect(screen.getByTestId('suite-entry-instructions')).not.toBeNull()
  })

  it('links a browsable member to its exact pinned version and keeps a deleted member as text', () => {
    mocks.detail = { data: suite(), isLoading: false, error: null }

    render(<SuiteDetailPage />)
    fireEvent.click(screen.getByRole('tab', { name: 'suite.membersTabShort' }))

    const pinnedLinks = screen.getAllByRole('link').filter(link => link.getAttribute('href')?.includes('medical-records'))
    expect(pinnedLinks.length).toBeGreaterThan(0)
    expect(pinnedLinks.every(link => link.getAttribute('href')?.includes('version=1.0.0'))).toBe(true)
    expect(screen.getAllByText('@global/deleted-helper').every(label => label.closest('a') === null)).toBe(true)
    expect(screen.getByText('suite.blockingReasons.DELETED')).not.toBeNull()
  })

  it.each([
    'DELETED',
    'NAMESPACE_ARCHIVED',
    'NAMESPACE_FROZEN',
    'SKILL_HIDDEN',
    'SKILL_ARCHIVED',
    'VERSION_UNAVAILABLE',
    'VISIBILITY_INCOMPATIBLE',
  ] as const)('keeps a member blocked by %s non-navigable', (blockingReason) => {
    const blockedSuite = suite()
    blockedSuite.members = [{
      namespace: 'global',
      slug: `blocked-${blockingReason.toLowerCase()}`,
      version: '1.0.0',
      fingerprint: 'sha256:blocked',
      position: 0,
      entry: false,
      browsable: false,
      blockingReason,
    }]
    mocks.detail = { data: blockedSuite, isLoading: false, error: null }

    render(<SuiteDetailPage />)
    fireEvent.click(screen.getByRole('tab', { name: 'suite.membersTabShort' }))

    expect(screen.getByText(`suite.blockingReasons.${blockingReason}`)).not.toBeNull()
    expect(screen.queryByRole('link')).toBeNull()
  })

  it('shows release metadata and the member snapshot in version history', () => {
    mocks.detail = { data: suite(), isLoading: false, error: null }
    mocks.versions = versions()

    render(<SuiteDetailPage />)
    fireEvent.click(screen.getByRole('tab', { name: 'suite.versionsTab' }))

    expect(screen.getAllByText('Initial workflow release')).toHaveLength(1)
    expect(screen.getAllByText('Suite Owner')).toHaveLength(1)
    expect(screen.queryByText('suite.versionDetails')).toBeNull()
    expect(screen.getByText('suite.memberInformation')).not.toBeNull()
    expect(screen.getAllByText('@global/medical-records').length).toBeGreaterThan(0)
  })

  it('shows installation actions only for a shell-safe version', () => {
    const safeSuite = suite()
    mocks.detail = { data: safeSuite, isLoading: false, error: null }
    const { rerender } = render(<SuiteDetailPage />)
    expect(screen.getByRole('button', { name: 'suite.installSuite' })).not.toBeNull()
    expect(screen.getByRole('button', { name: 'suite.copyInstallCommand' })).not.toBeNull()

    safeSuite.version = '1.0.0; touch pwned'
    mocks.detail = { data: safeSuite, isLoading: false, error: null }
    rerender(<SuiteDetailPage />)
    expect(screen.queryByRole('button', { name: 'suite.installSuite' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'suite.copyInstallCommand' })).toBeNull()
  })

  it.each(['suite.installSuite', 'suite.copyInstallCommand'])('copies the exact install command over HTTP via %s', async (button) => {
    mocks.detail = { data: suite(), isLoading: false, error: null }
    vi.stubGlobal('navigator', Object.create(navigator, { clipboard: { value: undefined } }))
    const execCommand = vi.fn(() => {
      const selected = document.querySelector('textarea')
      expect(selected).toBeInstanceOf(HTMLTextAreaElement)
      expect(selected?.value).toBe(
        `skillhub suite install @global/care-workflow --version 1.0.0 --registry ${window.location.origin}`,
      )
      return true
    })
    Object.defineProperty(document, 'execCommand', { configurable: true, value: execCommand })

    render(<SuiteDetailPage />)
    fireEvent.click(screen.getByRole('button', { name: button }))

    await waitFor(() => expect(mocks.toastSuccess).toHaveBeenCalledWith('suite.commandCopied', expect.any(String)))
    expect(execCommand).toHaveBeenCalledWith('copy')
    expect(mocks.toastError).not.toHaveBeenCalled()
    expect(document.querySelector('textarea')).toBeNull()
  })

  it('copies with the secure clipboard API when available', async () => {
    mocks.detail = { data: suite(), isLoading: false, error: null }
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', Object.create(navigator, { clipboard: { value: { writeText } } }))

    render(<SuiteDetailPage />)
    fireEvent.click(screen.getByRole('button', { name: 'suite.copyInstallCommand' }))

    await waitFor(() => expect(mocks.toastSuccess).toHaveBeenCalledWith('suite.commandCopied', expect.any(String)))
    expect(writeText).toHaveBeenCalledWith(
      `skillhub suite install @global/care-workflow --version 1.0.0 --registry ${window.location.origin}`,
    )
  })

  it.each(['http', 'secure'])('shows a failure instead of success when the %s clipboard refuses copying', async (context) => {
    mocks.detail = { data: suite(), isLoading: false, error: null }
    vi.stubGlobal('navigator', Object.create(navigator, {
      clipboard: { value: context === 'http' ? undefined : { writeText: vi.fn().mockRejectedValue(new Error('Copy denied')) } },
    }))
    Object.defineProperty(document, 'execCommand', { configurable: true, value: vi.fn(() => false) })

    render(<SuiteDetailPage />)
    fireEvent.click(screen.getByRole('button', { name: 'suite.copyInstallCommand' }))

    await waitFor(() => expect(mocks.toastError).toHaveBeenCalledWith('suite.actionFailed', expect.any(String)))
    expect(mocks.toastSuccess).not.toHaveBeenCalled()
    expect(document.querySelector('textarea')).toBeNull()
  })
})
