/**
 * SkillHub DSH plugin UI string dictionary.
 *
 * `zh` is the baseline; `en` must carry exactly the same keys (type-checked
 * through `Record<SkillHubKey, string>`). Keys use a stable `skillhub.<area>.<name>`
 * scheme and are consumed through `ctx.locale.bind('skillhub')`.
 */
export const zh = {
  // index / catalog bootstrap
  'skillhub.sourceUnavailable': '来源不可用，请检查插件设置。',
} as const;

export type SkillHubKey = keyof typeof zh;

export const en: Record<SkillHubKey, string> = {
  'skillhub.sourceUnavailable': 'Source unavailable, please check the plugin settings.',
};
