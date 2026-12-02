import { useQuery } from '@tanstack/react-query';
import { exactInstalledSkill, UseSkillButton, type SkillUseServices } from './use-skill.js';
import { useEffect, useRef, useState } from 'react';
import type { RemoteResult } from '@deepseek-ai/dsh-typert-protocol';
import type { InstalledSkillList, NativeOperation } from '../host/types.js';
import { Button, Dialog, DialogContent, DialogTitle, DialogDescription } from './ui.js';
import { Icon } from './skill-card.js';
import { OperationSurfaceStyles } from './operation-styles.js';
import { useInstallationOperation } from './use-installation-operation.js';
import { useT } from './use-t.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zh } from './locales/mgmt.js';

function msg(key: string, t?: Translate, params?: Record<string, unknown>): string {
  if (t) return t(key, params);
  const template = zh[key] ?? key;
  return params ? template.replace(/\{(\w+)\}/g, (_, name: string) => String(params[name] ?? '')) : template;
}

export const MAX_TRANSFER_BYTES = 8 * 1024 * 1024;
export interface PackagePreview { previewId: string; name: string; summary?: string; files: number; bytes: number; expiresAt: string }
export interface PackageTransferServices {
  preview(revision: string, base64: string, signal: AbortSignal): Promise<RemoteResult<PackagePreview>>;
  confirm(revision: string, preview: string, scope: 'user' | 'project', requestKey: string, signal: AbortSignal): Promise<RemoteResult<NativeOperation | null>>;
}
export function encodePackage(bytes: Uint8Array, t?: Translate): string {
  if (!bytes.length || bytes.length > MAX_TRANSFER_BYTES) throw new Error(msg('skillhub.mgmt.selectZipUnder8MiB', t));
  let text = '';
  for (let start = 0; start < bytes.length; start += 16384) text += String.fromCharCode(...bytes.subarray(start, start + 16384));
  return btoa(text);
}
export function packageDownload(base64: string, filename: string, t?: Translate): void {
  const text = atob(base64);
  if (!text.length || text.length > MAX_TRANSFER_BYTES) throw new Error(msg('skillhub.mgmt.exportExceedsLimit', t));
  const bytes = Uint8Array.from(text, char => char.charCodeAt(0));
  const url = URL.createObjectURL(new Blob([bytes], { type: 'application/zip' }));
  const link = document.createElement('a');
  link.href = url; link.download = filename.replace(/[\\/]/g, '_');
  document.body.append(link); link.click(); link.remove();
  // Give the browser time to begin consuming the download before releasing it.
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
export function PackagePreviewContent({ preview }: { preview: PackagePreview }) {
  const t = useT();
  return <section className="astron-sh-package-preview" aria-label={t('skillhub.mgmt.packagePreview')}>
    <strong className="astron-sh-package-name">{preview.name}</strong>
    {preview.summary && <div className="astron-sh-package-summary" role="region" aria-label={t('skillhub.mgmt.skillDescription')} tabIndex={0}>{preview.summary}</div>}
    <p className="astron-sh-package-count">{t('skillhub.mgmt.filesCount', { count: String(preview.files) })} · {(preview.bytes / 1024).toFixed(1)} KB</p>
  </section>;
}
export function importProgressView(operation: Pick<NativeOperation, 'phase' | 'warningCount' | 'recovery' | 'resultDetails'> | undefined, confirming: boolean, readFailed: boolean, t?: Translate) {
  if (readFailed) return { label: msg('skillhub.mgmt.importStatusPending', t), state: 'stopped' as const };
  if (!operation) return { label: confirming ? msg('skillhub.mgmt.confirmingImport', t) : msg('skillhub.mgmt.awaitingImportConfirmation', t), state: confirming ? 'running' as const : 'ready' as const };
  if (operation.phase === 'completed') {
    if (['incomplete', 'unknown'].includes(operation.recovery ?? '')) return { label: msg('skillhub.mgmt.importResultPending', t), state: 'stopped' as const };
    const warning = operation.warningCount > 0 || !!operation.resultDetails?.warnings.length;
    return { label: warning ? msg('skillhub.mgmt.importCompleteWithWarnings', t) : msg('skillhub.mgmt.importSuccess', t), state: 'complete' as const };
  }
  if (['failed', 'unknown', 'recovery-required'].includes(operation.phase)) return { label: operation.phase === 'failed' ? msg('skillhub.mgmt.importIncomplete', t) : msg('skillhub.mgmt.importStatusPending', t), state: 'stopped' as const };
  const labels = { accepted: msg('skillhub.mgmt.prepareImport', t), staging: msg('skillhub.mgmt.validatingPackage', t), revalidating: msg('skillhub.mgmt.verifyingInstallLocation', t), committing: msg('skillhub.mgmt.writingSkill', t), recovering: msg('skillhub.mgmt.recoveringVerification', t) };
  return { label: labels[operation.phase as keyof typeof labels] ?? msg('skillhub.mgmt.importing', t), state: 'running' as const };
}
export function PackageImport({ transfer, revision, contextKey, services, onCompleted }: {
  transfer: PackageTransferServices; revision: string; contextKey: string;
  services: { sessionId: string; skillUse?: SkillUseServices; list?(revision: string, signal: AbortSignal): Promise<RemoteResult<InstalledSkillList>>; operation(id: string, host: string): Promise<RemoteResult<NativeOperation | null>> }; onCompleted(): void;
}) {
  const t = useT();
  const [container, setContainer] = useState<HTMLSpanElement | null>(null);
  const [open, setOpen] = useState(false);
  const [preview, setPreview] = useState<PackagePreview>();
  const [scope, setScope] = useState<'user' | 'project'>('project');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [accepted, setAccepted] = useState<NativeOperation>();
  const request = useRef<AbortController>();
  const requestKey = useRef('');
  const confirming = useRef(false);
  const file = useRef<HTMLInputElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const receipt = useInstallationOperation(services, accepted?.context.hostInstanceId ?? '', accepted?.operationId);
  const operation = receipt.data ?? accepted;
  const progress = importProgressView(operation, busy && !!preview, receipt.isError || receipt.data === null, t);
  const installed = useQuery({ queryKey: ['skillhub-import-result', contextKey, operation?.operationId],
    enabled: progress.state === 'complete' && !!services.list, retry: false,
    queryFn: async ({ signal }) => {
      const response = await services.list!(revision, signal);
      signal.throwIfAborted();
      if (!response.ok || operation?.context.sourceIdentity !== 'local:import' || operation.namespace !== 'local' || operation.slug !== preview?.name) throw new Error(t('skillhub.mgmt.cannotVerifyImportRecord'));
      const match = exactInstalledSkill(response.value, { registry: 'local:import', namespace: 'local', slug: operation.slug, version: 'local', scope });
      return match?.sourceKind === 'local-import' ? match : null;
    } });
  useEffect(() => () => request.current?.abort(), [contextKey]);
  useEffect(() => {
    request.current?.abort(); setOpen(false); setPreview(undefined); setAccepted(undefined); setBusy(false); setError('');
  }, [contextKey]);
  useEffect(() => { if (receipt.data?.phase === 'completed') onCompleted(); }, [receipt.data?.phase]);
  async function choose(selected: File) {
    request.current?.abort();
    const controller = new AbortController(); request.current = controller;
    setOpen(true); setBusy(true); setError(''); setPreview(undefined); setAccepted(undefined); setScope('project');
    try {
      if (!selected.name.toLowerCase().endsWith('.zip') || selected.size > MAX_TRANSFER_BYTES) throw new Error(t('skillhub.mgmt.selectZipUnder8MiB'));
      const bytes = new Uint8Array(await selected.arrayBuffer()); controller.signal.throwIfAborted();
      const response = await transfer.preview(revision, encodePackage(bytes, t), controller.signal);
      controller.signal.throwIfAborted();
      if (!response.ok) throw new Error(t('skillhub.mgmt.cannotReadPackage'));
      setPreview(response.value); requestKey.current = crypto.randomUUID();
    } catch (failure) { if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : t('skillhub.mgmt.cannotReadPackageShort')); }
    finally { if (!controller.signal.aborted) setBusy(false); }
  }
  async function confirm() {
    if (!preview || busy || accepted || confirming.current) return;
    confirming.current = true;
    const controller = new AbortController(); request.current = controller; setBusy(true); setError('');
    try {
      const response = await transfer.confirm(revision, preview.previewId, scope, requestKey.current, controller.signal);
      controller.signal.throwIfAborted();
      if (!response.ok || !response.value) throw new Error(t('skillhub.mgmt.cannotConfirmImport'));
      setAccepted(response.value);
    } catch (failure) { if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : t('skillhub.mgmt.importNotConfirmed')); }
    finally { confirming.current = false; if (!controller.signal.aborted) setBusy(false); }
  }
  return <span ref={setContainer}><OperationSurfaceStyles />
    <input ref={file} type="file" accept=".zip,application/zip" aria-label={t('skillhub.mgmt.chooseSkillZip')} hidden onChange={event => { const selected = event.target.files?.[0]; event.target.value = ''; if (selected) void choose(selected); }} />
    <Button ref={trigger} disabled={!!accepted && !['completed', 'failed', 'recovery-required', 'unknown'].includes(operation?.phase ?? '')} onClick={() => file.current?.click()}><Icon name="upload" />{t('skillhub.mgmt.importPackage')}</Button>
    <Dialog open={open} onOpenChange={next => { if (!next) { request.current?.abort(); setBusy(false); } setOpen(next); }}><DialogContent container={container} className="astron-sh-dialog astron-sh-package-dialog astron-sh-operation-dialog" onCloseAutoFocus={event => {
      event.preventDefault();
      if (trigger.current && !trigger.current.disabled) trigger.current.focus();
      else trigger.current?.closest('.skillhub-installed-toolbar')?.querySelector<HTMLInputElement>('input[type=search]')?.focus();
    }}>
      <DialogTitle>{t('skillhub.mgmt.importPackage')}</DialogTitle><DialogDescription>{t('skillhub.mgmt.installLocallyNoUpload')}</DialogDescription>
      <div className="astron-sh-package-body">
      {preview && <PackagePreviewContent preview={preview} />}
      {busy && !preview && <p role="status">{t('skillhub.mgmt.checkingPackage')}</p>}
      {(error || receipt.isError) && <p role="alert">{error || t('skillhub.mgmt.importStatusUnavailable')}</p>}
      </div>
      {preview && <div className="astron-sh-package-scope" role="radiogroup" aria-label={t('skillhub.mgmt.installScope')}>{([['project', t('skillhub.mgmt.thisProjectOnly')], ['user', t('skillhub.mgmt.allProjects')]] as const).map(([value, label]) => <label key={value} className="astron-sh-scope-choice"><input type="radio" name={`package-scope-${preview.previewId}`} value={value} checked={scope === value} disabled={busy || !!accepted} onChange={() => setScope(value)} />{label}</label>)}</div>}
      {preview && <section className="astron-sh-package-result" aria-label={t('skillhub.mgmt.importResult')} data-state={progress.state}>
        <strong role={progress.state === 'stopped' ? 'alert' : 'status'}>{progress.label}</strong>
        {progress.state !== 'ready' && <div className="astron-sh-install-progress-track" data-state={progress.state} role="progressbar" aria-label={t('skillhub.mgmt.importProgress')} aria-valuemin={0} aria-valuemax={100} aria-valuenow={progress.state === 'complete' ? 100 : undefined} aria-valuetext={progress.label}><span /></div>}
        <div className="astron-sh-package-result-action">{progress.state === 'stopped' && <p>{t('skillhub.mgmt.checkStatusInInstalled')}</p>}{progress.state === 'complete' && (installed.isError || installed.data === null) && <p>{t('skillhub.mgmt.installRecordUnconfirmedCheckInstalled')}</p>}{progress.state === 'complete' && installed.data && services.skillUse && <UseSkillButton services={services.skillUse} revision={revision} label={t('skillhub.mgmt.useSkill')} resolve={async signal => {
          const inventory = await services.list!(revision, signal);
          if (!inventory.ok) throw new Error(t('skillhub.mgmt.cannotVerifyImportRefreshInstalled'));
          const exact = exactInstalledSkill(inventory.value, { registry: 'local:import', namespace: 'local', slug: operation!.slug, version: 'local', scope });
          if (exact?.sourceKind !== 'local-import') throw new Error(t('skillhub.mgmt.importRecordChangedRefreshInstalled'));
          return exact.itemKey;
        }} onUsed={() => setOpen(false)} onHandoff={() => setOpen(false)} onError={setError} />}</div>
      </section>}
      <div className="astron-sh-dialog-actions"><Button onClick={() => { request.current?.abort(); setBusy(false); setOpen(false); }}>{t('skillhub.mgmt.close')}</Button>{preview && !accepted && <Button variant="default" disabled={busy} onClick={() => { void confirm(); }}><Icon name="upload" />{t('skillhub.mgmt.confirmImport')}</Button>}</div>
    </DialogContent></Dialog>
  </span>;
}
