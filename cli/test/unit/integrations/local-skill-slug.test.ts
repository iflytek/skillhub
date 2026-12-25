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
