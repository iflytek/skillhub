import { OperationSurfaceStyles } from './operation-styles.js';
import type { NativeOperation } from '../host/types.js';
import { useT } from './use-t.js';

const outcomeKeys = { enabled: 'skillhub.mgmt.outcomeEnabled', disabled: 'skillhub.mgmt.outcomeDisabled', installed: 'skillhub.mgmt.outcomeInstalled', upgraded: 'skillhub.mgmt.outcomeUpgraded', removed: 'skillhub.mgmt.outcomeRemoved',
  'stale-record-removed': 'skillhub.mgmt.outcomeStaleRecordRemoved', restored: 'skillhub.mgmt.outcomeRestored', unknown: 'skillhub.mgmt.outcomeUnknown' };
const warningKeys = { 'backup-cleanup': 'skillhub.mgmt.warningBackupCleanup', 'removal-cleanup': 'skillhub.mgmt.warningRemovalCleanup',
  'verification-required': 'skillhub.mgmt.warningVerificationRequired' };

/** Historical operation details; never infer them from the current installed list. */
export function OperationDetails({ operation }: { operation: NativeOperation }) {
  const t = useT();
  const details = operation.resultDetails;
  if (!details) return null;
  return <><OperationSurfaceStyles /><details className="astron-sh-operation-details"><summary>{t('skillhub.mgmt.operationDetailsTitle')}</summary>
    <p>{t('skillhub.mgmt.beforeVersion')}{details.beforeVersion ?? t('skillhub.mgmt.beforeVersionNotRecorded')}</p>
    <p>{t('skillhub.mgmt.afterVersion')}{details.afterVersion ?? t('skillhub.mgmt.afterVersionUnconfirmed')}</p>
    {details.targets.length ? <ul>{details.targets.map((target, index) =>
      <li key={index}>{target.label}: {t(outcomeKeys[target.outcome] ?? 'skillhub.mgmt.outcomeUnknown')}</li>)}</ul> : <p>{t('skillhub.mgmt.targetsNotRecorded')}</p>}
    {details.warnings.length > 0 && <ul aria-label={t('skillhub.mgmt.operationWarnings')}>{details.warnings.map((warning, index) =>
      <li key={index}>{t(warningKeys[warning] ?? 'skillhub.mgmt.warningVerificationRequired')}</li>)}</ul>}
    <p>{t('skillhub.mgmt.operationDetailsFooter')}</p>
  </details></>;
}
