// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { GithubSyncFilterSelect } from './github-sync-filter-select'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string, opts?: { defaultValue?: string }) => opts?.defaultValue ?? key }) }))

beforeEach(() => {
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  Element.prototype.scrollIntoView ??= () => {}
  Element.prototype.hasPointerCapture ??= () => false
  Element.prototype.setPointerCapture ??= () => {}
  Element.prototype.releasePointerCapture ??= () => {}
})
afterEach(() => { cleanup(); vi.unstubAllGlobals() })

const OPTIONS = ['DISCOVERY', 'REPOSITORY_SYNC'] as const

describe('GithubSyncFilterSelect', () => {
  it('maps the sentinel All option back to undefined on selection', async () => {
    const change = vi.fn()
    render(<GithubSyncFilterSelect id="kind" label="Run type" value="DISCOVERY" options={OPTIONS} labelKeyPrefix="codes" onChange={change} />)
    fireEvent.click(screen.getByRole('combobox'))
    const all = await screen.findByRole('option', { name: 'githubSync.all' })
    fireEvent.click(all)
    await waitFor(() => expect(change).toHaveBeenCalledExactlyOnceWith(undefined))
  })

  it('forwards a concrete option value unchanged', async () => {
    const change = vi.fn()
    render(<GithubSyncFilterSelect id="kind" label="Run type" options={OPTIONS} labelKeyPrefix="codes" onChange={change} />)
    fireEvent.click(screen.getByRole('combobox'))
    const option = await screen.findByRole('option', { name: 'REPOSITORY_SYNC' })
    fireEvent.click(option)
    await waitFor(() => expect(change).toHaveBeenCalledExactlyOnceWith('REPOSITORY_SYNC'))
  })

  it('labels the trigger for accessibility and keeps the analytics marker on the trigger', () => {
    render(<GithubSyncFilterSelect id="kind" label="Run type" analyticsId="github.run.kind" options={OPTIONS} labelKeyPrefix="codes" onChange={vi.fn()} />)
    const trigger = screen.getByRole('combobox')
    expect(trigger.getAttribute('id')).toBe('kind')
    expect(trigger.getAttribute('data-analytics-id')).toBe('github.run.kind')
    expect(screen.getByText('Run type').getAttribute('for')).toBe('kind')
  })
})
