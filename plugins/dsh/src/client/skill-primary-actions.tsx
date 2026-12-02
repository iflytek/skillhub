import type { InstalledSkillList, SkillUseSelection } from '../host/types.js';
import type { RemoteResult } from '@deepseek-ai/dsh-typert-protocol';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { UseSkillButton, type SkillUseServices } from './use-skill.js';
import { Button } from './ui.js';
import { useT } from './use-t.js';
import { zhT } from './strings.js';

type Item = InstalledSkillList['items'][number];
export type SelectSkillUse = (revision: string, namespace: string, slug: string, signal: AbortSignal) => Promise<RemoteResult<SkillUseSelection>>;
function blockedReasons(t: Translate = zhT): Record<Extract<SkillUseSelection, { status: 'blocked' }>['reason'], string> {
  return {
    'no-installation': t('skillhub.ui.blockedNoInstallation'),
    'no-usable-installation': t('skillhub.ui.blockedNoUsableInstallation'),
    'selection-unverified': t('skillhub.ui.blockedSelectionUnverified'),
    'multiple-usable-installations': t('skillhub.ui.blockedMultipleInstallations'),
    'selection-timeout': t('skillhub.ui.blockedSelectionTimeout'),
  };
}
export async function selectSkillItem(select: SelectSkillUse, revision: string, namespace: string, slug: string, signal: AbortSignal, t: Translate = zhT): Promise<string> {
  const response = await select(revision, namespace, slug, signal);
  signal.throwIfAborted();
  if (!response.ok) throw new Error(t('skillhub.ui.sessionOrInstallationChanged'));
  if (response.value.status === 'blocked') throw new Error(blockedReasons(t)[response.value.reason]);
  return response.value.itemKey;
}
/** A local summary is not a claim that DSH can call any particular installation. */
export function skillInstallationSummary(items: Item[], t: Translate = zhT): string {
  if (!items.length) return t('skillhub.ui.notInstalled');
  if (items.some(item => item.state !== 'present')) return t('skillhub.ui.installationPendingVerification');
  if (items.every(item => item.installationState === 'disabled')) return t('skillhub.ui.disabled');
  return t('skillhub.ui.installed');
}
export function SkillPrimaryActions({ items, revision, verified, select, useSkill, onManage, label, summaryVisible = false, onUsed }: {
  items: Item[]; revision: string; verified: boolean; select?: SelectSkillUse; useSkill?: SkillUseServices;
  onManage?(): void; label?: string; summaryVisible?: boolean; onUsed?(): void;
}) {
  const t = useT();
  const identity = items[0];
  const potentiallyUsable = verified && items.some(item => item.state === 'present' && item.installationState !== 'disabled');
  return <div className="astron-sh-primary-actions">
    {potentiallyUsable && identity && select ? <UseSkillButton key={JSON.stringify([revision, identity.namespace, identity.slug])} services={useSkill} revision={revision} label={label ?? t('skillhub.ui.useSkill')} onUsed={onUsed} onHandoff={onUsed}
      resolve={async signal => {
        const key = await selectSkillItem(select, revision, identity.namespace, identity.slug, signal, t);
        if (!items.some(item => item.itemKey === key)) throw new Error(t('skillhub.ui.otherSourceSameNameSkill'));
        return key;
      }} /> : (!summaryVisible || !verified || !select) && <span className="astron-sh-use-reason">{verified ? skillInstallationSummary(items, t) === t('skillhub.ui.disabled') ? t('skillhub.ui.skillDisabled') : t('skillhub.ui.currentInstallationPendingVerification') : t('skillhub.ui.installationStatusPendingVerification')}</span>}
    {onManage && <Button size="sm" variant={potentiallyUsable && select ? 'outline' : 'default'} onClick={onManage}>{t('skillhub.ui.manageInstallation')}</Button>}
  </div>;
}
