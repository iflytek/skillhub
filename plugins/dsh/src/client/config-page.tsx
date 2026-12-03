import { editSavedRegistry, registryChoices, preserveCurrentRegistry, RegistryConfigError, type SavedRegistry, sameRegistry, validateRegistryConfig } from './registry-config.js';
import { catalogErrorMessage } from './catalog-error.js';
import { Button, Card, CardHeader, CardContent, Input, SelectField, Skeleton, Tabs, TabsList, TabsTrigger, TabsContent } from './ui.js';
import { Icon } from './skill-card.js';
import { ConfigStyles } from './config-styles.js';
import { NativeControlStyles } from './native-control-styles.js';
import { useCallback, useEffect, useId, useRef, useState, useSyncExternalStore, type FormEvent } from 'react';
import type { ConfigForm } from '@deepseek-ai/dsh-client-ui-settings/client';
import type { RegistryConnectionTest, SkillHubConfig, TabMode } from '../host/types.js';
import { useT } from './use-t.js';

type ConnectionResponse = { ok: true; value: RegistryConnectionTest } | { ok: false; error: { code: string; details?: unknown } };
export function ConfigPage({ form, testConnection }: { form: ConfigForm<SkillHubConfig>;
  testConnection(url: string, signal: AbortSignal): Promise<ConnectionResponse>;
}) {
  const id = useId();
  const t = useT();
  const modules = [
    ['versions', t('skillhub.ui.modulesVersions'), t('skillhub.ui.modulesVersionsDescription')],
    ['securityAudit', t('skillhub.ui.modulesSecurityAudit'), t('skillhub.ui.modulesSecurityAuditDescription')],
    ['reviews', t('skillhub.ui.modulesReviews'), t('skillhub.ui.modulesReviewsDescription')],
  ] as const;
  const subscribe = useCallback((listener: () => void) => form.subscribe(listener), [form]);
  const read = useCallback(() => form.getSnapshot(), [form]);
  const state = useSyncExternalStore(subscribe, read);
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, [state.status]);
  const [draft, setDraft] = useState<{ value: SkillHubConfig; revision: number }>();
  const [pending, setPending] = useState(false);
  const [message, setMessage] = useState('');
  const [messageTone, setMessageTone] = useState<'success' | 'error' | 'info'>('info');
  const [tab, setTab] = useState('source');
  const [editingSource, setEditingSource] = useState<number | null>(null);
  const [activeEditor, setActiveEditor] = useState<number | null>(null);
  const editorRevision = useRef(state.revision);
  useEffect(() => {
    if (editorRevision.current === state.revision) return;
    editorRevision.current = state.revision;
    if (!draft) { setEditingSource(null); setActiveEditor(null); }
  }, [state.revision, draft]);
  const value = draft?.value ?? state.value;
  const registryUrl = value?.registryUrl.trim() ?? '';
  const request = useRef<AbortController>();
  const [connection, setConnection] = useState<{ url: string; pending: boolean; passed?: boolean; message: string }>();
  useEffect(() => {
    request.current?.abort();
    request.current = undefined;
    setConnection(undefined);
    return () => { request.current?.abort(); };
  }, [registryUrl]);

  async function test() {
    if (!registryUrl || request.current) return;
    const controller = new AbortController();
    request.current = controller;
    setConnection({ url: registryUrl, pending: true, message: t('skillhub.ui.testingConnection') });
    try {
      const result = await testConnection(registryUrl, controller.signal);
      if (controller.signal.aborted || request.current !== controller) return;
      setConnection({ url: registryUrl, pending: false, passed: result.ok, message: result.ok
        ? t('skillhub.ui.connectionSuccess', { mode: result.value.mode === 'paged' ? t('skillhub.ui.publicCatalogAvailable') : t('skillhub.ui.basicSearchOnly'), ms: result.value.elapsedMs })
        : catalogErrorMessage(result.error) });
    } catch {
      if (!controller.signal.aborted && request.current === controller) {
        setConnection({ url: registryUrl, pending: false, passed: false, message: t('skillhub.ui.connectionFailedTimeout') });
      }
    } finally {
      if (request.current === controller) request.current = undefined;
    }
  }
  const visibleConnection = connection?.url === registryUrl ? connection : undefined;

  if (state.status === 'loading') return <section className="skillhub-controls astron-sh-config" aria-label={t('skillhub.ui.configLoading')}>
    <NativeControlStyles /><ConfigStyles /><h2>{t('skillhub.ui.skillHubSettings')}</h2><p role="status">{t('skillhub.ui.readingConfig')}</p>
    <div className="astron-sh-config-stack" aria-busy="true">{[0, 1].map(key => <Card key={key} aria-hidden="true"><CardHeader><Skeleton className="astron-sh-config-skeleton-title" /><Skeleton /></CardHeader><CardContent className="astron-sh-config-skeleton-content"><Skeleton /><Skeleton /><Skeleton /></CardContent></Card>)}</div>
  </section>;
  if (!value || state.status === 'unavailable') return <p role="status">{t('skillhub.ui.cannotEditHostConfig')}</p>;

  const sources = registryChoices(value);

  function change(next: SkillHubConfig) {
    if (state.revision === undefined) return;
    const current = state.value;
    const unchanged = current && next.registryUrl === current.registryUrl
      && modules.every(([key]) => next.detailTabs[key] === current.detailTabs[key])
      && (next.savedRegistries?.length ?? 0) === (current.savedRegistries?.length ?? 0)
      && (next.savedRegistries ?? []).every((entry, index) => entry.name === current.savedRegistries?.[index]?.name && entry.url === current.savedRegistries?.[index]?.url);
    setDraft(unchanged && (!draft || draft.revision === state.revision) ? undefined : { value: next, revision: draft?.revision ?? state.revision });
    setMessage(''); setMessageTone('info');
  }

  function editSource(index: number, next: SavedRegistry) {
    const active = activeEditor === index || sameRegistry(value?.registryUrl, value?.savedRegistries?.[index]?.url);
    if (active) setActiveEditor(index);
    const changed = editSavedRegistry(value!, index, next);
    change(active ? { ...changed, registryUrl: next.url } : changed);
  }

  async function save(event: FormEvent) {
    event.preventDefault();
    if (!draft || !state.writable || pending) return;
    let validated: SkillHubConfig;
    try { validated = validateRegistryConfig(draft.value); }
    catch (error) {
      setTab('source'); setMessageTone('error');
      if (error instanceof RegistryConfigError && error.savedIndex !== undefined) setEditingSource(error.savedIndex);
      else {
        const next = preserveCurrentRegistry(draft.value);
        setDraft({ value: next, revision: draft.revision });
        setEditingSource(next.savedRegistries?.findIndex(entry => sameRegistry(entry.url, next.registryUrl)) ?? null);
      }
      setMessage(error instanceof Error ? error.message : t('skillhub.ui.checkSourceAddress')); return;
    }
    setPending(true);
    try {
      const accepted = await form.mutate([
        { op: 'set', path: ['registryUrl'], value: validated.registryUrl },
        { op: 'set', path: ['savedRegistries'], value: validated.savedRegistries },
        ...modules.map(([key]) => ({ op: 'set' as const, path: ['detailTabs', key], value: draft.value.detailTabs[key] })),
      ], draft.revision);
      if (accepted) {
        setDraft(undefined); setEditingSource(null); setActiveEditor(null);
        setMessageTone('success'); setMessage(t('skillhub.ui.configSaved'));
      } else {
        setMessageTone('error'); setMessage(t('skillhub.ui.configNotSaved'));
      }
    } catch {
      setMessageTone('error'); setMessage(t('skillhub.ui.saveFailed'));
    } finally { setPending(false); }
  }

  return <form className="skillhub-controls astron-sh-config" noValidate onSubmit={event => void save(event)} aria-label={t('skillhub.ui.configAria')}>
    <NativeControlStyles /><ConfigStyles />
    <header className="astron-sh-config-heading"><h2 ref={heading} tabIndex={-1}>{t('skillhub.ui.skillHubSettings')}</h2><p>{t('skillhub.ui.configHeadingDescription')}</p></header>
    {!state.writable && <p className="astron-sh-config-notice" role="status">{t('skillhub.ui.hostConfigReadOnly')}</p>}
    <Tabs value={tab} onValueChange={setTab}>
      <TabsList className="astron-sh-config-tabs" aria-label={t('skillhub.ui.settingsCategories')}><TabsTrigger value="source">{t('skillhub.ui.skillSource')}</TabsTrigger><TabsTrigger value="display">{t('skillhub.ui.pageDisplay')}</TabsTrigger></TabsList>
      <fieldset disabled={!state.writable || pending} className="astron-sh-config-stack">
      <TabsContent value="source" className="astron-sh-config-panel"><Card className="astron-sh-config-content-card">
        <CardHeader><div className="astron-sh-config-section-heading"><div><h3>{t('skillhub.ui.skillSource')}</h3><p>{t('skillhub.ui.selectSourceDescription')}</p></div>
          <Button size="sm" variant="outline" onClick={() => {
            const next = preserveCurrentRegistry(value);
            const index = next.savedRegistries?.length ?? 0;
            change({ ...next, savedRegistries: [...(next.savedRegistries ?? []), { name: '', url: '' }] }); setEditingSource(index);
          }}><Icon name="plus" />{t('skillhub.ui.addSource')}</Button></div></CardHeader>
        <CardContent><div className="astron-sh-source-list" role="radiogroup" aria-label={t('skillhub.ui.skillSource')}>
          {sources.length === 0 && <p className="astron-sh-config-empty">{t('skillhub.ui.noSourcesAdded')}</p>}
          {sources.map((entry, rowIndex) => {
            const selected = sameRegistry(entry.url, value.registryUrl);
            const current = sameRegistry(entry.url, state.value?.registryUrl);
            const index = entry.savedIndex;
            const editing = index !== null && index === editingSource;
            const key = index === null ? 'legacy' : `saved-${index}`;
            return <div className="astron-sh-source-entry" key={key} data-selected={selected}>
              <div className="astron-sh-source-row"><label className="astron-sh-source-choice" htmlFor={`${id}-${key}`}>
                <input id={`${id}-${key}`} type="radio" name={`${id}-source`} aria-label={t('skillhub.ui.selectSourceIndex', { index: rowIndex + 1, name: entry.name || t('skillhub.ui.newSource') })} checked={selected} disabled={!entry.url.trim()}
                  onChange={() => { setActiveEditor(null); change({ ...preserveCurrentRegistry(value), registryUrl: entry.url }); }} />
                <span className="astron-sh-source-text"><strong>{entry.name || t('skillhub.ui.newSource')}</strong><span>{entry.url || t('skillhub.ui.fillNameAndAddress')}</span></span>
                {(selected || current) && <span className="astron-sh-config-state">{selected && !current ? t('skillhub.ui.pendingSave') : t('skillhub.ui.currentlyUsed')}</span>}
              </label><div className="astron-sh-source-actions">
                <Button size="sm" variant="ghost" aria-label={t('skillhub.ui.editSourceIndex', { index: rowIndex + 1 })} aria-expanded={editing} onClick={() => {
                  if (index === null) { const next = preserveCurrentRegistry(value); const nextIndex = (next.savedRegistries?.length ?? 1) - 1; change(next); setEditingSource(nextIndex); setActiveEditor(nextIndex); }
                  else { setEditingSource(editing ? null : index); if (selected) setActiveEditor(index); }
                }}>{editing ? t('skillhub.ui.collapse') : t('skillhub.ui.edit')}</Button>
                {editing && <Button size="sm" variant="ghost" aria-label={t('skillhub.ui.removeSourceIndex', { index: rowIndex + 1 })} onClick={() => {
                  change(index === null ? { ...value, registryUrl: '' } : editSavedRegistry(value, index));
                  setEditingSource(previous => index === null || previous === null ? previous : previous === index ? null : previous > index ? previous - 1 : previous);
                  setActiveEditor(previous => index === null || previous === null ? previous : previous === index ? null : previous > index ? previous - 1 : previous);
                }}>{t('skillhub.ui.remove')}</Button>}
              </div></div>
              {editing && <div className="astron-sh-source-editor" role="group" aria-label={t('skillhub.ui.editSourceIndexForm', { index: rowIndex + 1 })}>
                <label>{t('skillhub.ui.name')}<Input aria-label={t('skillhub.ui.sourceIndexName', { index: rowIndex + 1 })} value={entry.name} onChange={event => editSource(index, { name: event.target.value, url: entry.url })} /></label>
                <label>{t('skillhub.ui.registryAddress')}<Input aria-label={t('skillhub.ui.sourceIndexAddress', { index: rowIndex + 1 })} type="url" value={entry.url} placeholder="https://your-skillhub.example" onChange={event => editSource(index, { name: entry.name, url: event.target.value })} /></label>
              </div>}
            </div>;
          })}
          <label className="astron-sh-source-disconnect" htmlFor={`${id}-disconnected`}><input id={`${id}-disconnected`} type="radio" name={`${id}-source`} checked={!registryUrl}
            onChange={() => { setActiveEditor(null); change({ ...preserveCurrentRegistry(value), registryUrl: '' }); }} /><span>{t('skillhub.ui.disconnectSource')}</span>
            {!registryUrl && <span className="astron-sh-config-state">{state.value?.registryUrl.trim() ? t('skillhub.ui.pendingSave') : t('skillhub.ui.currentlyUsed')}</span>}
          </label>
        </div>
        <div className="astron-sh-source-footer"><p className="astron-sh-config-help">{t('skillhub.ui.switchingSourceKeepsInstalls')}</p>
          {registryUrl && <Button size="sm" variant="outline" disabled={visibleConnection?.pending} onClick={() => void test()}><Icon name="refresh" />{visibleConnection?.pending ? t('skillhub.ui.testing') : t('skillhub.ui.testConnection')}</Button>}
        </div>
        {visibleConnection && <p className="astron-sh-config-connection-result" role="status" aria-live="polite" data-passed={visibleConnection.passed}>{visibleConnection.message}</p>}
        </CardContent></Card></TabsContent>
      <TabsContent value="display" className="astron-sh-config-panel"><Card className="astron-sh-config-content-card"><CardHeader><div className="astron-sh-config-section-heading"><div><h3>{t('skillhub.ui.detailPageContent')}</h3><p>{t('skillhub.ui.detailPageDescription')}</p></div></div></CardHeader>
        <CardContent><div className="astron-sh-config-modules">{modules.map(([key, label, description]) => <div key={key} className="astron-sh-config-module">
          <div><strong>{label}</strong><p>{description}</p></div><SelectField label={label} value={value.detailTabs[key]} disabled={!state.writable || pending} onValueChange={mode => change({
            ...value, detailTabs: { ...value.detailTabs, [key]: mode as TabMode },
          })} options={[{ value: 'auto', label: t('skillhub.ui.autoDetect') }, { value: 'show', label: t('skillhub.ui.show') }, { value: 'hide', label: t('skillhub.ui.hide') }]} />
        </div>)}</div></CardContent></Card>
      </TabsContent>
      <div className="astron-sh-config-actions"><Button size="sm" type="submit" variant="default" disabled={!draft}><Icon name="check" />{pending ? t('skillhub.ui.saving') : t('skillhub.ui.saveConfig')}</Button>
        <Button size="sm" variant="ghost" disabled={!draft} onClick={() => { request.current?.abort(); request.current = undefined; setConnection(undefined); setDraft(undefined); setEditingSource(null); setActiveEditor(null); setMessageTone('info'); setMessage(t('skillhub.ui.resetCleared')); }}>{t('skillhub.ui.resetChanges')}</Button>
        <span>{draft ? t('skillhub.ui.unsavedChanges') : t('skillhub.ui.saveAfterEdit')}</span>
      </div>
      </fieldset>
    </Tabs>
    <p className="astron-sh-config-feedback" role={messageTone === 'error' ? 'alert' : 'status'} aria-live="polite" data-tone={messageTone}>{message}</p>
  </form>;
}
