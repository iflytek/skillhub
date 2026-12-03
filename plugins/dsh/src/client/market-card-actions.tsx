import type { InstalledSkillList } from '../host/types.js';
import type { InstalledServices } from './installed-skills.js';
import { SkillPrimaryActions } from './skill-primary-actions.js';
import { Icon } from './skill-card.js';
import { Button } from './ui.js';
import { useT } from './use-t.js';

export function MarketCardActions({ records, services, sourceRevision, verified, onInstall, onManage, label, presentation = 'action' }: {
  records: InstalledSkillList['items']; services?: InstalledServices; sourceRevision: string; verified: boolean;
  onInstall(): void; onManage?(): void; label?: string; presentation?: 'action' | 'status';
}) {
  const t = useT();
  if (!records.length) return <Button size="sm" variant="outline" disabled={!verified || !services} onClick={onInstall}><Icon name="download" />{t('skillhub.catalog.install')}</Button>;
  if (presentation === 'status') {
    const state = verified && records.every(item => item.state === 'present')
      ? (records.every(item => item.installationState === 'disabled') ? 'disabled' : 'installed')
      : 'unverified';
    const summary = state === 'installed' ? t('skillhub.catalog.installed') : state === 'disabled' ? t('skillhub.catalog.disabled') : t('skillhub.catalog.installPendingVerification');
    return <span className="astron-sh-market-state" data-state={state}><Icon name={state === 'installed' ? 'check' : state === 'disabled' ? 'eye-off' : 'warning'} />{summary}</span>;
  }
  const usable = verified && services?.management?.selectSkillUse && records.some(item => item.state === 'present' && item.installationState !== 'disabled');
  if (!usable && onManage) return <Button size="sm" variant="outline" onClick={onManage}>{t('skillhub.catalog.viewDetails')}</Button>;
  return <SkillPrimaryActions items={records} revision={sourceRevision} verified={verified} select={services?.management?.selectSkillUse} useSkill={services?.skillUse} label={label ?? t('skillhub.catalog.use')} summaryVisible={false} />;
}
