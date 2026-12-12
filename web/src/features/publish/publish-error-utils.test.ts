import { describe, expect, it } from 'vitest'
import {
  extractPrecheckWarnings,
  isFrontmatterFailureMessage,
  isPrecheckConfirmationMessage,
  isPrecheckFailureMessage,
  isVersionExistsMessage,
  selectionCandidates,
} from './publish-error-utils'

describe('publish-error-utils', () => {
  it('detects confirmation-required warnings in English', () => {
    expect(isPrecheckConfirmationMessage('Pre-publish warnings require confirmation before publishing:\n- warning')).toBe(true)
  })

  it('detects confirmation-required warnings in Chinese', () => {
    expect(isPrecheckConfirmationMessage('预发布发现以下风险提醒，确认后仍可继续发布：\n- 风险提醒')).toBe(true)
  })

  it('extracts warning lines from a confirmation message', () => {
    expect(extractPrecheckWarnings(
      'Pre-publish warnings require confirmation before publishing:\n- Disallowed file extension: malware.exe\n- SKILL.md line 5 contains a value that looks like a secret or token.'
    )).toEqual([
      'Disallowed file extension: malware.exe',
      'SKILL.md line 5 contains a value that looks like a secret or token.',
    ])
  })

  it('keeps existing blocking precheck detection', () => {
    expect(isPrecheckFailureMessage('Pre-publish validation failed: validator blocked publish')).toBe(true)
  })

  it('keeps version and frontmatter detection helpers', () => {
    expect(isVersionExistsMessage('Version already exists')).toBe(true)
    expect(isFrontmatterFailureMessage('Invalid SKILL.md frontmatter')).toBe(true)
  })
})

describe('selectionCandidates', () => {
  const conflict = (data: unknown, errorCode = 'error.skill.selectionRequired', status = 409) => ({ status, errorCode, data })

  it('reads the candidates the server sent with a selection-required error', () => {
    expect(selectionCandidates(conflict({ candidates: [{ skillId: 202, displayName: 'A', visibility: 'PUBLIC' }] })))
      .toEqual([{ skillId: 202, displayName: 'A', visibility: 'PUBLIC' }])
  })

  it('ignores other errors and malformed data', () => {
    expect(selectionCandidates(conflict({ candidates: [{ skillId: 202 }] }, 'error.request.conflict'))).toBeNull()
    expect(selectionCandidates(conflict({ candidates: [{ skillId: 202 }] }, undefined, 400))).toBeNull()
    expect(selectionCandidates(conflict({ candidates: [{ skillId: '202' }, { skillId: -1 }] }))).toBeNull()
    expect(selectionCandidates(conflict(null))).toBeNull()
    expect(selectionCandidates(undefined)).toBeNull()
  })
})
