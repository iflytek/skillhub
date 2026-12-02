import type { InstalledSkillList } from '../host/types.js';
import { CardDescription } from './ui.js';
import { useT } from './use-t.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';

type Item = InstalledSkillList['items'][number];
export function installedCardVersions(items: Item[], t: Translate = zhT) {
  if (items[0]?.sourceKind === 'local-import') {
    const scopes = [...new Set(items.map(item => item.scope === 'user' ? t('skillhub.install.allProjects') : t('skillhub.install.thisProjectOnly')))].join(' · ');
    return { label: scopes, title: scopes };
  }
  const versions = [...new Set(items.map(item => item.version))];
  return { label: versions.length === 1 ? `v${versions[0]}` : `${t('skillhub.install.multipleVersions')} · ${versions.map(version => `v${version}`).join(' / ')}`,
    title: items.map(item => `${item.scope === 'user' ? t('skillhub.install.allProjects') : t('skillhub.install.thisProjectOnly')} · v${item.version}`).join('; ') };
}
export function InstalledCardMetadata({ items, compact = false }: { items: Item[]; compact?: boolean }) {
  const t = useT();
  const identity = items[0];
  if (!identity) return null;
  const versions = installedCardVersions(items, t);
  return <CardDescription className="skillhub-installed-version" title={identity.sourceKind === 'local-import' ? versions.title : `@${identity.namespace}/${identity.slug} · ${versions.title}`}>
    {compact ? identity.sourceKind === 'local-import' ? t('skillhub.install.localSkill') : versions.label : identity.sourceKind === 'local-import' ? versions.label : `${versions.label} · @${identity.namespace}/${identity.slug}`}
  </CardDescription>;
}
