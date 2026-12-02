import type { RemoteResult, TypertRemoteNamespaceMap } from '@deepseek-ai/dsh-typert-protocol';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import type { TeamRole, Visibility } from '../host/account-types.js';
import { Button, Dialog, DialogContent, DialogDescription, DialogTitle } from './ui.js';
import { catalogError } from './catalog-error.js';
import { useState, type ReactNode } from 'react';
import { useT } from './use-t.js';
import { zhT } from './strings.js';

export type AccountRemote = TypertRemoteNamespaceMap['skillhub'];
export function valueOf<T>(result: RemoteResult<T>): T {
  if (!result.ok) throw catalogError(result.error);
  return result.value;
}
export function visibilityLabels(t: Translate = zhT): Record<Visibility, string> {
  return { PRIVATE: t('skillhub.account.visibilityPrivate'), NAMESPACE_ONLY: t('skillhub.account.visibilityNamespaceOnly'), PUBLIC: t('skillhub.account.visibilityPublic') };
}
export function roleLabels(t: Translate = zhT): Record<TeamRole, string> {
  return { ADMIN: t('skillhub.account.roleAdmin'), MEMBER: t('skillhub.account.roleMember'), OWNER: t('skillhub.account.roleOwner') };
}
export function namespaceStatusLabels(t: Translate = zhT): Record<string, string> {
  return { ACTIVE: t('skillhub.account.namespaceStatusActive'), FROZEN: t('skillhub.account.namespaceStatusFrozen'), ARCHIVED: t('skillhub.account.namespaceStatusArchived') };
}
export function namespaceTypeLabels(t: Translate = zhT): Record<string, string> {
  return { TEAM: t('skillhub.account.namespaceTypeTeam'), GLOBAL: t('skillhub.account.namespaceTypeGlobal'), CATALOG: t('skillhub.account.namespaceTypeCatalog') };
}
// Native selects avoid nested modal layers inside account dialogs.
export function AccountSelect({ label, value, disabled, options, onValueChange }: {
  label: string; value: string; disabled?: boolean; options: { value: string; label: string }[]; onValueChange(value: string): void;
}) {
  return <select className="astron-sh-input" aria-label={label} value={value} disabled={disabled} onChange={event => onValueChange(event.target.value)}>
    {options.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
  </select>;
}
export function AccountDialog({ title, description, close, busy = false, children, actions, closeLabel, returnFocus }: {
  title: string; description: string; close(): void; busy?: boolean; children: ReactNode; actions?: ReactNode; closeLabel?: string; returnFocus?: HTMLElement | null | (() => HTMLElement | null);
}) {
  const t = useT();
  const [anchor, setAnchor] = useState<HTMLSpanElement | null>(null);
  const [opener] = useState(() => typeof document === 'undefined' ? null : document.activeElement);
  return <><span ref={setAnchor} /><Dialog open onOpenChange={open => { if (!open && !busy) close(); }}>
    <DialogContent container={anchor} className="astron-sh-account-form" aria-busy={busy} onOpenAutoFocus={event => {
      if (!(event.target instanceof HTMLElement)) return;
      const field = event.target.querySelector('.astron-sh-account-dialog-body')?.querySelector<HTMLElement>('input:not([disabled]):not([hidden]):not([type="hidden"]),select:not([disabled]),button:not([disabled]),[role="combobox"]:not([disabled])')
        ?? event.target.querySelector<HTMLElement>('[data-account-cancel]');
      if (field) { event.preventDefault(); field.focus(); }
    }} onCloseAutoFocus={event => {
      const target = (typeof returnFocus === 'function' ? returnFocus() : returnFocus) ?? opener;
      if (target instanceof HTMLElement && target.isConnected) { event.preventDefault(); target.focus(); }
    }}>
      <header className="astron-sh-account-dialog-header"><div><DialogTitle>{title}</DialogTitle><DialogDescription>{description}</DialogDescription></div>
        <Button size="icon" variant="ghost" aria-label={t('skillhub.account.closeDialog', { title })} disabled={busy} onClick={close}><svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" aria-hidden="true"><path d="m6 6 12 12M6 18 18 6" /></svg></Button>
      </header>
      <div className="astron-sh-account-dialog-body">{children}</div>
      <footer className="astron-sh-account-dialog-footer"><Button data-account-cancel disabled={busy} onClick={close}>{closeLabel ?? (actions ? t('skillhub.account.cancel') : t('skillhub.account.close'))}</Button>{actions}</footer>
    </DialogContent>
  </Dialog></>;
}
export function AccountError({ error, retry, id }: { error: Error | null; retry?: () => void; id?: string }) {
  const t = useT();
  return error ? <p role="alert" id={id} className="astron-sh-account-error">{error.message} {retry && <Button size="sm" onClick={retry}>{t('skillhub.account.retry')}</Button>}</p> : null;
}
