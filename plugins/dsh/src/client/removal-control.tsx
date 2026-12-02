import { OperationSurfaceStyles } from './operation-styles.js';
import { canCollapseHistory } from './operation-presentation.js';
import { OperationDetails } from './operation-details.js';
import { HostWriteStatus, useWritableHost, type CompatibilityServices } from './host-compatibility.js';
import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { useMutation } from '@tanstack/react-query';
import type { RemoteResult } from '@deepseek-ai/dsh-typert-protocol';
import type { HostExecutePlanRequest, HostRecoveryRequest, NativeOperation, UninstallPlanView, InstalledSkillList } from '../host/types.js';
import { type RemovalRequests, upgradeRequestKey } from './upgrade-requests.js';
import { Dialog, DialogContent, DialogTitle, DialogDescription, Button } from './ui.js';
import { SkillAvatar } from './skill-card.js';
import { NativeControlStyles } from './native-control-styles.js';
import { useInstallationOperation } from './use-installation-operation.js';
import { useT } from './use-t.js';

export interface RemovalServices extends CompatibilityServices {
  sessionId: string;
  removalRequests: RemovalRequests;
  prepareUninstall(revision: string, itemKey: string, signal: AbortSignal): Promise<RemoteResult<UninstallPlanView>>;
  executePlan(input: HostExecutePlanRequest, signal: AbortSignal): Promise<RemoteResult<NativeOperation | null>>;
  operation(id: string, host: string): Promise<RemoteResult<NativeOperation | null>>;
  recoverOperation(input: HostRecoveryRequest): Promise<RemoteResult<NativeOperation | null>>;
}
const blockerKeys: Record<string, string> = {
  'shared-target': 'skillhub.mgmt.blockerSharedTarget',
  'local-changes': 'skillhub.mgmt.blockerLocalChanges',
  'metadata-invalid': 'skillhub.mgmt.blockerMetadataInvalid',
  'record-changed': 'skillhub.mgmt.blockerRecordChanged',
  'recovery-required': 'skillhub.mgmt.blockerRecoveryRequired',
  'target-alias': 'skillhub.mgmt.blockerTargetAlias',
};

export function RemovalControl({ services, sourceRevision, source, item, eligible = false, onCompleted, onClosed, history = false, presentation = 'panel' }: {
  services: RemovalServices; sourceRevision: string; source: string; eligible?: boolean; history?: boolean; presentation?: 'panel' | 'dialog';
  item: { itemKey?: string; namespace: string; slug: string; scope: string; version?: string; state?: InstalledSkillList['items'][number]['state'] }; onCompleted?(): void; onClosed?(): void;
}) {
  const t = useT();
  const writableHost = useWritableHost(services);
  const key = upgradeRequestKey(services.sessionId, source, item);
  const attempt = useSyncExternalStore(services.removalRequests.subscribe, () => services.removalRequests.get(key), () => undefined);
  const [container, setContainer] = useState<HTMLDivElement | null>(null);
  const [dialogOpen, setDialogOpen] = useState(presentation === 'dialog');
  const prepared = useRef(false);
  const opener = useRef(typeof document === 'undefined' ? null : document.activeElement);
  const trigger = useRef<HTMLButtonElement>(null);
  const [error, setError] = useState<string | null>(null);
  const [now, setNow] = useState(Date.now);
  const plan = useMutation({ mutationFn: async () => {
    if (!writableHost.canWrite) throw new Error(t('skillhub.mgmt.writeCompatibilityFailed'));
    if (!item.itemKey) throw new Error(t('skillhub.mgmt.restartUninstallFromRecords'));
    const response = await services.prepareUninstall(sourceRevision, item.itemKey, new AbortController().signal);
    if (!response.ok) throw new Error(t('skillhub.mgmt.cannotPrepareUninstall'));
    return response.value;
  } });
  useEffect(() => {
    if (presentation === 'dialog' && !prepared.current && writableHost.canWrite && eligible && !attempt) {
      prepared.current = true;
      plan.mutate();
    }
  }, [presentation, writableHost.canWrite, eligible, attempt, plan.mutate]);
  useEffect(() => {
    if (!plan.data?.expiresAt || attempt) return;
    setNow(Date.now());
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [plan.data?.expiresAt, attempt]);
  const operation = useInstallationOperation(services, attempt?.hostInstanceId ?? '', attempt?.operationId);
  const result = operation.data ?? attempt?.operation;
  const recoveryConfirmed = !operation.isError && operation.data && (operation.data.phase === 'completed'
    || (operation.data.phase === 'failed' && ['restored', 'not-needed'].includes(operation.data.recovery)));
  const recovery = useMutation({ mutationFn: async () => {
    if (!writableHost.canWrite) throw new Error(t('skillhub.mgmt.writeCompatibilityFailed'));
    if (!attempt?.operationId) throw new Error(t('skillhub.mgmt.cannotIdentifyOperation'));
    try {
      const response = await services.recoverOperation({ operationId: attempt.operationId, hostInstanceId: attempt.hostInstanceId });
      if (!response.ok || !response.value) throw new Error(t('skillhub.mgmt.recoveryUnconfirmed'));
    } finally {
      await operation.refetch();
    }
  } });
  useEffect(() => {
    if (result?.phase === 'completed' && ['uninstall', 'remove-stale-record'].includes(result.kind)) onCompleted?.();
  }, [result?.phase, result?.kind, onCompleted]);
  const expired = !!plan.data?.expiresAt && now >= Date.parse(plan.data.expiresAt);
  const submit = () => {
    const planId = attempt?.request.planId ?? plan.data?.planId;
    const host = attempt?.hostInstanceId ?? plan.data?.hostInstanceId;
    if ((!attempt && !writableHost.canWrite) || !planId || !host || (!attempt && (!plan.data?.expiresAt || Date.now() >= Date.parse(plan.data.expiresAt)))) return;
    setError(null);
    void services.removalRequests.submit(key, planId, host, async input => {
      const response = await services.executePlan(input, new AbortController().signal);
      if (!response.ok) throw new Error(t('skillhub.mgmt.uninstallRequestUnconfirmed'));
      return response.value;
    }).catch(error => setError(error instanceof Error ? error.message : t('skillhub.mgmt.uninstallRequestNotSubmitted')));
  };
  if (!eligible && !attempt) return null;
  const kind = result?.kind ?? plan.data?.kind;
  const stale = kind ? kind === 'remove-stale-record' : item.state === 'missing';
  const cancelPlan = () => {
    if (presentation === 'dialog' && !operation.isError && operation.data && recoveryConfirmed) {
      try { services.removalRequests.closeResult(key, operation.data); }
      catch { setError(t('skillhub.mgmt.cannotCloseResult')); return; }
    }
    setDialogOpen(false); plan.reset();
    if (presentation === 'dialog') onClosed?.();
    else trigger.current?.focus();
  };
  const confirmation = <Dialog open={dialogOpen} onOpenChange={open => { if (!open) cancelPlan(); }}>
    <DialogContent className="astron-sh-dialog astron-sh-removal-dialog astron-sh-operation-confirm" container={container} onOpenAutoFocus={event => {
      event.preventDefault(); container?.querySelector<HTMLButtonElement>('[data-removal-cancel]')?.focus();
    }} onCloseAutoFocus={event => { event.preventDefault(); if (opener.current instanceof HTMLElement && opener.current.isConnected) opener.current.focus(); }}>
      <DialogTitle>{stale ? t('skillhub.mgmt.cleanUpInstallationRecord') : t('skillhub.mgmt.uninstallSkill')}</DialogTitle>
      <DialogDescription>{stale ? t('skillhub.mgmt.cleanUpScopeStaleRecords') : t('skillhub.mgmt.confirmRemoveSkill')}</DialogDescription>
      <RemovalConfirmationSummary item={item} version={plan.data?.currentVersion ?? result?.version ?? item.version} stale={stale} />
      <HostWriteStatus state={writableHost} />
      {!attempt && <>
        {plan.isPending && <p role="status">{t('skillhub.mgmt.checkingInstallationState')}</p>}
        {plan.isError && <p role="alert">{plan.error.message}</p>}
        {plan.data?.status === 'blocked' && <p role="alert">{t(blockerKeys[plan.data.reason] ?? 'skillhub.mgmt.cannotVerifyInstallation')}</p>}
        {expired && <p role="alert">{t('skillhub.mgmt.confirmationExpired')}</p>}
      </>}
      {attempt && <div className="astron-sh-removal-status" aria-live="polite">
        {attempt.state === 'submitting' ? <p role="status">{t('skillhub.mgmt.uninstalling')}</p>
          : attempt.state === 'unresolved' || operation.isError || operation.data === null ? <p role="alert">{t('skillhub.mgmt.uninstallResultUnconfirmed')}</p>
            : result?.phase === 'completed' ? <p role="status">{operation.data?.phase === 'completed' ? stale ? t('skillhub.mgmt.installRecordCleaned') : t('skillhub.mgmt.uninstallComplete') : t('skillhub.mgmt.confirmingUninstallResult')}</p>
              : result?.phase === 'failed' ? <p role="alert">{t('skillhub.mgmt.uninstallIncomplete')}</p>
                : result && ['recovery-required', 'unknown'].includes(result.phase) ? <p role="alert">{t('skillhub.mgmt.uninstallNeedsRecovery')}</p> : <p role="status">{t('skillhub.mgmt.uninstalling')}</p>}
        {!!result?.warningCount && <p role="alert">{t('skillhub.mgmt.residueNeedsVerification')}</p>}
        {attempt.state === 'unresolved' && <Button size="sm" onClick={submit}>{t('skillhub.mgmt.queryOriginalRequest')}</Button>}
        {attempt.state === 'accepted' && (operation.isError || operation.data === null) && <Button size="sm" onClick={() => { void operation.refetch(); }}>{t('skillhub.mgmt.queryOriginalRequest')}</Button>}
        {result && (['recovery-required', 'unknown'].includes(result.phase) || (result.phase === 'completed' && result.warningCount > 0)) && <Button size="sm" disabled={!writableHost.canWrite || recovery.isPending} onClick={() => recovery.mutate()}>{t('skillhub.mgmt.verifyAndRecover')}</Button>}
        {recovery.isError && <p role="alert">{recovery.error.message}</p>}
      </div>}
      {error && <p role="alert">{error}</p>}
      <div className="astron-sh-dialog-actions">
        <Button data-removal-cancel onClick={cancelPlan}>{attempt ? t('skillhub.mgmt.close') : t('skillhub.mgmt.cancel')}</Button>
        {!attempt && (plan.isError || expired) && <Button disabled={plan.isPending || !writableHost.canWrite} onClick={() => plan.mutate()}>{t('skillhub.mgmt.recheck')}</Button>}
        {!attempt && <Button variant="destructive" disabled={!writableHost.canWrite || expired || plan.isPending || plan.data?.status !== 'ready' || !eligible} onClick={submit}>{stale ? t('skillhub.mgmt.confirmCleanUp') : t('skillhub.mgmt.confirmUninstall')}</Button>}
      </div>
    </DialogContent>
  </Dialog>;
  if (presentation === 'dialog') return <div ref={setContainer} className="skillhub-controls"><NativeControlStyles /><OperationSurfaceStyles />{container && confirmation}</div>;
  const content = <section aria-label={t('skillhub.mgmt.uninstallOperationAria', { slug: item.slug })} style={{ border: '1px solid #8885', borderRadius: 12, padding: 16, marginBlock: 16 }}>
    <h3>{stale ? t('skillhub.mgmt.cleanUpStaleRecords') : t('skillhub.mgmt.actionUninstall')} @{item.namespace}/{item.slug}</h3>
    <HostWriteStatus state={writableHost} />
    {!attempt && <>
      <button ref={trigger} disabled={!writableHost.canWrite || plan.isPending || !eligible} onClick={() => { setError(null); setDialogOpen(true); plan.mutate(); }}>{plan.isPending ? t('skillhub.mgmt.verifyingOperationScope') : stale ? t('skillhub.mgmt.cleanUpStaleRecords') : t('skillhub.mgmt.uninstallThisLocation')}</button>
      {plan.isError && <p role="alert">{plan.error.message}</p>}
      {plan.data?.status === 'blocked' && <p role="alert">{t(blockerKeys[plan.data.reason] ?? 'skillhub.mgmt.cannotVerifyRecordOrDirectory')}</p>}
    </>}
    <div ref={setContainer}>{container && confirmation}</div>
    {error && <p role="alert">{error}</p>}
    {attempt?.state === 'submitting' && <p role="status">{t('skillhub.mgmt.submittingUninstallRequest')}</p>}
    {attempt?.state === 'unresolved' && <div role="alert"><p>{t('skillhub.mgmt.requestResultUnconfirmed')}</p><button onClick={submit}>{t('skillhub.mgmt.queryOriginalUninstallRequest')}</button></div>}
    {attempt?.state === 'accepted' && <div aria-live="polite">
      {operation.isError || operation.data === null ? <p role="alert">{t('skillhub.mgmt.uninstallStatusUnconfirmed')}<button onClick={() => { void operation.refetch(); }}>{t('skillhub.mgmt.requery')}</button></p>
        : result?.phase === 'completed' ? <><p>{result.kind === 'remove-stale-record' ? t('skillhub.mgmt.staleRecordCleaned') : t('skillhub.mgmt.locationUninstalled')}</p>
          <p>{t('skillhub.mgmt.uninstallDoesNotAffectOthers')}</p>
          {result.warningCount > 0 && <p role="alert">{t('skillhub.mgmt.quarantineResidueNeedsVerification')}</p>}</>
          : result?.phase === 'failed' ? <p role="alert">{t('skillhub.mgmt.uninstallIncompleteDot')}{result.recovery === 'restored' ? t('skillhub.mgmt.originalFilesRestored') : result.recovery === 'not-needed' ? t('skillhub.mgmt.noFilesToRestore') : t('skillhub.mgmt.checkRecoveryState')}</p>
            : result && ['recovery-required', 'unknown'].includes(result.phase) ? <p role="alert">{t('skillhub.mgmt.recoveryRequiredNoRepeat')}</p>
              : <p role="status">{t('skillhub.mgmt.processingUninstall')}</p>}
      {result && result.warningCount > 0 && <p role="alert">{t('skillhub.mgmt.warningsNeedVerification')}</p>}
      <p>{t('skillhub.mgmt.operationIdLabel')}{attempt.operationId}</p>
      {!operation.isError && operation.data && <OperationDetails operation={operation.data} />}
      {!operation.isError && operation.data && (['recovery-required', 'unknown'].includes(operation.data.phase)
        || (operation.data.phase === 'completed' && operation.data.warningCount > 0)) && <div>
        <p>{t('skillhub.mgmt.recoverVerifyNote')}</p>
        <button disabled={!writableHost.canWrite || recovery.isPending} onClick={() => recovery.mutate()}>{recovery.isPending ? t('skillhub.mgmt.verifyingAndRecovering') : t('skillhub.mgmt.verifyAndRecover')}</button>
      </div>}
      {recovery.isError && !recoveryConfirmed && <p role="alert">{recovery.error.message}</p>}
      {!recovery.isPending && !operation.isError && operation.data && (operation.data.phase === 'completed'
        || (operation.data.phase === 'failed' && ['restored', 'not-needed'].includes(operation.data.recovery))) && <button onClick={() => {
          try { services.removalRequests.closeResult(key, operation.data!); plan.reset(); setError(null); onClosed?.(); }
          catch { setError(t('skillhub.mgmt.cannotCloseResultRetry')); }
        }}>{t('skillhub.mgmt.closeUninstallResult')}</button>}
    </div>}
  </section>;
  if (!history) return content;
  const foldable = canCollapseHistory(operation.data, operation.isError);
  return <details className="astron-sh-history-entry" open={foldable ? undefined : true}
    onToggle={event => { if (!foldable && !event.currentTarget.open) event.currentTarget.open = true; }}>
    <summary><strong>{item.slug}</strong><span>{t('skillhub.mgmt.uninstallScopeLabel', { scope: item.scope === 'user' ? t('skillhub.mgmt.currentUser') : t('skillhub.mgmt.currentProject') })}</span><span>{foldable ? t('skillhub.mgmt.historyCompletedView') : operation.isError || operation.data === null ? t('skillhub.mgmt.historyStatusUnconfirmed') : result?.phase === 'failed' ? t('skillhub.mgmt.operationFailed') : result?.phase === 'recovery-required' ? t('skillhub.mgmt.needsRecovery') : result?.phase === 'unknown' ? t('skillhub.mgmt.resultUnknown') : result?.phase === 'completed' ? t('skillhub.mgmt.completedWithWarnings') : attempt?.state === 'unresolved' ? t('skillhub.mgmt.requestPendingConfirmation') : t('skillhub.mgmt.processing')}</span></summary>
    {content}
  </details>;
}

export function RemovalHistory({ services, sourceRevision, source, onClosed }: {
  services: RemovalServices; sourceRevision: string; source: string; onClosed?(): void;
}) {
  const t = useT();
  useSyncExternalStore(services.removalRequests.subscribe, services.removalRequests.getRevision, () => 0);
  let entries;
  try { entries = services.removalRequests.list(services.sessionId, source); }
  catch { return <p role="alert">{t('skillhub.mgmt.cannotReadSavedRemovalRequests')}</p>; }
  if (!entries.length) return null;
  return <section className="astron-sh-history" aria-label={t('skillhub.mgmt.unclosedRemovalResults')}><h3>{t('skillhub.mgmt.removalOperationHistory')}</h3>
    {entries.map(item => <RemovalControl key={item.key} services={services} sourceRevision={sourceRevision} source={source} item={item} onClosed={onClosed} history />)}
  </section>;
}

/** Only information needed to confirm the selected target; no raw host paths or plan metadata. */
export function RemovalConfirmationSummary({ item, version, stale }: {
  item: { namespace: string; slug: string; scope: string }; version?: string; stale: boolean;
}) {
  const t = useT();
  return <><div className="astron-sh-removal-identity"><SkillAvatar namespace={item.namespace} slug={item.slug} /><div>
    <strong>{item.slug}</strong><p>@{item.namespace}/{item.slug}{version ? ` · v${version}` : ''}</p></div></div>
    <div className="astron-sh-removal-scope"><span>{t('skillhub.mgmt.removalScope')}</span><strong>{item.scope === 'user' ? t('skillhub.mgmt.allProjectsCurrentUserFull') : t('skillhub.mgmt.thisProjectOnly')}</strong></div>
    <p className="astron-sh-removal-impact">{stale ? t('skillhub.mgmt.removalImpactStale') : item.scope === 'user' ? t('skillhub.mgmt.removalImpactUser') : t('skillhub.mgmt.removalImpactProject')}</p></>;
}
