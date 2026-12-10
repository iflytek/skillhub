import { zh as accountZh, en as accountEn } from './locales/account.js';
import { zh as catalogZh, en as catalogEn } from './locales/catalog.js';
import { zh as installZh, en as installEn } from './locales/install.js';
import { zh as mgmtZh, en as mgmtEn } from './locales/mgmt.js';
import { zh as uiZh, en as uiEn } from './locales/ui.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';

/**
 * SkillHub DSH plugin UI string dictionary.
 *
 * Merges the per-area dictionaries under `locales/` plus the bootstrap and
 * index keys below, then registers the result under the `'skillhub'` locale
 * namespace through `ctx.locale.register`. Key parity is verified by
 * `test/locale-parity.test.ts`.
 */
const base = {
  'skillhub.sourceUnavailable': '来源不可用，请检查插件设置。',
  'skillhub.sessionUnavailable': '当前会话不可用。',
  'skillhub.sessionClosed': '当前会话已关闭。',
  'skillhub.sessionClosedReopen': '当前会话已关闭，请重新打开会话。',
  'skillhub.sessionClosedSearch': '当前会话已关闭，请重新搜索技能。',
  'skillhub.sessionChanged': '当前会话已变化。',
  'skillhub.sessionServiceUnavailable': '当前会话服务不可用，请重新打开会话。',
  'skillhub.skillCenter': '技能中心',
  'skillhub.skillCenterUnavailable': '技能中心暂不可用。',
  'skillhub.newConversationNotReady': '新对话尚未就绪，请重试。',
  'skillhub.cannotReadInstallRecord': '无法读取当前安装记录。',
  'skillhub.cannotReadSkillContext': '无法读取技能上下文。',
  'skillhub.sourceChanged': '来源已变化，请重新读取详情。',
  'skillhub.sourceOrInstallChanged': '来源或安装记录已变化，请重试。',
  'skillhub.installSelectionExpired': '此安装选择已过期，请在当前会话重新搜索技能。',
  'skillhub.searchFromSkillCenter': '请从技能中心重新搜索。',
  'skillhub.openSkillCenterFirst': '请先打开技能中心。',
  'skillhub.returnToOriginalSession': '请回到原会话后重试。',
} satisfies Record<string, string>;

const baseEn: Record<keyof typeof base, string> = {
  'skillhub.sourceUnavailable': 'Source unavailable, please check the plugin settings.',
  'skillhub.sessionUnavailable': 'The current session is unavailable.',
  'skillhub.sessionClosed': 'The current session is closed.',
  'skillhub.sessionClosedReopen': 'The current session is closed; please reopen it.',
  'skillhub.sessionClosedSearch': 'The current session is closed; please search for the skill again.',
  'skillhub.sessionChanged': 'The current session has changed.',
  'skillhub.sessionServiceUnavailable': 'The session service is unavailable; please reopen the session.',
  'skillhub.skillCenter': 'Skill Center',
  'skillhub.skillCenterUnavailable': 'Skill Center is temporarily unavailable.',
  'skillhub.newConversationNotReady': 'The new conversation is not ready yet; please retry.',
  'skillhub.cannotReadInstallRecord': 'Cannot read the current installation record.',
  'skillhub.cannotReadSkillContext': 'Cannot read the skill context.',
  'skillhub.sourceChanged': 'The source has changed; please reload the details.',
  'skillhub.sourceOrInstallChanged': 'The source or installation record has changed; please retry.',
  'skillhub.installSelectionExpired': 'This installation selection has expired; please search for the skill again in the current session.',
  'skillhub.searchFromSkillCenter': 'Please search again from Skill Center.',
  'skillhub.openSkillCenterFirst': 'Please open Skill Center first.',
  'skillhub.returnToOriginalSession': 'Please return to the original session and retry.',
};

export const zh: Record<string, string> = {
  ...base,
  ...accountZh,
  ...catalogZh,
  ...installZh,
  ...mgmtZh,
  ...uiZh,
};

export const en: Record<string, string> = {
  ...baseEn,
  ...accountEn,
  ...catalogEn,
  ...installEn,
  ...mgmtEn,
  ...uiEn,
};

/**
 * Zh-fallback translator used as the default `t` for non-component helpers so
 * callers without a translator (e.g. unit tests) still resolve to the zh
 * baseline rather than crashing.
 */
export const zhT: Translate = (key, params) => {
  const template = zh[key] ?? String(key);
  if (!params) return template;
  return template.replace(/\{(\w+)\}/g, (_, name: string) => String(params[name] ?? ''));
};
