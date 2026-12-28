import { describe, expect, test } from 'bun:test';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  dshLocalInstallSlugIssue,
  dshLocalInstallSlugMessage,
  dshNativeLocalSlugIssue,
  isDshNativeLocalSlug,
  isSafeLocalPathSegment,
  isWindowsReservedDeviceName,
  localPathSegmentIssue,
  normalizeWindowsDeviceBasename,
  resolveDshLocalInstallTarget,
  resolveSafeLocalInstallTarget
} from '../src/host/skill-slug.js';
import {
  isSafeLocalPathSegment as cliIsSafeLocalPathSegment,
  isWindowsReservedDeviceName as cliIsWindowsReservedDeviceName,
  localPathSegmentIssue as cliLocalPathSegmentIssue,
  normalizeWindowsDeviceBasename as cliNormalizeWindowsDeviceBasename,
  resolveSafeLocalInstallTarget as cliResolveSafeLocalInstallTarget
} from '../../../cli/src/shared/local-slug-safety.js';

const root = resolve(tmpdir(), 'skillhub-root');
const paritySlugs = [
  'writer', 'a', 'a'.repeat(128), 'a'.repeat(220), '中文技能', 'MySkill', 'a_b', 'a.b', 'a..b', 'a.', 'a ',
  'con', 'CON', 'con.', 'con ', 'con.txt', 'con .txt', 'com1', 'com1.', 'com¹', 'com¹.', 'CONIN$', 'CONOUT$',
  'console', 'com0', 'com10', '', '.', '..', '../evil', './skill', '/etc/passwd', 'C:\\Windows', 'nested/skill',
  'a\\b', 'a\u0000b', 'a<b', 'a:b', 'a|b', 'a?b', 'a*b'
];

describe('DSH path-safety parity with the shared CLI helper', () => {
  test.each(['linux', 'win32'] as const)('matches CLI path-safety and Windows device rules on %s', platform => {
    for (const slug of paritySlugs) {
      expect(isSafeLocalPathSegment(slug, platform), slug).toBe(cliIsSafeLocalPathSegment(slug, platform));
      expect(localPathSegmentIssue(slug, platform), slug).toBe(cliLocalPathSegmentIssue(slug, platform));
      expect(isWindowsReservedDeviceName(slug), slug).toBe(cliIsWindowsReservedDeviceName(slug));
      expect(normalizeWindowsDeviceBasename(slug), slug).toBe(cliNormalizeWindowsDeviceBasename(slug));
      // Resolution uses the host node:path implementation; only compare it when the simulated
      // platform is the host platform. Cross-platform checks stay on the platform-parameterized
      // safety predicates (for example "a:b" is drive-relative on a win32 host path module).
      if (platform !== process.platform) continue;
      if (isSafeLocalPathSegment(slug, platform)) {
        expect(resolveSafeLocalInstallTarget(root, slug, platform), slug)
          .toBe(cliResolveSafeLocalInstallTarget(root, slug, platform));
      } else {
        expect(() => resolveSafeLocalInstallTarget(root, slug, platform), slug).toThrow();
        expect(() => cliResolveSafeLocalInstallTarget(root, slug, platform), slug).toThrow();
      }
    }
  });
});

describe('DSH native local eligibility', () => {
  test.each(['a', 'writer', 'my-skill', 'work-2', 'a'.repeat(65), 'a'.repeat(128)])('accepts ASCII kebab-case %s', slug => {
    expect(isDshNativeLocalSlug(slug, 'linux')).toBe(true);
    expect(isDshNativeLocalSlug(slug, 'win32')).toBe(true);
    expect(dshLocalInstallSlugIssue(slug, 'linux')).toBeUndefined();
    expect(dshLocalInstallSlugIssue(slug, 'win32')).toBeUndefined();
  });

  test('keeps Linux con/com1 legal while Windows rejects reserved device names', () => {
    for (const slug of ['con', 'com1', 'lpt9']) {
      expect(isDshNativeLocalSlug(slug, 'linux'), slug).toBe(true);
      expect(dshLocalInstallSlugIssue(slug, 'linux'), slug).toBeUndefined();
      expect(isDshNativeLocalSlug(slug, 'win32'), slug).toBe(false);
      expect(dshNativeLocalSlugIssue(slug, 'win32'), slug).toContain('Windows 保留设备名');
      expect(dshLocalInstallSlugIssue(slug, 'win32'), slug).toMatch(/Windows/);
    }
    // CONIN$/CONOUT$ are reserved Windows device names and also outside DSH kebab-case names.
    for (const slug of ['conin$', 'conout$']) {
      expect(isSafeLocalPathSegment(slug, 'linux'), slug).toBe(true);
      expect(isSafeLocalPathSegment(slug, 'win32'), slug).toBe(false);
      expect(isDshNativeLocalSlug(slug, 'linux'), slug).toBe(false);
      expect(isDshNativeLocalSlug(slug, 'win32'), slug).toBe(false);
    }
  });

  test.each(['中文技能', 'MySkill', 'a_b', 'a.b', 'a.', 'a ', 'con.', 'con ', 'con.txt', 'com1.', 'com¹.', 'a--b', '-a', 'a-'])(
    'rejects %p on every platform', slug => {
      expect(isDshNativeLocalSlug(slug, 'linux')).toBe(false);
      expect(isDshNativeLocalSlug(slug, 'win32')).toBe(false);
      expect(dshLocalInstallSlugIssue(slug, 'linux')).not.toBeUndefined();
      expect(dshLocalInstallSlugIssue(slug, 'win32')).not.toBeUndefined();
    }
  );

  test('enforces 1..128 length, path safety and absolute roots', () => {
    expect(isDshNativeLocalSlug('a'.repeat(129), 'linux')).toBe(false);
    expect(dshNativeLocalSlugIssue('a'.repeat(129), 'linux')).toContain('128');
    expect(dshLocalInstallSlugIssue('../evil', 'linux')).toContain('path separators');
    expect(dshLocalInstallSlugIssue('a/b', 'win32')).toContain('path separators');
    expect(isSafeLocalPathSegment('a:b', 'linux')).toBe(true);
    expect(isSafeLocalPathSegment('a:b', 'win32')).toBe(false);
    expect(() => resolveDshLocalInstallTarget('relative/root', 'writer', 'linux')).toThrow('ASCII');
    expect(() => resolveDshLocalInstallTarget(root, '../evil', 'linux')).toThrow('path separators');
    expect(() => resolveDshLocalInstallTarget(root, 'con', 'win32')).toThrow(/Windows/);
    expect(resolveDshLocalInstallTarget(root, 'con', 'linux')).toBe(join(root, 'con'));
  });

  test('actionable errors name ASCII kebab-case names and metadata.display-name', () => {
    for (const slug of ['中文技能', 'MySkill', 'a.', 'con']) {
      const message = dshLocalInstallSlugMessage(dshLocalInstallSlugIssue(slug, 'linux')!);
      expect(message).toContain('ASCII kebab-case');
      expect(message).toContain('metadata.display-name');
      expect(message).toContain('Unicode');
    }
  });
});
