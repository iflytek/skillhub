import { basename, isAbsolute, relative, resolve, sep } from 'node:path'

/**
 * Local installation path safety. This is intentionally narrower than the Registry slug
 * contract: the server remains authoritative for slug length and character rules, while
 * local paths only require one safe directory segment plus the platform's Windows device-name
 * rules. It therefore accepts Unicode, long server-validated slugs, DSH local-import names
 * (1..128) and legacy ASCII names without re-imposing Registry 2..64 limits.
 */
const windowsReservedDeviceNames: ReadonlySet<string> = new Set([
  'con', 'prn', 'aux', 'nul',
  ...Array.from({ length: 9 }, (_, index) => `com${index + 1}`),
  ...Array.from({ length: 9 }, (_, index) => `lpt${index + 1}`),
  'com¹', 'com²', 'com³', 'lpt¹', 'lpt²', 'lpt³',
  'conin$', 'conout$'
])

/** Windows resolves reserved names by ignoring trailing dots/spaces and the first extension. */
export function normalizeWindowsDeviceBasename(value: string): string {
  const withoutTrailing = value.replace(/[. ]+$/u, '')
  const beforeExtension = withoutTrailing.split('.')[0] ?? ''
  return beforeExtension.replace(/[ ]+$/u, '').toLowerCase()
}

export function isWindowsReservedDeviceName(value: string): boolean {
  return windowsReservedDeviceNames.has(normalizeWindowsDeviceBasename(value))
}

export function localPathSegmentIssue(value: string, platform: NodeJS.Platform = process.platform): string | undefined {
  if (typeof value !== 'string' || value.length === 0) return 'path segment is empty'
  if (value === '.' || value === '..') return 'path segment must not be "." or ".."'
  if (isAbsolute(value)) return 'path segment must not be absolute'
  if (value.includes('/') || value.includes('\\')) return 'path segment must not contain path separators'
  if (/[\p{Cc}]/u.test(value)) return 'path segment must not contain control characters'
  if (platform === 'win32') {
    if (/[<>:"|?*]/u.test(value)) return 'path segment contains characters reserved by Windows'
    if (/[. ]$/u.test(value)) return 'path segment must not end with a dot or space on Windows'
    if (isWindowsReservedDeviceName(value)) return 'path segment is a reserved Windows device name'
  }
  return undefined
}

export function isSafeLocalPathSegment(value: string, platform: NodeJS.Platform = process.platform): boolean {
  return localPathSegmentIssue(value, platform) === undefined
}

export function assertSafeLocalPathSegment(value: string, platform: NodeJS.Platform = process.platform): void {
  const issue = localPathSegmentIssue(value, platform)
  if (issue) throw new Error(`unsafe local installation slug: ${issue}`)
}

/** Resolve a validated single segment directly under an absolute root and prove containment. */
export function resolveSafeLocalInstallTarget(
  root: string,
  slug: string,
  platform: NodeJS.Platform = process.platform
): string {
  assertSafeLocalPathSegment(slug, platform)
  if (!isAbsolute(root)) throw new Error('install target root must be absolute')
  const rootPath = resolve(root)
  const target = resolve(rootPath, slug)
  const offset = relative(rootPath, target)
  if (basename(target) !== slug || offset !== slug || isAbsolute(offset) || offset === '..' || offset.startsWith(`..${sep}`)) {
    throw new Error('install target escapes its root')
  }
  return target
}
