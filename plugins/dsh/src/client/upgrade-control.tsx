import { OperationSurfaceStyles } from './operation-styles.js';
import { ChangePreview, type ChangeServices } from './change-preview.js';
import { canCollapseHistory } from './operation-presentation.js';
import { OperationDetails } from './operation-details.js';
import { DiscoveryStatus } from './discovery-status.js';
import { HostWriteStatus, useWritableHost, type CompatibilityServices } from './host-compatibility.js';
import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react';
import { useMutation } from '@tanstack/react-query';
import type { RemoteResult } from '@deepseek-ai/dsh-typert-protocol';
import type { HostExecutePlanRequest, HostRecoveryRequest, NativeOperation, UpgradePlanView } from '../host/types.js';
import type { UpgradeRequests } from './upgrade-requests.js';
import { upgradeRequestKey } from './upgrade-requests.js';
import { Button, Dialog, DialogContent, DialogTitle, DialogDescription } from './ui.js';
import { NativeControlStyles } from './native-control-styles.js';
import { SkillAvatar } from './skill-card.js';
import { useInstallationOperation } from './use-installation-operation.js';
import { useT } from './use-t.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';

export interface UpgradeServices extends CompatibilityServices {
  changes?: ChangeServices;
  sessionId: string;
  upgradeRequests: UpgradeRequests;
  prepareVersionUpgrade?(revision: string, itemKey: string, version: string, signal: AbortSignal): Promise<RemoteResult<UpgradePlanView>>;
  prepareUpgrade(revision: string, itemKey: string, signal: AbortSignal): Promise<RemoteResult<UpgradePlanView>>;
  executePlan(input: HostExecutePlanRequest, signal: AbortSignal): Promise<RemoteResult<NativeOperation | null>>;
  operation(id: string, host: string): Promise<RemoteResult<NativeOperation | null>>;
  recoverOperation(input: HostRecoveryRequest): Promise<RemoteResult<NativeOperation | null>>;
}
function blockerMessages(t: Translate = zhT): Record<string, string> {
  return {
    'remote-older': t('skillhub.ui.blockerRemoteOlder'),
    'unknown-order': t('skillhub.ui.blockerUnknownOrder'),
    'same-version-content-changed': t('skillhub.ui.blockerSameVersionContentChanged'),
    'shared-target': t('skillhub.ui.blockerSharedTarget'),
    'target-outside-context': t('skillhub.ui.blockerTargetOutsideContext'),
    'target-alias': t('skillhub.ui.blockerTargetAlias'),
    'local-changes': t('skillhub.ui.blockerLocalChanges'),
    'metadata-invalid': t('skillhub.ui.blockerMetadataInvalid'),
    'record-changed': t('skillhub.ui.blockerRecordChanged'),
    'recovery-required': t('skillhub.ui.blockerRecoveryRequired'),
  };
}

export function UpgradeControl(props: Parameters<typeof LegacyUpgradeControl>[0]) {
  if (props.services.changes && props.item.itemKey && props.eligible) return <ChangePreview key={`${props.sourceRevision}:${props.item.itemKey}:${props.targetVersion ?? ''}`} services={{ ...props.services, changes: props.services.changes }} revision={props.sourceRevision} itemKey={props.item.itemKey} installationKey={JSON.stringify([props.source, props.item.namespace, props.item.slug, props.item.scope])} upgrade targetVersion={props.targetVersion} onClose={() => props.onClosed?.()} onCompleted={version => props.onCompleted?.(version)} />;
  return <LegacyUpgradeControl {...props} />;
}
function LegacyUpgradeControl({ services, sourceRevision, source, item, eligible = false, onCompleted, onClosed, history = false, presentation = 'panel', targetVersion }: {
  services: UpgradeServices; sourceRevision: string; source: string; eligible?: boolean; history?: boolean; presentation?: 'panel' | 'dialog'; targetVersion?: string;
  item: { itemKey?: string; namespace: string; slug: string; version?: string; scope: string };
  onCompleted?(version: string): void; onClosed?(): void;
}) {
  const t = useT();
  const writableHost = useWritableHost(services);
  const key = upgradeRequestKey(services.sessionId, source, item);
  const attempt = useSyncExternalStore(services.upgradeRequests.subscribe, () => services.upgradeRequests.get(key), () => undefined);
  const [container, setContainer] = useState<HTMLDivElement | null>(null);
  const [dialogOpen, setDialogOpen] = useState(presentation === 'dialog');
  const prepared = useRef(false);
  const opener = useRef(typeof document === 'undefined' ? null : document.activeElement);
  const [error, setError] = useState<string | null>(null);
  const [now, setNow] = useState(Date.now);
  const trigger = useRef<HTMLButtonElement>(null);
  const cancel = useRef<HTMLButtonElement>(null);
  const hadPlan = useRef(false);
  const plan = useMutation({ mutationFn: async () => {
    if (!writableHost.canWrite) throw new Error(t('skillhub.ui.writeCompatNotVerified'));
    if (!item.itemKey) throw new Error(t('skillhub.ui.restartUpgradeFromRecord'));
    if (targetVersion && !services.prepareVersionUpgrade) throw new Error(t('skillhub.ui.versionUpgradeUnsupported'));
    const signal = new AbortController().signal;
    const response = targetVersion ? await services.prepareVersionUpgrade!(sourceRevision, item.itemKey, targetVersion, signal)
      : await services.prepareUpgrade(sourceRevision, item.itemKey, signal);
    if (!response.ok) throw new Error(t('skillhub.ui.cannotGenerateUpgradePlan'));
    return response.value;
  } });
  useEffect(() => {
    if (presentation === 'dialog' && !prepared.current && eligible && writableHost.canWrite && !attempt) {
      prepared.current = true; plan.mutate();
    }
  }, [presentation, eligible, writableHost.canWrite, attempt, plan.mutate]);
  useLayoutEffect(() => {
    if (plan.data) cancel.current?.focus();
    else if (hadPlan.current) trigger.current?.focus();
    hadPlan.current = !!plan.data;
  }, [plan.data]);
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
    if (!writableHost.canWrite) throw new Error(t('skillhub.ui.writeCompatNotVerified'));
    if (!attempt?.operationId) throw new Error(t('skillhub.ui.cannotIdentifyOperation'));
    try {
      const response = await services.recoverOperation({ operationId: attempt.operationId, hostInstanceId: attempt.hostInstanceId });
      if (!response.ok || !response.value) throw new Error(t('skillhub.ui.recoveryResultUnconfirmed'));
    } finally {
      await operation.refetch();
    }
  } });
  useEffect(() => {
    if (result?.phase === 'completed' && result.kind === 'upgrade' && result.version !== item.version) onCompleted?.(result.version);
  }, [result?.phase, result?.kind, result?.version, item.version, onCompleted]);
  const expired = !!plan.data?.expiresAt && now >= Date.parse(plan.data.expiresAt);
  const submit = () => {
    const planId = attempt?.request.planId ?? plan.data?.planId;
    const host = attempt?.hostInstanceId ?? plan.data?.hostInstanceId;
    if (!attempt && targetVersion && plan.data?.candidateVersion !== targetVersion) return;
    if ((!attempt && !writableHost.canWrite) || !planId || !host || (!attempt && (!plan.data?.expiresAt || Date.now() >= Date.parse(plan.data.expiresAt)))) return;
    setError(null);
    void services.upgradeRequests.submit(key, planId, host, async input => {
      const response = await services.executePlan(input, new AbortController().signal);
      if (!response.ok) throw new Error(t('skillhub.ui.upgradeRequestUnconfirmed'));
      return response.value;
    }).catch(error => setError(error instanceof Error ? error.message : t('skillhub.ui.upgradeRequestNotSubmitted')));
  };
  if (!eligible && !attempt) return null;
  function closeDialog() {
    if (!operation.isError && operation.data && recoveryConfirmed) {
      try { services.upgradeRequests.closeResult(key, operation.data); }
      catch { setError(t('skillhub.ui.resultCannotCloseYet')); return; }
    }
    setDialogOpen(false); plan.reset(); onClosed?.();
  }
  if (presentation === 'dialog') return <div ref={setContainer} className="skillhub-controls"><NativeControlStyles /><OperationSurfaceStyles />{container && <Dialog open={dialogOpen} onOpenChange={open => { if (!open) closeDialog(); }}>
    <DialogContent className="astron-sh-dialog astron-sh-upgrade-dialog astron-sh-operation-confirm" container={container} onOpenAutoFocus={event => { event.preventDefault(); cancel.current?.focus(); }}
      onCloseAutoFocus={event => { event.preventDefault(); if (opener.current instanceof HTMLElement && opener.current.isConnected) opener.current.focus(); }}>
      <DialogTitle>{t('skillhub.ui.upgradeSkill')}</DialogTitle><DialogDescription>{t('skillhub.ui.confirmVersionScope')}</DialogDescription>
      <UpgradeConfirmationSummary item={item} plan={plan.data} targetVersion={attempt ? result?.version : targetVersion} />
      {attempt && result && targetVersion && result.version !== targetVersion && <p role="alert">{t('skillhub.ui.showingPreviousResult')}</p>}
      <HostWriteStatus state={writableHost} />
      {!attempt && <>
        {plan.isPending && <p role="status">{t('skillhub.ui.checkingVersionFiles')}</p>}
        {plan.isError && <p role="alert">{plan.error.message}</p>}
        {plan.data && plan.data.status !== 'ready' && <p role={plan.data.status === 'unchanged' ? 'status' : 'alert'}>{plan.data.status === 'unchanged' ? t('skillhub.ui.alreadyThisVersion') : blockerMessages(t)[plan.data.reason] ?? t('skillhub.ui.cannotUpgradeCurrent')}</p>}
        {expired && <p role="alert">{t('skillhub.ui.confirmationExpired')}</p>}
        {targetVersion && plan.data?.status === 'ready' && plan.data.candidateVersion !== targetVersion && <p role="alert">{t('skillhub.ui.targetVersionChanged')}</p>}
      </>}
      {attempt && <div className="astron-sh-removal-status" aria-live="polite">
        {attempt.state === 'submitting' ? <p role="status">{t('skillhub.ui.upgrading')}</p>
          : attempt.state === 'unresolved' || operation.isError || operation.data === null ? <p role="alert">{t('skillhub.ui.upgradeResultUnconfirmed')}</p>
            : result?.phase === 'completed' ? <p role="status">{operation.data?.phase === 'completed' ? t('skillhub.ui.upgradeComplete', { version: result.version }) : t('skillhub.ui.confirmingUpgradeResult')}</p>
              : result?.phase === 'failed' ? <p role="alert">{t('skillhub.ui.upgradeIncompletePrefix', { detail: result.recovery === 'restored' ? t('skillhub.ui.oldVersionRestored') : t('skillhub.ui.verifyCurrentInstall') })}</p>
                : result && ['unknown', 'recovery-required'].includes(result.phase) ? <p role="alert">{t('skillhub.ui.upgradeNeedsRecovery')}</p> : <p role="status">{t('skillhub.ui.upgrading')}</p>}
        {!!result?.warningCount && <p role="alert">{t('skillhub.ui.upgradeHasWarnings')}</p>}
        {attempt.state === 'unresolved' && <Button size="sm" onClick={submit}>{t('skillhub.ui.queryOriginalRequest')}</Button>}
        {attempt.state === 'accepted' && (operation.isError || operation.data === null) && <Button size="sm" onClick={() => { void operation.refetch(); }}>{t('skillhub.ui.queryOriginalRequest')}</Button>}
        {result && (['unknown', 'recovery-required'].includes(result.phase) || (result.phase === 'completed' && result.warningCount > 0)) && <Button size="sm" disabled={!writableHost.canWrite || recovery.isPending} onClick={() => recovery.mutate()}>{t('skillhub.ui.verifyAndRecover')}</Button>}
        {recovery.isError && <p role="alert">{recovery.error.message}</p>}
      </div>}
      {error && <p role="alert">{error}</p>}
      <div className="astron-sh-dialog-actions"><Button ref={cancel} onClick={closeDialog}>{attempt ? t('skillhub.ui.close') : t('skillhub.ui.cancel')}</Button>
        {!attempt && (plan.isError || expired) && <Button disabled={!writableHost.canWrite || plan.isPending} onClick={() => plan.mutate()}>{t('skillhub.ui.recheck')}</Button>}
        {!attempt && <Button variant="default" disabled={!eligible || !writableHost.canWrite || expired || plan.isPending || plan.data?.status !== 'ready' || (!!targetVersion && plan.data.candidateVersion !== targetVersion)} onClick={submit}>{t('skillhub.ui.confirmUpgrade')}</Button>}
      </div>
    </DialogContent>
  </Dialog>}</div>;
  const content = <section aria-label={t('skillhub.ui.upgradeSkill')} style={{ border: '1px solid #8885', borderRadius: 12, padding: 16, marginBlock: 16 }}>
    <h3>{t('skillhub.ui.upgradeSkillIdentity', { namespace: item.namespace, slug: item.slug })}</h3>
    <HostWriteStatus state={writableHost} />
    {!attempt && <>
      {!plan.data && <button ref={trigger} disabled={!writableHost.canWrite || plan.isPending} onClick={() => plan.mutate()}>{plan.isPending ? t('skillhub.ui.verifyingUpgradeScope') : t('skillhub.ui.generateUpgradePlan')}</button>}
      {plan.isError && <p role="alert">{plan.error.message}</p>}
      {plan.data?.status === 'ready' && <>
        <p>{source}</p><p>{plan.data.currentVersion} → {plan.data.candidateVersion}</p>
        <p>{t('skillhub.ui.willUpgradeLocations', { count: plan.data.targets.length })}</p>
        <ul>{plan.data.targets.map(target => <li key={target.path}>{target.scope === 'user' ? t('skillhub.ui.currentUser') : t('skillhub.ui.currentProject')}：<code style={{ overflowWrap: 'anywhere' }}>{target.path}</code></li>)}</ul>
        <p>{t('skillhub.ui.planValidUntil')}<time dateTime={plan.data.expiresAt!}>{new Date(plan.data.expiresAt!).toLocaleString()}</time></p>
        {expired && <p role="alert">{t('skillhub.ui.planExpiredRegenerate')}</p>}
        <button disabled={!writableHost.canWrite || expired} onClick={submit}>{t('skillhub.ui.confirmUpgrade')}</button>
        <button ref={cancel} onClick={() => plan.reset()}>{t('skillhub.ui.cancel')}</button>
      </>}
      {plan.data && plan.data.status !== 'ready' && <>
        <p role="status">{plan.data.status === 'unchanged' ? t('skillhub.ui.fingerprintUnchanged') : blockerMessages(t)[plan.data.reason] ?? t('skillhub.ui.upgradeConditionsNotMet')}</p>
        <button ref={cancel} onClick={() => plan.reset()}>{t('skillhub.ui.back')}</button>
      </>}
    </>}
    {error && <p role="alert">{error}</p>}
    {attempt?.state === 'submitting' && <p role="status">{t('skillhub.ui.submittingUpgradeRequest')}</p>}
    {attempt?.state === 'unresolved' && <div role="alert"><p>{t('skillhub.ui.requestResultUnconfirmed')}</p><button onClick={submit}>{t('skillhub.ui.queryOriginalUpgrade')}</button></div>}
    {attempt?.state === 'accepted' && <div aria-live="polite">
      {operation.isError || operation.data === null ? <p role="alert">{t('skillhub.ui.upgradeStatusUnconfirmed')}<button onClick={() => { void operation.refetch(); }}>{t('skillhub.ui.requery')}</button></p>
        : result?.phase === 'completed' ? <><p>{t('skillhub.ui.skillFilesUpgradeComplete', { version: result.version })}</p><DiscoveryStatus confirmed={result.discovery === 'confirmed'} checkedAt={operation.dataUpdatedAt}
            refreshing={operation.isFetching} refresh={() => { void operation.refetch(); }} /><p>{t('skillhub.ui.originalOperationResultNote')}</p></>
          : result?.phase === 'failed' ? <p role="alert">{t('skillhub.ui.upgradeIncompleteRecoveryStatus', { status: result.recovery === 'restored' ? t('skillhub.ui.restoredOldVersion') : t('skillhub.ui.checkOperationRecord') })}</p>
            : result && ['recovery-required', 'unknown'].includes(result.phase) ? <p role="alert">{t('skillhub.ui.upgradeNeedsRecovery')}</p>
              : <p role="status">{t('skillhub.ui.upgradingPleaseWait')}</p>}
      {result && result.warningCount > 0 && <p role="alert">{t('skillhub.ui.warningNeedsVerification')}</p>}
      <p>{t('skillhub.ui.operationId')}{attempt.operationId}</p>
      {!operation.isError && operation.data && <OperationDetails operation={operation.data} />}
      {!operation.isError && operation.data && (['recovery-required', 'unknown'].includes(operation.data.phase)
        || (operation.data.phase === 'completed' && operation.data.warningCount > 0)) && <div>
        <p>{t('skillhub.ui.verifyUpgradeTargets')}</p>
        <button disabled={!writableHost.canWrite || recovery.isPending} onClick={() => recovery.mutate()}>{recovery.isPending ? t('skillhub.ui.verifyingAndRecovering') : t('skillhub.ui.verifyAndRecover')}</button>
      </div>}
      {recovery.isError && !recoveryConfirmed && <p role="alert">{recovery.error.message}</p>}
      {!recovery.isPending && !operation.isError && operation.data && (operation.data.phase === 'completed'
        || (operation.data.phase === 'failed' && ['restored', 'not-needed'].includes(operation.data.recovery))) && <button onClick={() => {
          try { services.upgradeRequests.closeResult(key, operation.data!); plan.reset(); setError(null); onClosed?.(); }
          catch { setError(t('skillhub.ui.cannotCloseResult')); }
        }}>{t('skillhub.ui.closeResult')}</button>}
    </div>}
  </section>;
  if (!history) return content;
  const foldable = canCollapseHistory(operation.data, operation.isError);
  return <details className="astron-sh-history-entry" open={foldable ? undefined : true}
    onToggle={event => { if (!foldable && !event.currentTarget.open) event.currentTarget.open = true; }}>
    <summary><strong>{item.slug}</strong><span>{t('skillhub.ui.upgradeScope', { scope: item.scope === 'user' ? t('skillhub.ui.currentUser') : t('skillhub.ui.currentProject') })}</span><span>{foldable ? t('skillhub.ui.completedViewRecord') : operation.isError || operation.data === null ? t('skillhub.ui.statusUnconfirmed') : result?.phase === 'failed' ? t('skillhub.ui.operationFailed') : result?.phase === 'recovery-required' ? t('skillhub.ui.recoveryNeeded') : result?.phase === 'unknown' ? t('skillhub.ui.resultUnknown') : result?.phase === 'completed' ? t('skillhub.ui.completedWarnings') : attempt?.state === 'unresolved' ? t('skillhub.ui.requestPendingConfirmation') : t('skillhub.ui.processing')}</span></summary>
    {content}
  </details>;
}

/** Results remain reachable when inventory changes or temporarily cannot be read. */
export function UpgradeHistory({ services, sourceRevision, source, onClosed }: {
  services: UpgradeServices; sourceRevision: string; source: string; onClosed?(): void;
}) {
  const t = useT();
  useSyncExternalStore(services.upgradeRequests.subscribe, services.upgradeRequests.getRevision, () => 0);
  let entries;
  try { entries = services.upgradeRequests.list(services.sessionId, source); }
  catch { return <p role="alert">{t('skillhub.ui.cannotReadSavedUpgradeRequests')}</p>; }
  if (!entries.length) return null;
  return <section className="astron-sh-history" aria-label={t('skillhub.ui.unclosedUpgradeResults')}><h3>{t('skillhub.ui.upgradeOperationRecords')}</h3>
    {entries.map(item => <UpgradeControl key={item.key} services={services} sourceRevision={sourceRevision} source={source} item={item} onClosed={onClosed} history />)}
  </section>;
}

export function UpgradeConfirmationSummary({ item, plan, targetVersion }: {
  item: { namespace: string; slug: string; version?: string; scope: string }; plan: UpgradePlanView | undefined; targetVersion?: string;
}) {
  const t = useT();
  return <><div className="astron-sh-removal-identity"><SkillAvatar namespace={item.namespace} slug={item.slug} /><div><strong>{item.slug}</strong><p>@{item.namespace}/{item.slug}</p></div></div>
    <div className="astron-sh-upgrade-versions"><span>v{plan?.currentVersion ?? item.version}</span><span aria-label={t('skillhub.ui.upgradeTo')}>→</span><strong>{plan?.candidateVersion || targetVersion ? `v${plan?.candidateVersion ?? targetVersion}` : t('skillhub.ui.checkingNewVersion')}</strong></div>
    <p className="astron-sh-removal-impact">{plan?.targets.length ? t('skillhub.ui.updateScope', { scopes: plan.targets.map(target => target.scope === 'user' ? t('skillhub.ui.allProjectsCurrentUser') : t('skillhub.ui.thisProjectOnly')).join(', ') }) : t('skillhub.ui.verifyFilesBeforeUpdate')}</p></>;
}
