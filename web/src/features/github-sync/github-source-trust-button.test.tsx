/** @vitest-environment jsdom */
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

const state = vi.hoisted(() => ({
  trusted: false,
  error: null as Error | null,
  isLoading: false,
  pending: false,
  mutateAsync: vi.fn(),
  success: vi.fn(),
  errorToast: vi.fn(),
}))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'en' } }),
}))
vi.mock('./use-github-sync-admin', () => ({
  useGithubSyncTrust: () => ({
    data: state.trusted
      ? { trusted: true, grantId: 'g', trustedBy: 'admin', trustedAt: '2026-12-17T10:00:00Z', trustReason: 'trusted upstream', policy: { scope: 'UPDATE_ONLY' } }
      : { trusted: false, grantId: null, trustedBy: null, trustedAt: null, trustReason: null, policy: {} },
    error: state.error,
    isLoading: state.isLoading,
  }),
  useUpdateGithubSyncTrust: () => ({ mutateAsync: state.mutateAsync, isPending: state.pending }),
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { success: state.success, error: state.errorToast } }))
vi.mock('@/shared/ui/dialog', () => ({
  Dialog: ({ children, onOpenChange }: { children: React.ReactNode; onOpenChange: (open: boolean) => void }) =>
    <div>{children}<button type="button" onClick={() => onOpenChange(false)}>dialog-cancel</button></div>,
  DialogContent: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
  DialogHeader: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
  DialogTitle: ({ children }: { children: React.ReactNode }) => <h2>{children}</h2>,
  DialogDescription: ({ children }: { children: React.ReactNode }) => <p>{children}</p>,
  DialogFooter: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}))
vi.mock('@/shared/ui/textarea', () => ({
  Textarea: (props: { value: string; onChange: (event: { target: { value: string } }) => void }) =>
    <textarea value={props.value} onChange={(event) => props.onChange(event)} />,
}))

import { GithubSourceTrustButton } from './github-source-trust-button'

afterEach(() => {
  cleanup()
  vi.clearAllMocks()
  state.trusted = false
  state.error = null
  state.isLoading = false
  state.pending = false
})

describe('GithubSourceTrustButton', () => {
  it('renders a grant action when the source is untrusted', () => {
    render(<GithubSourceTrustButton sourceId={7} visible />)
    expect(screen.getByText('githubSync.grantTrust')).toBeTruthy()
  })

  it('shows the trust error state when loading fails', () => {
    state.error = new Error('boom')
    render(<GithubSourceTrustButton sourceId={7} visible />)
    expect(screen.getByRole('alert')).toBeTruthy()
    expect(screen.getByRole('alert').textContent).toContain('githubSync.trustError')
  })

  it('opens the revoke dialog with reason and policy for a trusted source', async () => {
    state.trusted = true
    render(<GithubSourceTrustButton sourceId={7} visible />)
    fireEvent.click(screen.getByText('githubSync.trustedBadge'))
    expect(screen.getByText('githubSync.revokeTrustTitle')).toBeTruthy()
    expect(screen.getByText('trusted upstream')).toBeTruthy()
    expect(screen.getByText('githubSync.trustPolicy.UPDATE_ONLY')).toBeTruthy()
  })

  it('calls update and toasts success when granting', async () => {
    state.mutateAsync.mockResolvedValue({})
    render(<GithubSourceTrustButton sourceId={7} visible />)
    fireEvent.click(screen.getByText('githubSync.grantTrust'))
    const input = screen.getByRole('textbox') as HTMLTextAreaElement
    fireEvent.change(input, { target: { value: 'trusted upstream' } })
    fireEvent.submit(input.closest('form')!)
    expect(state.mutateAsync).toHaveBeenCalledWith({ granted: true, reason: 'trusted upstream' })
    await vi.waitFor(() => expect(state.success).toHaveBeenCalledWith('githubSync.trustGranted'))
  })

  it('toasts an error and keeps the dialog open when the update fails', async () => {
    state.mutateAsync.mockRejectedValue(new Error('denied'))
    render(<GithubSourceTrustButton sourceId={7} visible />)
    fireEvent.click(screen.getByText('githubSync.grantTrust'))
    const input = screen.getByRole('textbox') as HTMLTextAreaElement
    fireEvent.change(input, { target: { value: 'trusted upstream' } })
    fireEvent.submit(input.closest('form')!)
    await vi.waitFor(() => expect(state.errorToast).toHaveBeenCalledWith('githubSync.trustFailed'))
  })
})
