import { isInventoryScopeVerified } from './installed-inventory.js';
import type { InstalledSkillList, NativeOperation } from '../host/types.js';
import type { InstallResult } from './install-result.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';

/** A historical receipt only matches inventory in its original scope and exact version. */
export function receiptInventoryIssue(result: Pick<InstallResult, 'sourceLabel' | 'namespace' | 'slug' | 'version' | 'targetLabel'>,
  inventory: InstalledSkillList | undefined, failed: boolean, t: Translate = zhT): string | null {
  if (failed) return t('skillhub.install.currentStateUnverifiable');
  if (!inventory) return null;
  const scope = result.targetLabel === '当前用户' ? 'user' : result.targetLabel === '当前项目' ? 'project' : undefined;
  if (!scope || !isInventoryScopeVerified(inventory, scope)) return t('skillhub.install.inventoryIncompleteScopeUnknown');
  const current = inventory.items.find(item => item.registry?.replace(/\/+$/, '') === result.sourceLabel.replace(/\/+$/, '') && item.namespace === result.namespace && item.slug === result.slug && item.scope === scope);
  if (!current) return t('skillhub.install.noRecordInOriginalScope');
  if (current.state !== 'present') return t('skillhub.install.originalScopeFileStateAbnormal');
  if (current.version !== result.version) return t('skillhub.install.originalScopeVersionChanged', { version: current.version });
  return null;
}

/** Keep actionable uncertainty visible without forcing technical history open. */
export function receiptPresentation(operation: Pick<NativeOperation, 'phase' | 'warningCount' | 'recovery' | 'resultDetails'> | null | undefined, failed: boolean,
  inventoryPending: boolean, inventoryIssue: string | null, t: Translate = zhT): { label: string; tone: 'warning' | 'pending' | 'success'; message: string } {
  if (failed || operation === null) return { label: t('skillhub.install.statusPendingVerification'), tone: 'warning', message: t('skillhub.install.originalResultUnverifiable') };
  if (!operation) return { label: t('skillhub.install.verifying'), tone: 'pending', message: t('skillhub.install.verifyingInstallStatus') };
  const warning = operation.warningCount > 0 || !!operation.resultDetails?.warnings.length;
  if (operation.phase === 'completed') {
    if (inventoryPending) return { label: t('skillhub.install.currentlyPendingVerification'), tone: warning ? 'warning' : 'pending', message: `${t('skillhub.install.historicalInstallCompletedVerifying')}${warning ? t('skillhub.install.originalOperationHadWarnings') : ''}` };
    if (inventoryIssue) return { label: t('skillhub.install.historicalInstallCompleted'), tone: 'warning', message: `${inventoryIssue}${warning ? t('skillhub.install.originalOperationHadWarnings') : ''}` };
    return { label: warning ? t('skillhub.install.installCompletedWithWarnings') : t('skillhub.install.installCompleted'), tone: warning ? 'warning' : 'success',
      message: warning ? t('skillhub.install.currentScopeHasRecordWarnings') : t('skillhub.install.verifiedVersionAndFileRecord') };
  }
  if (operation.phase === 'failed') return { label: t('skillhub.install.installIncomplete'), tone: 'warning', message: (operation.recovery === 'restored'
    ? t('skillhub.install.installIncompleteRestored') : operation.recovery === 'not-needed'
      ? t('skillhub.install.installIncompleteNoRestore') : t('skillhub.install.installIncompleteVerifyRecovery')) + (warning ? t('skillhub.install.originalOperationHadWarnings') : '') };
  if (operation.phase === 'unknown' || operation.phase === 'recovery-required') return {
    label: t('skillhub.install.needsVerification'), tone: 'warning', message: t('skillhub.install.operationNeedsRecoveryVerification'),
  };
  return { label: t('skillhub.install.installing'), tone: 'pending', message: t('skillhub.install.installingPleaseWait') };
}
