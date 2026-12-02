import type { ReactNode } from 'react';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import type { SkillDetail } from '../host/types.js';
import { SkillMetrics } from './skill-card.js';
import { SkillWebsiteLink } from './skill-website-link.js';
import { useT } from './use-t.js';
import { zhT } from './strings.js';

export function DetailMeta({ detail, websiteEnabled, children }: { detail?: SkillDetail; websiteEnabled: boolean; children?: ReactNode }) {
  const t = useT();
  return <div className="astron-sh-detail-meta-row">{detail && <SkillMetrics item={detail} />}{children}<SkillWebsiteLink label={t('skillhub.catalog.officialWebsite')} webUrl={detail?.webUrl} enabled={websiteEnabled} /></div>;
}

export function sourceHost(registry: string, t: Translate = zhT): string {
  try { return new URL(registry ?? '').host; } catch { return t('skillhub.catalog.sourceFallback'); }
}
