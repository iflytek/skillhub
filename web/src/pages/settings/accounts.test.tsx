/** @vitest-environment jsdom */
import type { ReactNode } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import { ApiError } from '@/shared/lib/api-error'
import en from '@/i18n/locales/en.json'
import { AccountSettingsPage } from './accounts'

const api = vi.hoisted(() => ({
  getMergeOverview: vi.fn(), initiateMerge: vi.fn(), getMergeApprovalDetails: vi.fn(),
  verifyMerge: vi.fn(), cancelMerge: vi.fn(), confirmMerge: vi.fn(),
}))
vi.mock('@/api/client', () => ({ accountApi: api }))
const viewer = vi.hoisted(() => ({ userId: 'current', oauthProvider: 'github' }))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: viewer }) }))
vi.mock('@tanstack/react-router', () => ({
  Link: ({ to, children }: { to: string; children: ReactNode }) => <a href={to}>{children}</a>,
}))

const request = {
  mergeRequestId: 75, primary: false, verified: false, otherUserId: 'peer',
  expiresAt: '2030-01-01T00:00:00Z', restricted: false,
}
const me = { userId: 'current', displayName: 'Current', identifiers: ['github:123'], restricted: false, requests: [] }
const copy = en.accounts
const i18n = createInstance()

function openPage() {
  render(
    <I18nextProvider i18n={i18n}>
      <QueryClientProvider client={new QueryClient()}>
        <AccountSettingsPage />
      </QueryClientProvider>
    </I18nextProvider>,
  )
}

beforeEach(async () => {
  vi.resetAllMocks()
  viewer.oauthProvider = 'github'
  await i18n.init({ lng: 'en', resources: { en: { translation: en } } })
})
afterEach(cleanup)

describe('account merge settings', () => {
  it('shows the enterprise login method without the internal connection identifier', async () => {
    viewer.oauthProvider = 'enterprise-oidc:internal-connection'
    api.getMergeOverview.mockResolvedValue({ ...me, restricted: true })
    openPage()
    await screen.findByText(/Organization login .*OIDC/)
    expect(screen.queryByText(/internal-connection/)).toBeNull()
  })

  it('keeps a secondary identifier after a conflict and offers a link to the organization', async () => {
    api.getMergeOverview.mockResolvedValue(me)
    api.initiateMerge.mockRejectedValue(new ApiError('Conflict', 409, 'Verify the original account.'))
    openPage()
    const input = await screen.findByLabelText(copy.secondaryLabel)
    fireEvent.change(input, { target: { value: '  other  ' } })
    fireEvent.click(screen.getByRole('button', { name: copy.initiate }))
    expect((await screen.findByRole('alert')).textContent).toBe('Verify the original account.')
    expect(api.initiateMerge).toHaveBeenCalledWith({ secondaryIdentifier: 'other' })
    expect(input).toHaveProperty('value', '  other  ')
    expect(screen.getByRole('link', { name: en.sidebar.organizations }).getAttribute('href')).toBe('/dashboard/organizations')
  })

  it('requires the secondary account to inspect the exact destination before approval', async () => {
    api.getMergeOverview.mockResolvedValueOnce({ ...me, requests: [request] })
      .mockResolvedValue({ ...me, requests: [{ ...request, verified: true }] })
    api.getMergeApprovalDetails.mockResolvedValueOnce({ mergeRequestId: 75, primaryUserId: 'different' })
      .mockResolvedValue({ mergeRequestId: 75, primaryUserId: 'peer', primaryDisplayName: 'Alex' })
    openPage()
    fireEvent.click(await screen.findByRole('button', { name: copy.inspect }))
    expect((await screen.findByRole('alert')).textContent).toBe(copy.inspectError)
    expect(screen.queryByRole('button', { name: copy.verify })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: copy.inspect }))
    expect((await screen.findByRole('status')).textContent).toContain('Alex (peer)')
    expect(screen.getByRole('status').textContent).toContain(copy.revocation)
    fireEvent.click(screen.getByRole('button', { name: copy.verify }))
    await screen.findByText(copy.confirmDesc)
    expect(api.verifyMerge).toHaveBeenCalledWith({ mergeRequestId: 75 })
    expect(screen.queryByRole('button', { name: copy.confirm })).toBeNull()
    expect(screen.queryByRole('button', { name: copy.verify })).toBeNull()
  })

  it('previews the approved request before final confirmation and removes it on completion', async () => {
    api.getMergeOverview.mockResolvedValueOnce({ ...me, requests: [{ ...request, primary: true, verified: true }] })
      .mockResolvedValue(me)
    openPage()
    const preview = await screen.findByRole('button', { name: copy.inspect })
    expect(screen.queryByRole('button', { name: copy.confirm })).toBeNull()
    fireEvent.click(preview)
    expect(screen.getByRole('status').textContent).toContain('Current (current)')
    fireEvent.click(screen.getByRole('button', { name: copy.confirm }))
    await screen.findByText(copy.confirmSuccess)
    expect(api.confirmMerge).toHaveBeenCalledWith({ mergeRequestId: 75 })
    expect(screen.queryByText(copy.requests)).toBeNull()
  })

  it('permits cancellation but hides the destination and disallows approval after an enterprise link', async () => {
    api.getMergeOverview.mockResolvedValueOnce({ ...me, restricted: true, requests: [{ ...request, restricted: true }] })
      .mockResolvedValue({ ...me, restricted: true })
    openPage()
    const cancel = await screen.findByRole('button', { name: copy.cancel })
    expect(screen.getByText('github:123')).toBeTruthy()
    expect(screen.queryByText(/peer/)).toBeNull()
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(screen.queryByRole('button', { name: copy.inspect })).toBeNull()
    fireEvent.click(cancel)
    await screen.findByText(copy.cancelSuccess)
    expect(api.cancelMerge).toHaveBeenCalledWith({ mergeRequestId: 75 })
    expect(screen.queryByText(copy.requests)).toBeNull()
  })

  it('hides identifiers and actions when the browser session changed, and allows a fresh read', async () => {
    api.getMergeOverview.mockResolvedValueOnce({ ...me, userId: 'different' }).mockResolvedValue(me)
    openPage()
    expect((await screen.findByRole('alert')).textContent).toBe(copy.loadError)
    expect(screen.queryByText('github:123')).toBeNull()
    expect(screen.queryByRole('textbox')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: copy.refresh }))
    await waitFor(() => expect(screen.getByText('github:123')).toBeTruthy())
  })
})
