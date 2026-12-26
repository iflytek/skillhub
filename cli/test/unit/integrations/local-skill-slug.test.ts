import { expect, test } from 'bun:test'
import { isLocalSkillSlug } from '../../../src/integrations/local-skill-slug'

test('local slug accepts Registry Unicode spellings and rejects unsafe paths', () => {
  for (const slug of ['ab', 'writer', '中文技能', '日本語', '한국어', '🚀-rocket', 'my-技能-v2', 'a'.repeat(64), 'Äb']) {
    expect(isLocalSkillSlug(slug)).toBe(true)
  }
  for (const slug of ['a', 'a'.repeat(65), 'MySkill', 'a--b', '中文--技能', 'a_b', 'a.b', '', '..', '.', '../escape', 'a/b', 'a\\b', '中文 /x', '中文\n']) {
    expect(isLocalSkillSlug(slug)).toBe(false)
  }
})

test('local slug rejects Windows device names only for Windows paths', () => {
  for (const slug of ['con', 'prn', 'aux', 'nul', 'com1', 'lpt9', 'com¹', 'com²', 'com³', 'lpt¹', 'lpt²', 'lpt³']) {
    expect(isLocalSkillSlug(slug, 'win32')).toBe(false)
    expect(isLocalSkillSlug(slug, 'linux')).toBe(true)
  }
})
