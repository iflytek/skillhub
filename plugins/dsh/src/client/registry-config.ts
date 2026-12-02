import type { SkillHubConfig } from '../host/types.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zh } from './locales/mgmt.js';

function msg(key: string, t?: Translate): string {
  return t ? t(key) : (zh[key] ?? key);
}

export type SavedRegistry = NonNullable<SkillHubConfig['savedRegistries']>[number];

/** Match RegistryAdapter's canonical URL without inventing additional source aliases. */
export function registryAddress(value: string, t?: Translate): string {
  let url: URL;
  try { url = new URL(value.trim()); } catch { throw new Error(msg('skillhub.mgmt.invalidRegistryAddress', t)); }
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) {
    throw new Error(msg('skillhub.mgmt.invalidRegistryAddressDetails', t));
  }
  return url.href.replace(/\/+$/u, '');
}
export function sameRegistry(left: string | undefined, right: string | undefined): boolean {
  if (!left?.trim() || !right?.trim()) return false;
  try { return registryAddress(left) === registryAddress(right); } catch { return left.trim() === right.trim(); }
}
export function savedRegistryOptions(config: { registryUrl: string; savedRegistries?: readonly SavedRegistry[] }, t?: Translate): SavedRegistry[] {
  const entries = [...(config.savedRegistries ?? [])];
  if (config.registryUrl.trim() && !entries.some(entry => sameRegistry(entry.url, config.registryUrl))) {
    entries.unshift({ name: msg('skillhub.mgmt.currentSource', t), url: config.registryUrl.trim() });
  }
  return entries;
}
/** Indexes always refer to savedRegistries; the legacy current address has no saved index. */
export function registryChoices(config: Pick<SkillHubConfig, 'registryUrl' | 'savedRegistries'>, t?: Translate): (SavedRegistry & { savedIndex: number | null })[] {
  const entries = (config.savedRegistries ?? []).map((entry, savedIndex) => ({ ...entry, savedIndex }));
  return config.registryUrl.trim() && !entries.some(entry => sameRegistry(entry.url, config.registryUrl))
    ? [{ name: msg('skillhub.mgmt.unnamedSource', t), url: config.registryUrl.trim(), savedIndex: null }, ...entries] : entries;
}
/** Preserve a legacy address only when the user edits/selects, never on initial read. */
export function preserveCurrentRegistry(config: SkillHubConfig, t?: Translate): SkillHubConfig {
  const legacy = registryChoices(config, t).find(entry => entry.savedIndex === null);
  return legacy ? { ...config, savedRegistries: [...(config.savedRegistries ?? []), { name: legacy.name, url: legacy.url }] } : config;
}
export class RegistryConfigError extends Error {
  constructor(message: string, readonly savedIndex?: number) { super(message); }
}
export function editSavedRegistry(config: SkillHubConfig, index: number, next?: SavedRegistry): SkillHubConfig {
  const entries = [...(config.savedRegistries ?? [])];
  const current = entries[index];
  if (!current) return config;
  if (next) entries[index] = next;
  else entries.splice(index, 1);
  return { ...config, savedRegistries: entries,
    registryUrl: sameRegistry(config.registryUrl, current.url) ? next?.url ?? '' : config.registryUrl };
}
export function validateRegistryConfig(config: SkillHubConfig, t?: Translate): SkillHubConfig {
  const registryUrl = config.registryUrl.trim();
  const seen = new Set<string>();
  const savedRegistries = (config.savedRegistries ?? []).map((entry, savedIndex) => {
    try {
    const name = entry.name.trim();
    if (!name) throw new Error(msg('skillhub.mgmt.sourceNameRequired', t));
    const url = registryAddress(entry.url, t);
    if (seen.has(url)) throw new Error(msg('skillhub.mgmt.sourceAddressDuplicate', t));
    seen.add(url);
    return { name, url };
    } catch (error) { throw new RegistryConfigError(error instanceof Error ? error.message : msg('skillhub.mgmt.checkSourceAddress', t), savedIndex); }
  });
  if (registryUrl) {
    try { registryAddress(registryUrl, t); } catch (error) { throw new RegistryConfigError(error instanceof Error ? error.message : msg('skillhub.mgmt.checkSourceAddress', t)); }
  }
  return { ...config, registryUrl, savedRegistries };
}
