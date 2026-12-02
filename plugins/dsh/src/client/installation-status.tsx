import type { ConversationSearchResult } from '../host/search-result.js';
import { readableDate } from './skill-presentation.js';
import { useT } from './use-t.js';

type Installation = NonNullable<ConversationSearchResult['items'][number]['installation']>;

export function InstallationStatus({ installation, pending = false, snapshot = false, hideEmpty = false }: {
  installation?: Installation; pending?: boolean; snapshot?: boolean; hideEmpty?: boolean;
}) {
  const t = useT();
  const scopeLabel = { user: t('skillhub.install.allProjects'), project: t('skillhub.install.thisProjectOnly') };
  const stateLabel = {
    present: t('skillhub.install.fileExists'), missing: t('skillhub.install.installDirMissing'), 'metadata-invalid': t('skillhub.install.installRecordUnrecognized'),
    mismatch: t('skillhub.install.recordMismatch'), unreadable: t('skillhub.install.localFileUnreadable'),
  };
  if (hideEmpty && !pending && installation?.complete && !installation.unavailable.length && !installation.records.length) return null;
  const present = installation?.records.filter(record => record.state === 'present') ?? [];
  const hasDisabled = present.some(record => record.installationState === 'disabled');
  const presentLabel = present.length === 1 && hasDisabled ? t('skillhub.install.disabledVersionScope', { version: present[0]!.version, scope: scopeLabel[present[0]!.scope] })
    : hasDisabled ? present.map(record => `${scopeLabel[record.scope]} · v${record.version} · ${record.installationState === 'disabled' ? t('skillhub.install.disabled') : t('skillhub.install.enabled')}`).join(' / ')
      : `${t('skillhub.install.installed')} ${present.map(record => `v${record.version} · ${scopeLabel[record.scope]}`).join(' / ')}`;
  const abnormal = installation?.records.filter(record => record.state !== 'present') ?? [];
  const partial = !installation?.complete || !!installation.unavailable.length;
  const label = pending ? t('skillhub.install.checkingInstallStatus') : !installation ? (snapshot ? t('skillhub.install.installStatusNotRecorded') : t('skillhub.install.installStatusUnknown'))
    : present.length ? `${presentLabel}${abnormal.length ? ` · ${t('skillhub.install.partiallyAbnormal')}` : ''}${partial ? ` · ${t('skillhub.install.partiallyUnknown')}` : ''}`
      : abnormal.length ? t('skillhub.install.installRecordAbnormal') : partial ? t('skillhub.install.installStatusUnknown') : t('skillhub.install.noRecordFromThisSource');
  const detail = pending ? t('skillhub.install.readingCurrentSourceRecords')
    : !installation ? t('skillhub.install.noVerifiableStatus')
      : [
        ...installation.records.map(record => `${scopeLabel[record.scope]} · v${record.version} · ${stateLabel[record.state]}${record.installationState === 'disabled' ? ` · ${t('skillhub.install.disabled')}` : ''}`),
        partial ? t('skillhub.install.partialRecordsUnreadable') : '',
        !installation.records.length && !partial ? t('skillhub.install.noSourceRecordNote') : '',
        snapshot ? t('skillhub.install.snapshotStatus', { date: readableDate(installation.checkedAt, true) }) : t('skillhub.install.filePresentNotEnabled'),
      ].filter(Boolean).join('; ');
  return <span className="astron-sh-installation-status" role="status" data-multiple={present.length > 1 || undefined} data-tone={pending || !installation ? 'neutral' : abnormal.length ? 'warning' : present.length && !hasDisabled ? 'success' : 'neutral'}
    aria-label={`${label}。${detail}`} title={detail}>{present.length > 1 && !pending ? <>{present.map((record, index) => <span className="astron-sh-location-summary" key={index}>{scopeLabel[record.scope]} · v{record.version} · {record.installationState === 'disabled' ? t('skillhub.install.disabled') : t('skillhub.install.enabled')}</span>)}{(abnormal.length > 0 || partial) && <span className="astron-sh-location-summary">{[abnormal.length > 0 ? t('skillhub.install.partiallyAbnormal') : '', partial ? t('skillhub.install.partiallyUnknown') : ''].filter(Boolean).join(' · ')}</span>}</> : label}</span>;
}
