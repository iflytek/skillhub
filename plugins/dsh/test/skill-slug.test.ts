import { expect, test } from 'bun:test';
import { isLocalSkillSlug } from '../src/host/skill-slug.js';

test('local host slug rejects Windows device names only for Windows paths', () => {
  for (const slug of ['con', 'prn', 'aux', 'nul', 'com1', 'lpt9', 'com¹', 'com²', 'com³', 'lpt¹', 'lpt²', 'lpt³']) {
    expect(isLocalSkillSlug(slug, 'win32')).toBe(false);
    expect(isLocalSkillSlug(slug, 'linux')).toBe(true);
  }
});
