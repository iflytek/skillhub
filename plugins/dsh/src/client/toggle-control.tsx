import { OperationSurfaceStyles } from './operation-styles.js';
import { useCallback, useRef, useState } from 'react';
import type { ConversationManagementResult, InstalledSkillList } from '../host/types.js';
import { ManagementConfirmation, refreshManagementLocation, verifyManagementReference, type ManagementViewServices } from './management-tool-view.js';
import { Button, Dialog, DialogContent, DialogTitle, DialogDescription } from './ui.js';
import { useT } from './use-t.js';

type Item = InstalledSkillList['items'][number];
/** Both page and conversation actions use the same native confirmation and exact Host plan. */
export function ToggleControl({ services, revision, item, onRefreshed, eligible = true, presentation = 'menu', title }: {
  services?: ManagementViewServices; revision: string; item: Item; eligible?: boolean; presentation?: 'menu' | 'button'; title?: string; onRefreshed?(item: Item): void;
}) {
  const t = useT();
  const [open, setOpen] = useState(false);
  const [more, setMore] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const [receipt, setReceipt] = useState<ConversationManagementResult>();
  const [container, setContainer] = useState<HTMLDivElement | null>(null);
  const request = useRef<string>();
  const lock = useRef(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const refreshed = useRef(false);
  const refresh = useCallback(() => {
    if (!services || !receipt || refreshed.current) return;
    refreshed.current = true;
    void refreshManagementLocation(services, revision, receipt.item).then(list => {
      onRefreshed?.(list.items.find(candidate => candidate.locationKey === receipt.item.locationKey)!);
      setReceipt(undefined); setOpen(false); request.current = undefined; refreshed.current = false;
    }).catch(() => { refreshed.current = false; setError(t('skillhub.ui.refreshFailedAfterSave')); });
  }, [services, revision, receipt, onRefreshed, t]);
  if (!services || item.state !== 'present') return null;
  const disabled = item.installationState === 'disabled';
  async function begin() {
    if (!services || !eligible || lock.current || receipt || error) return;
    lock.current = true; setPending(true); setMore(false); setOpen(true);
    try {
      await verifyManagementReference(services, revision, item.itemKey, new AbortController().signal);
      request.current ??= crypto.randomUUID();
      const response = await services.begin(revision, item.itemKey, disabled ? 'enable' : 'disable', null, request.current, new AbortController().signal);
      services.assertCurrent();
      if (!response.ok) throw new Error(t('skillhub.ui.installationRecordChanged'));
      if (response.value.status === 'cancelled') { request.current = undefined; setOpen(false); }
      else setReceipt(response.value);
    } catch { setError(t('skillhub.ui.installationRecordChanged')); }
    finally { lock.current = false; setPending(false); }
  }
  return <div ref={setContainer} className="astron-sh-toggle-control" data-installation-state={item.installationState}
    onBlur={event => { if (!event.currentTarget.contains(event.relatedTarget as Node | null)) setMore(false); }}
    onKeyDown={event => { if (event.key === 'Escape' && more) { event.preventDefault(); setMore(false); trigger.current?.focus(); } }}>
    <OperationSurfaceStyles />{receipt || error ? <Button size="sm" variant="ghost" onClick={() => setOpen(true)}>{t('skillhub.ui.viewToggleResult')}</Button>
      : disabled ? <Button size="sm" variant={presentation === 'button' ? 'default' : 'outline'} disabled={pending || !eligible} onClick={() => void begin()}>{t('skillhub.ui.enable')}</Button>
        : presentation === 'button' ? <Button size="sm" variant="ghost" disabled={pending || !eligible} onClick={() => void begin()}>{t('skillhub.ui.disable')}</Button>
          : <><Button ref={trigger} size="sm" variant="ghost" aria-label={t('skillhub.ui.moreActions')} aria-expanded={more} disabled={pending || !eligible} onClick={() => setMore(value => !value)}>{t('skillhub.ui.manage')}</Button>
          {more && <Button size="sm" variant="ghost" disabled={pending || !eligible} onClick={() => void begin()}>{t('skillhub.ui.disable')}</Button>}</>}
    {container && <Dialog open={open} onOpenChange={value => { if (!pending) setOpen(value); }}><DialogContent className="astron-sh-dialog astron-sh-operation-confirm" container={container}>
      <DialogTitle>{receipt?.action === 'enable' || (!receipt && disabled) ? t('skillhub.ui.enableSkill') : t('skillhub.ui.disableSkill')}</DialogTitle>
      <DialogDescription className="astron-sh-sr-only">{t('skillhub.ui.confirmAfterVerifyLocation')}</DialogDescription>
      {pending && <p role="status">{t('skillhub.ui.checkingInstallationState')}</p>}
      {error && <p role="alert">{error}</p>}
      {receipt && <ManagementConfirmation presentation="dialog" title={title} initial={receipt} services={services} onCompleted={refresh} onCancelled={() => { setReceipt(undefined); request.current = undefined; setOpen(false); }} />}
    </DialogContent></Dialog>}
  </div>;
}
