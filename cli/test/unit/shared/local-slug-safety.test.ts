import { describe, expect, test } from 'bun:test'
import { tmpdir } from 'node:os'
import { join, resolve, sep } from 'node:path'
import {
  isSafeLocalPathSegment,
  isWindowsReservedDeviceName,
  localPathSegmentIssue,
  normalizeWindowsDeviceBasename,
  resolveSafeLocalInstallTarget
} from '../../../src/shared/local-slug-safety'

const windowsReserved = [
  'con', 'CON', 'prn', 'aux', 'nul',
  ...Array.from({ length: 9 }, (_, index) => `com${index + 1}`),
  ...Array.from({ length: 9 }, (_, index) => `lpt${index + 1}`),
  'com¹', 'com²', 'com³', 'lpt¹', 'lpt²', 'lpt³', 'CONIN$', 'CONOUT$'
]
const root = resolve(tmpdir(), 'skillhub-root')

describe('local path segment safety', () => {
  test.each(['中文技能', '中文-技能', 'éclair', 'a', 'my-skill', 'a'.repeat(65), 'a'.repeat(128), 'a'.repeat(220), 'MySkill', 'a_b', 'a.b', 'a..b'])(
    'accepts safe single segment %s on every platform', slug => {
      expect(isSafeLocalPathSegment(slug, 'linux'), slug).toBe(true)
      expect(isSafeLocalPathSegment(slug, 'win32'), slug).toBe(true)
    }
  )

  test('keeps Linux con/com1 legal while Windows rejects reserved device names', () => {
    for (const slug of ['con', 'com1', 'lpt9', 'conin$', 'conout$']) {
      expect(isSafeLocalPathSegment(slug, 'linux'), slug).toBe(true)
      expect(isSafeLocalPathSegment(slug, 'win32'), slug).toBe(false)
    }
  })

  test.each([
    ['', 'empty'], ['.', 'must not be "." or ".."'], ['..', 'must not be "." or ".."'],
    ['../evil', 'path separator'], ['./skill', 'path separator'], ['/etc/passwd', 'absolute'],
    ['nested/skill', 'path separator'], ['nested\\skill', 'path separator'],
    ['a\u0000b', 'control'], ['a\nb', 'control'], ['a\u007fb', 'control'], ['a\u0085b', 'control']
  ] as const)('rejects %p (%s) on both platforms', (slug, reason) => {
    for (const platform of ['linux', 'win32'] as const) {
      expect(localPathSegmentIssue(slug, platform), slug).toContain(reason)
      expect(isSafeLocalPathSegment(slug, platform), slug).toBe(false)
    }
  })

  test('rejects drive-qualified, backslash, Windows-forbidden and trailing dot/space names', () => {
    for (const platform of ['linux', 'win32'] as const) {
      expect(localPathSegmentIssue('C:\\Windows', platform)).toMatch(/absolute|path separators/)
      expect(localPathSegmentIssue('C:/Windows', platform)).toMatch(/absolute|path separators/)
    }
    for (const slug of ['a<b', 'a>b', 'a:b', 'a"b', 'a|b', 'a?b', 'a*b']) {
      expect(localPathSegmentIssue(slug, 'linux'), slug).toBeUndefined()
      expect(localPathSegmentIssue(slug, 'win32'), slug).toContain('reserved by Windows')
    }
    for (const slug of ['a.', 'a ', 'con.', 'con ', 'com1.', 'com¹.', 'a..']) {
      expect(localPathSegmentIssue(slug, 'linux'), slug).toBeUndefined()
      expect(localPathSegmentIssue(slug, 'win32'), slug).toContain('must not end with a dot or space')
    }
  })

  test.each(windowsReserved)('rejects Windows reserved device name %s on win32', slug => {
    expect(isWindowsReservedDeviceName(slug)).toBe(true)
    expect(localPathSegmentIssue(slug, 'win32')).toContain('reserved Windows device name')
  })

  test.each(['con.txt', 'CON .txt', 'con..txt', 'com1.log', 'com¹.txt', 'conin$.txt', 'conout$.data'])('normalizes reserved Windows basename %p', slug => {
    expect(isWindowsReservedDeviceName(slug)).toBe(true)
  })

  test('normalization trims trailing dots/spaces, takes the first extension prefix and lowercases', () => {
    expect(normalizeWindowsDeviceBasename('CON')).toBe('con')
    expect(normalizeWindowsDeviceBasename(' con ')).toBe(' con')
    expect(normalizeWindowsDeviceBasename('con .txt')).toBe('con')
    expect(normalizeWindowsDeviceBasename('com¹.')).toBe('com¹')
    expect(normalizeWindowsDeviceBasename('COM1..backup')).toBe('com1')
    expect(normalizeWindowsDeviceBasename('console.txt')).toBe('console')
  })

  test.each(['console', 'com0', 'com10', 'lpt0', 'con-artist', '中文技能', 'a..b'])('does not treat %s as a Windows device name', slug => {
    expect(isWindowsReservedDeviceName(slug)).toBe(false)
    expect(isSafeLocalPathSegment(slug, 'win32')).toBe(true)
  })
})

describe('resolveSafeLocalInstallTarget', () => {
  test('resolves a validated segment directly under root and preserves Unicode', () => {
    expect(resolveSafeLocalInstallTarget(root, '中文技能', 'linux')).toBe(join(root, '中文技能'))
    expect(resolveSafeLocalInstallTarget(`${root}${sep}`, 'con', 'linux')).toBe(join(root, 'con'))
    expect(resolveSafeLocalInstallTarget(root, 'a'.repeat(220), 'linux')).toBe(join(root, 'a'.repeat(220)))
  })

  test.each(['', '.', '..', '../evil', '/etc/passwd', 'a/b', 'a\\b', 'a\u0000b'])('rejects unsafe segment %p', slug => {
    expect(() => resolveSafeLocalInstallTarget(root, slug, 'linux')).toThrow()
  })

  test('applies Windows device rules only on win32 and requires an absolute contained root', () => {
    expect(() => resolveSafeLocalInstallTarget(root, 'con', 'win32')).toThrow('reserved Windows device name')
    expect(() => resolveSafeLocalInstallTarget(root, 'a.', 'win32')).toThrow('dot or space')
    expect(resolveSafeLocalInstallTarget(root, 'con', 'linux')).toBe(join(root, 'con'))
    expect(() => resolveSafeLocalInstallTarget('relative/root', 'skill', 'linux')).toThrow('must be absolute')
    expect(resolveSafeLocalInstallTarget(`${root}${sep}nested${sep}..`, 'skill', 'linux')).toBe(join(root, 'skill'))
  })
})
