import { ToggleControl } from './toggle-control.js';
import type { ManagementViewServices } from './management-tool-view.js';
import { UseSkillButton, type SkillUseServices } from './use-skill.js';
import { UpgradeControl, type UpgradeServices } from './upgrade-control.js';
import { InstallationProgressSummary, type InstallationProgressJob } from './installation-progress.js';
import { isInventoryScopeVerified } from './installed-inventory.js';
import { HostWriteStatus, useWritableHost, type CompatibilityServices } from './host-compatibility.js';
import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { SelectField, Button, Dialog, DialogContent, DialogDescription, DialogTitle } from './ui.js';
import { useInstallationOperation } from './use-installation-operation.js';
import { useT } from './use-t.js';
import { useQuery } from '@tanstack/react-query';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';
import type { RemoteResult } from '@deepseek-ai/dsh-typert-protocol';
import type { HostInstallRequest, InstallationTargetList, InstalledSkillList, NativeOperation, SkillDetail, InstalledUpdateCheck } from '../host/types.js';
import type { InstallationRequests } from './installation-requests.js';

export interface InstallationServices extends CompatibilityServices {
  sessionId: string;
  skillUse?: SkillUseServices;
  management?: ManagementViewServices;
  upgrades?: UpgradeServices;
  registryIdentity?(revision: string): Promise<string>;
  checkVersionUpdate?(revision: string, itemKey: string, version: string, signal: AbortSignal): Promise<RemoteResult<InstalledUpdateCheck>>;
  manageInstalled?(revision: string, item: InstalledSkillList['items'][number]): void;
  requests: InstallationRequests;
  targets(token: string, signal: AbortSignal): Promise<RemoteResult<InstallationTargetList>>;
  installed(revision: string, signal: AbortSignal): Promise<RemoteResult<InstalledSkillList>>;
  start(input: HostInstallRequest, signal: AbortSignal): Promise<RemoteResult<NativeOperation | null>>;
  operation(id: string, host: string): Promise<RemoteResult<NativeOperation | null>>;
}

function read<T>(response: RemoteResult<T>, t: Translate = zhT): T {
  if (response.ok) return response.value;
  throw new Error(t('skillhub.install.cannotConfirmState'));
}

export function InstallControl({ detail, sourceRevision, services, initiatedFrom, onContextStale, presentation = 'panel', onClose, onSubmitted, onManage }: {
  detail: SkillDetail; sourceRevision: string; services: InstallationServices; initiatedFrom: HostInstallRequest['initiatedFrom']; onContextStale?(): void; presentation?: 'panel' | 'dialog'; onClose?(): void; onSubmitted?(job: InstallationProgressJob): void; onManage?(item: InstalledSkillList['items'][number]): void;
}) {
  const t = useT();
  const panel = useRef<HTMLElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const [confirmation, setConfirmation] = useState<{ key: string; targetToken: string; reinstall: boolean } | null>(null);
  const writableHost = useWritableHost(services);
  const [scope, setScope] = useState<'project' | 'user'>('user');
  const [upgradeCandidate, setUpgradeCandidate] = useState<{ item: InstalledSkillList['items'][number]; version: string; source: string } | null>(null);
  const [submissionError, setSubmissionError] = useState<string | null>(null);
  const refreshedToken = useRef<string | null>(null);
  const scopeChosen = useRef(false);
  const targets = useQuery({ queryKey: ['skillhub-install-targets', services.sessionId, detail.detailToken], retry: false,
    queryFn: async ({ signal }) => {
      const response = await services.targets(detail.detailToken, signal);
      if (!response.ok && response.error.code === 'skillhub/context-stale') throw new StaleTargetError(t('skillhub.install.detailsStale'));
      return read(response, t);
    } });
  useEffect(() => {
    if (targets.error instanceof StaleTargetError && refreshedToken.current !== detail.detailToken) {
      refreshedToken.current = detail.detailToken;
      onContextStale?.();
    }
  }, [targets.error, detail.detailToken, onContextStale]);
  const host = targets.data?.hostInstanceId ?? '';
  const key = JSON.stringify([services.sessionId, host, sourceRevision, detail.namespace, detail.slug, detail.version, scope]);
  const attempt = useSyncExternalStore(services.requests.subscribe, () => services.requests.get(key), () => undefined);
  const operationId = attempt?.operationId ?? attempt?.operation?.operationId;
  const operation = useInstallationOperation(services, host, operationId);
  const target = targets.data?.targets.find(item => item.scope === scope);
  const local = useQuery({ queryKey: ['skillhub-installed', services.sessionId, sourceRevision], retry: false,
    enabled: true,
    queryFn: async ({ signal }) => read(await services.installed(sourceRevision, signal), t) });
  const current = local.data?.items.find(item => item.currentSource !== false && item.namespace === detail.namespace && item.slug === detail.slug && item.scope === scope);
  const inventoryVerified = !local.isError && !local.isFetching && isInventoryScopeVerified(local.data, scope);
  const upgradeSource = useQuery({ queryKey: ['skillhub-upgrade-source', services.sessionId, sourceRevision], retry: false,
    enabled: !!services.upgrades && !!services.registryIdentity && current?.state === 'present' && current.version !== detail.version,
    queryFn: () => services.registryIdentity!(sourceRevision) });
  const versionUpdate = useQuery({ queryKey: ['skillhub-update-check', services.sessionId, sourceRevision, current?.itemKey, detail.version], retry: false,
    enabled: !!services.upgrades && !!services.checkVersionUpdate && inventoryVerified && current?.state === 'present' && current.version !== detail.version,
    queryFn: async ({ signal }) => read(await services.checkVersionUpdate!(sourceRevision, current!.itemKey, detail.version, signal), t) });
  const absent = inventoryVerified && !current;
  const records = local.data?.items.filter(item => item.currentSource !== false && item.namespace === detail.namespace && item.slug === detail.slug) ?? [];
  const result = operation.data ?? attempt?.operation;
  const completed = result?.phase === 'completed';
  const progressVisible = !!attempt && !completed;
  useEffect(() => {
    if (scopeChosen.current || !targets.data || !local.data || local.isError || local.isFetching || targets.isFetching) return;
    scopeChosen.current = true;
    const initial = preferredInstallationScope(local.data, detail, targets.data.targets.map(item => item.scope));
    if (initial) setScope(initial);
  }, [targets.data, targets.isFetching, local.data, local.isError, local.isFetching, detail]);
  useEffect(() => {
    if (attempt && onSubmitted && (attempt.state === 'submitting' || attempt.state === 'unresolved'
      || (result && !['completed', 'failed', 'unknown', 'recovery-required'].includes(result.phase)))) {
      onSubmitted({ key, sessionId: services.sessionId, sourceRevision, hostInstanceId: host,
        namespace: detail.namespace, slug: detail.slug, version: detail.version, title: detail.title, scope });
    }
  }, [attempt, result, onSubmitted, key, services.sessionId, sourceRevision, host, detail, scope]);
  function manage() {
    if (!current || !inventoryVerified) return;
    try { if (onManage) onManage(current); else services.manageInstalled?.(sourceRevision, current); }
    catch { setSubmissionError(t('skillhub.install.cannotOpenManagement')); }
  }
  function submit(reinstall = false) {
    if (!target || !host || (!attempt && !writableHost.canWrite)) return;
    if (reinstall && (!absent || !writableHost.canWrite || operation.data?.phase !== 'completed' || !operationId)) return;
    setSubmissionError(null);
    const pending = services.requests.submit(key, { detailToken: detail.detailToken, targetToken: target.targetToken,
      hostInstanceId: host, initiatedFrom }, async input => read(await services.start(input, new AbortController().signal), t), reinstall ? operationId : undefined, t)
      .catch(error => setSubmissionError(error instanceof Error ? error.message : t('skillhub.install.cannotSaveRequest')));
    if (services.requests.get(key)) onSubmitted?.({ key, sessionId: services.sessionId, sourceRevision, hostInstanceId: host, namespace: detail.namespace, slug: detail.slug, version: detail.version, title: detail.title, scope });
    void pending;
  }
  return <section ref={panel} aria-label={t('skillhub.install.installSkill')} className={`astron-sh-install-panel${presentation === 'dialog' ? ' astron-sh-install-dialog-control' : ''}`}>
    {presentation === 'panel' && <h3>{t('skillhub.install.installManagement')}</h3>}
    {upgradeCandidate && services.upgrades && <UpgradeControl key={`${upgradeCandidate.item.itemKey}:${upgradeCandidate.version}`} presentation="dialog" eligible
      services={services.upgrades} sourceRevision={sourceRevision} source={upgradeCandidate.source} item={upgradeCandidate.item}
      targetVersion={upgradeCandidate.version} onClosed={() => setUpgradeCandidate(null)} />}
    <HostWriteStatus state={writableHost} />
    <div className="astron-sh-install-scope">
      <label className="astron-sh-scope-field">{t('skillhub.install.installScope')} <SelectField label={t('skillhub.install.installScope')} value={scope} disabled={attempt?.state === 'submitting'} onValueChange={value => { scopeChosen.current = true; setScope(value as 'project' | 'user'); }}
      options={[{ value: 'project', label: t('skillhub.install.thisProjectOnly'), disabled: !targets.data?.targets.some(item => item.scope === 'project') && !records.some(item => item.scope === 'project') }, { value: 'user', label: t('skillhub.install.allProjects'), disabled: !targets.data?.targets.some(item => item.scope === 'user') && !records.some(item => item.scope === 'user') }]} /></label>
    </div>
    <p className="astron-sh-scope-help">{scope === 'project' ? t('skillhub.install.availableInThisProject') : t('skillhub.install.availableInAllUserProjects')}</p>
    {targets.isError && <p role="alert">{t('skillhub.install.cannotReadTarget')}<Button size="sm" onClick={() => { void targets.refetch(); }}>{t('skillhub.install.retry')}</Button></p>}
    {local.isPending || (!local.data && local.isFetching) ? <p role="status">{t('skillhub.install.readingInstallState')}</p>
      : !isInventoryScopeVerified(local.data, scope) || local.isError ? <p role="alert">{t('skillhub.install.installStateUnavailable')}<Button size="sm" onClick={() => { void local.refetch(); }}>{t('skillhub.install.retry')}</Button></p>
        : current ? <div className="astron-sh-current-install" data-state={current.state} data-installation-state={current.installationState}>
          <strong>{current.state === 'present' ? t('skillhub.install.installedVersion', { version: current.version }) : t('skillhub.install.installRecordAbnormal')}</strong>{current.installationState === 'disabled' && <span className="astron-sh-disabled-label">{t('skillhub.install.disabled')}</span>}
          {(onManage || services.manageInstalled) && <Button size="sm" variant="destructive" disabled={!inventoryVerified} onClick={manage}>{current.state === 'present' ? t('skillhub.install.uninstall') : t('skillhub.install.manage')}</Button>}
        </div> : records.length > 0 ? <p className="astron-sh-other-install">{t('skillhub.install.installedColon')}{records.map(item => `${item.scope === 'user' ? t('skillhub.install.allProjects') : t('skillhub.install.thisProjectOnly')} v${item.version}`).join(', ')}</p> : null}
    {upgradeSource.isError && <p role="alert">{t('skillhub.install.cannotVerifySource')}<Button size="sm" onClick={() => { void upgradeSource.refetch(); }}>{t('skillhub.install.retry')}</Button></p>}
    {inventoryVerified && !current && (!attempt || completed) && <Button ref={trigger} variant="default" disabled={!writableHost.canWrite || !target || targets.isFetching}
      onClick={() => { if (!target) return; if (presentation === 'dialog') submit(completed); else setConfirmation({ key, targetToken: target.targetToken, reinstall: completed }); }}>
      {scope === 'project' ? t('skillhub.install.installToThisProject') : t('skillhub.install.installToAllProjects')}</Button>}
    <div className="astron-sh-install-actions">
      {inventoryVerified && current?.state === 'present' && current.installationState !== 'disabled' && <UseSkillButton label={current.version === detail.version ? t('skillhub.install.useThisSkill') : t('skillhub.install.useInstalledVersion')} services={services.skillUse} revision={sourceRevision} itemKey={current.itemKey} onHandoff={onClose} onUsed={onClose} />}
    {current?.state === 'present' && current.version !== detail.version && services.checkVersionUpdate && <div className="astron-sh-version-action">
      {versionUpdate.isFetching ? <p role="status">{t('skillhub.install.checkingSelectedVersion')}</p> : versionUpdate.isError ? <p role="alert">{t('skillhub.install.cannotVerifySelectedVersion')}<Button size="sm" onClick={() => { void versionUpdate.refetch(); }}>{t('skillhub.install.retry')}</Button></p>
        : versionUpdate.data?.state === 'upgradable' && versionUpdate.data.candidateVersion === detail.version ? <Button size="sm" variant="outline" disabled={!inventoryVerified || !writableHost.canWrite || !upgradeSource.data || upgradeSource.isError || upgradeSource.isFetching} onClick={() => { if (upgradeSource.data) setUpgradeCandidate({ item: current, version: detail.version, source: upgradeSource.data }); }}>{t('skillhub.install.upgradeToVersion', { version: detail.version })}</Button>
          : versionUpdate.data && <p role="status">{selectedVersionUpdateMessage(versionUpdate.data, t)}</p>}
    </div>}
      {current?.state === 'present' && records.filter(item => item.scope === scope).length === 1 && <ToggleControl title={detail.title} presentation="button" eligible={inventoryVerified} services={services.management} revision={sourceRevision} item={current} />}
    </div>
    {current && completed && (result.warningCount > 0 || !!result.resultDetails?.warnings.length) && <p role="alert">{t('skillhub.install.installHasWarnings')}</p>}
    {submissionError && <p role="alert">{submissionError}</p>}
    {progressVisible && attempt && <InstallationProgressSummary attempt={attempt} operation={operation.data ?? attempt.operation} readFailed={operation.isError || operation.data === null}
      onCheck={() => { if (attempt.state === 'unresolved') submit(); else void operation.refetch(); }} />}
    {presentation === 'dialog' && <Button onClick={onClose}>{attempt ? t('skillhub.install.close') : t('skillhub.install.cancel')}</Button>}
    <Dialog open={confirmation !== null} onOpenChange={open => { if (!open) setConfirmation(null); }}>
      <DialogContent container={panel.current} onCloseAutoFocus={event => { event.preventDefault(); trigger.current?.focus(); }}>
        <DialogTitle>{confirmation?.reinstall ? t('skillhub.install.confirmReinstallSkill') : t('skillhub.install.confirmInstallSkill')}</DialogTitle>
        <DialogDescription>{t('skillhub.install.confirmInstallDescription')}</DialogDescription>
        <dl><dt>{t('skillhub.install.skill')}</dt><dd>@{detail.namespace}/{detail.slug}</dd><dt>{t('skillhub.install.version')}</dt><dd>{detail.version}</dd>
          <dt>{t('skillhub.install.installScope')}</dt><dd>{scope === 'project' ? t('skillhub.install.thisProjectOnly') : t('skillhub.install.allProjects')}</dd></dl>
        {(confirmation?.key !== key || confirmation?.targetToken !== target?.targetToken) && <p role="alert">{t('skillhub.install.contextChangedConfirm')}</p>}
        <div className="astron-sh-dialog-actions"><Button onClick={() => setConfirmation(null)}>{t('skillhub.install.cancel')}</Button>
          <Button variant="default" disabled={(confirmation?.key !== key || confirmation?.targetToken !== target?.targetToken) || !writableHost.canWrite || !target || targets.isFetching || attempt?.state === 'submitting' || !inventoryVerified || !!current}
            onClick={() => { if ((confirmation?.key !== key || confirmation?.targetToken !== target?.targetToken)) return; if (!inventoryVerified || current) return; const reinstall = confirmation.reinstall; setConfirmation(null); submit(reinstall); }}>{t('skillhub.install.confirmInstall')}</Button></div>
      </DialogContent>
    </Dialog>
  </section>;
}

class StaleTargetError extends Error {}

/** Prefer the scope already installed, rather than presenting a misleading second install. */
export function preferredInstallationScope(inventory: InstalledSkillList, detail: Pick<SkillDetail, 'namespace' | 'slug'>, available: readonly ('user' | 'project')[]): 'user' | 'project' | undefined {
  const records = inventory.items.filter(item => item.currentSource !== false && item.namespace === detail.namespace && item.slug === detail.slug);
  return (['project', 'user'] as const).find(scope => records.some(item => item.scope === scope))
    ?? (available.includes('user') ? 'user' : undefined);
}

export function selectedVersionUpdateMessage(update: InstalledUpdateCheck, t: Translate = zhT): string {
  if (update.state === 'current') return t('skillhub.install.alreadyThisVersion');
  const messages: Record<string, string> = { 'remote-older': t('skillhub.install.versionOlderNoDowngrade'), 'unknown-order': t('skillhub.install.versionCompareUnreliable'),
    'same-version-content-changed': t('skillhub.install.versionContentChanged'), 'local-record-unverified': t('skillhub.install.verifyCurrentInstallFirst') };
  return messages[update.reason] ?? t('skillhub.install.versionNotUpgradable');
}
