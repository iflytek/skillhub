import { exactInstalledSkill, UseSkillButton } from './use-skill.js';
import { useSyncExternalStore } from 'react';
import { useT } from './use-t.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';
import type { NativeOperation } from '../host/types.js';
import type { InstallationAttempt } from './installation-requests.js';
import type { InstallationServices } from './install-control.js';
import { useInstallationOperation } from './use-installation-operation.js';
import { Button } from './ui.js';
import { SkillAvatar } from './skill-card.js';

export interface InstallationProgressJob {
  key: string; sessionId: string; sourceRevision: string; hostInstanceId: string;
  namespace: string; slug: string; version: string; title: string; scope: 'user' | 'project';
}

export function installationProgressState(attempt: InstallationAttempt | undefined, operation: NativeOperation | null | undefined, readFailed: boolean, t: Translate = zhT) {
  if (attempt?.state === 'submitting') return { label: t('skillhub.install.submittingInstall'), message: t('skillhub.install.pleaseWait'), state: 'running' as const };
  if (!attempt || attempt.state === 'unresolved' || readFailed || operation === null) {
    return { label: t('skillhub.install.installStatusPendingVerification'), message: t('skillhub.install.cannotConfirmResult'), state: 'stopped' as const };
  }
  if (!operation) return { label: t('skillhub.install.submittingInstall'), message: t('skillhub.install.pleaseWait'), state: 'running' as const };
  if (operation.phase === 'completed') {
    const warning = operation.warningCount > 0 || !!operation.resultDetails?.warnings.length || ['incomplete', 'unknown'].includes(operation.recovery ?? '');
    return { label: warning ? t('skillhub.install.installCompletedVerifyWarnings') : t('skillhub.install.installCompleted'),
      message: warning ? t('skillhub.install.verifyInInstalled') : '', state: 'complete' as const };
  }
  if (operation.phase === 'failed') return { label: t('skillhub.install.installIncomplete'), message: t('skillhub.install.verifyStatusThenHandle'), state: 'stopped' as const };
  if (operation.phase === 'recovery-required' || operation.phase === 'unknown') return { label: t('skillhub.install.installResultPendingVerification'), message: t('skillhub.install.recoveryVerificationInInstalled'), state: 'stopped' as const };
  const labels = { accepted: t('skillhub.install.preparingInstall'), staging: t('skillhub.install.downloadingVerifying'), revalidating: t('skillhub.install.verifyingInstallLocation'), committing: t('skillhub.install.writingSkill'), recovering: t('skillhub.install.recoveringVerification') };
  return { label: labels[operation.phase], message: t('skillhub.install.processingPleaseWait'), state: 'running' as const };
}

/** Indeterminate until a verified completion; phase names are not percentages. */
export function InstallationProgressSummary({ attempt, operation, readFailed, onCheck }: {
  attempt: InstallationAttempt | undefined; operation: NativeOperation | null | undefined; readFailed: boolean; onCheck?(): void;
}) {
  const t = useT();
  const view = installationProgressState(attempt, operation, readFailed, t);
  return <div className="astron-sh-install-progress" data-state={view.state}>
    <strong role={view.state === 'stopped' ? 'alert' : 'status'}>{view.label}</strong>
    <div role="progressbar" aria-label={t('skillhub.install.installProgress')} aria-valuemin={0} aria-valuemax={100} aria-valuenow={view.state === 'complete' ? 100 : undefined} aria-valuetext={view.label}
      className="astron-sh-install-progress-track" data-state={view.state}><span /></div>
    {view.message && <p>{view.message}</p>}
    {onCheck && view.state !== 'running' && (view.state !== 'complete' || !!operation?.warningCount || ['incomplete', 'unknown'].includes(operation?.recovery ?? ''))
      && <Button size="sm" variant="ghost" onClick={onCheck}>{t('skillhub.install.verifyStatus')}</Button>}
  </div>;
}

export function InstallationProgressPanel({ job, services, onUsed }: { job: InstallationProgressJob; services: InstallationServices; onUsed?(): void }) {
  const t = useT();
  const attempt = useSyncExternalStore(services.requests.subscribe, () => services.requests.get(job.key), () => undefined);
  const operation = useInstallationOperation(services, job.hostInstanceId, attempt?.operationId ?? attempt?.operation?.operationId);
  async function check() {
    if (!attempt) return;
    if (attempt.state === 'unresolved') await services.requests.submit(job.key, attempt.request, async input => {
      const response = await services.start(input, new AbortController().signal);
      if (!response.ok) throw new Error(t('skillhub.install.cannotConfirmOriginalRequest'));
      return response.value;
    }, undefined, t);
    else await operation.refetch();
  }
  const completed = (operation.data ?? attempt?.operation)?.phase === 'completed' && !operation.isError;
  return <section className="astron-sh-install-progress-item" aria-label={t('skillhub.install.installProgressFor', { title: job.title })}>
    <header><SkillAvatar name={job.title} namespace={job.namespace} slug={job.slug} /><div><strong>{job.title}</strong><p>v{job.version} · {job.scope === 'project' ? t('skillhub.install.thisProjectOnly') : t('skillhub.install.allProjects')}</p></div>
    </header>
    <InstallationProgressSummary attempt={attempt} operation={operation.data ?? attempt?.operation} readFailed={operation.isError || operation.data === null} onCheck={() => { void check(); }} />
    <div className="astron-sh-install-progress-actions">{completed && <UseSkillButton services={services.skillUse} revision={job.sourceRevision} resolve={async signal => {
      const inventory = await services.installed(job.sourceRevision, signal);
      if (!inventory.ok) throw new Error(t('skillhub.install.cannotVerifyCurrentInstall'));
      return exactInstalledSkill(inventory.value, { ...job, registry: (operation.data ?? attempt?.operation)?.context.sourceIdentity })?.itemKey ?? '';
    }} onHandoff={onUsed} onUsed={onUsed} />}</div>
  </section>;
}
