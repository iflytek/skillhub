import { basename, isAbsolute, relative, resolve, sep } from 'node:path';

/**
 * Kept local for synchronous Host checks; mirrors cli/src/shared/local-slug-safety.ts.
 * DSH native eligibility is narrower than generic local path safety: only ASCII kebab-case
 * names accepted by the DSH skill format (1..128) may enter the native install lifecycle.
 */
const windowsReservedDeviceNames: ReadonlySet<string> = new Set([
  'con', 'prn', 'aux', 'nul',
  ...Array.from({ length: 9 }, (_, index) => `com${index + 1}`),
  ...Array.from({ length: 9 }, (_, index) => `lpt${index + 1}`),
  'com¹', 'com²', 'com³', 'lpt¹', 'lpt²', 'lpt³',
  'conin$', 'conout$'
]);

const legacyLocalSlug = /^[a-zA-Z0-9][a-zA-Z0-9._-]*$/;
const dshSkillName = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;

export const DSH_LOCAL_SLUG_GUIDANCE = '当前 DSH 本地安装仅支持 ASCII kebab-case slug（1–128 字符）。'
  + '请将 SKILL.md 的 name 改为 ASCII kebab-case（例如 writer），并用 metadata.display-name 提供中文展示名；'
  + 'Unicode 本地目录管理待后续支持。';

export function normalizeWindowsDeviceBasename(value: string): string {
  const withoutTrailing = value.replace(/[. ]+$/u, '');
  const beforeExtension = withoutTrailing.split('.')[0] ?? '';
  return beforeExtension.replace(/[ ]+$/u, '').toLowerCase();
}

export function isWindowsReservedDeviceName(value: string): boolean {
  return windowsReservedDeviceNames.has(normalizeWindowsDeviceBasename(value));
}

export function localPathSegmentIssue(value: string, platform: NodeJS.Platform = process.platform): string | undefined {
  if (typeof value !== 'string' || value.length === 0) return 'path segment is empty';
  if (value === '.' || value === '..') return 'path segment must not be "." or ".."';
  if (isAbsolute(value)) return 'path segment must not be absolute';
  if (value.includes('/') || value.includes('\\')) return 'path segment must not contain path separators';
  if (/[\p{Cc}]/u.test(value)) return 'path segment must not contain control characters';
  if (platform === 'win32') {
    if (/[<>:"|?*]/u.test(value)) return 'path segment contains characters reserved by Windows';
    if (/[. ]$/u.test(value)) return 'path segment must not end with a dot or space on Windows';
    if (isWindowsReservedDeviceName(value)) return 'path segment is a reserved Windows device name';
  }
  return undefined;
}

export function isSafeLocalPathSegment(value: string, platform: NodeJS.Platform = process.platform): boolean {
  return localPathSegmentIssue(value, platform) === undefined;
}

export function resolveSafeLocalInstallTarget(
  root: string,
  slug: string,
  platform: NodeJS.Platform = process.platform
): string {
  const issue = localPathSegmentIssue(slug, platform);
  if (issue) throw new Error(`unsafe local installation slug: ${issue}`);
  if (!isAbsolute(root)) throw new Error('install target root must be absolute');
  const rootPath = resolve(root);
  const target = resolve(rootPath, slug);
  const offset = relative(rootPath, target);
  if (basename(target) !== slug || offset !== slug || isAbsolute(offset) || offset === '..' || offset.startsWith(`..${sep}`)) {
    throw new Error('install target escapes its root');
  }
  return target;
}

export function dshNativeLocalSlugIssue(value: string, platform: NodeJS.Platform = process.platform): string | undefined {
  if (!legacyLocalSlug.test(value)) return '仅支持 ASCII 字母、数字、点、下划线和连字符';
  if (!dshSkillName.test(value)) return '必须为 ASCII 小写 kebab-case（小写字母/数字，连字符分段）';
  if (value.length > 128) return '长度必须不超过 128 个字符';
  if (platform === 'win32' && isWindowsReservedDeviceName(value)) return '不能使用 Windows 保留设备名';
  return undefined;
}

export function isDshNativeLocalSlug(value: string, platform: NodeJS.Platform = process.platform): boolean {
  return value.length >= 1 && value.length <= 128
    && legacyLocalSlug.test(value) && dshSkillName.test(value)
    && (platform !== 'win32' || !isWindowsReservedDeviceName(value));
}

export function dshLocalInstallSlugIssue(slug: string, platform: NodeJS.Platform = process.platform): string | undefined {
  return localPathSegmentIssue(slug, platform) ?? dshNativeLocalSlugIssue(slug, platform);
}

export function dshLocalInstallSlugMessage(issue: string): string {
  return `安装目标 slug 无效：${issue}。${DSH_LOCAL_SLUG_GUIDANCE}`;
}

export function resolveDshLocalInstallTarget(
  root: string,
  slug: string,
  platform: NodeJS.Platform = process.platform
): string {
  const issue = dshLocalInstallSlugIssue(slug, platform);
  if (issue) throw new Error(dshLocalInstallSlugMessage(issue));
  try {
    return resolveSafeLocalInstallTarget(root, slug, platform);
  } catch (error) {
    throw new Error(`安装目标路径无效：${error instanceof Error ? error.message : String(error)}。${DSH_LOCAL_SLUG_GUIDANCE}`);
  }
}
