import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';

const builtInLabelKeys: Record<string, string> = {
  official: 'skillhub.catalog.labelOfficial',
  'ai-competition': 'skillhub.catalog.labelAiCompetition',
  'ai competition': 'skillhub.catalog.labelAiCompetition',
  aicompetition: 'skillhub.catalog.labelAiCompetition',
  'aicomp-2026': 'skillhub.catalog.labelAicomp2026',
  coding: 'skillhub.catalog.labelCoding',
  automation: 'skillhub.catalog.labelAutomation',
  productivity: 'skillhub.catalog.labelProductivity',
  entertainment: 'skillhub.catalog.labelEntertainment',
  image: 'skillhub.catalog.labelImage',
  communication: 'skillhub.catalog.labelCommunication',
  health: 'skillhub.catalog.labelHealth',
};

/** Translate only known built-ins; the original slug remains the API filter. */
export function catalogLabel(item: { slug: string; displayName?: string }, t: Translate = zhT) {
  const name = item.displayName?.trim() || undefined;
  if (name && /\p{Script=Han}/u.test(name)) return name;
  const key = builtInLabelKeys[item.slug.toLowerCase()] ?? builtInLabelKeys[name?.toLowerCase() ?? ''];
  return key ? t(key) : name ?? item.slug;
}
