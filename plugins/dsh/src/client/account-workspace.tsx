import { queryHasSource } from './read-cache.js';
import { useEffect, useId, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import * as Menu from '@radix-ui/react-dropdown-menu';
import type { AccountIdentity, OwnedSkill } from '../host/account-types.js';
import { AccountDialog, AccountError, valueOf, roleLabels, namespaceStatusLabels, namespaceTypeLabels, type AccountRemote } from './account-common.js';
import { SpacePage } from './account-space.js';
import { UploadSkill } from './account-upload.js';
import { Badge, Button, Input } from './ui.js';
import { SkillWebsiteLink } from './skill-website-link.js';
import { AppearanceToggle } from './appearance-toggle.js';
import { useT } from './use-t.js';

export type AccountPageName = null | { space?: string };
type Modal = 'login' | 'settings' | { upload: true; initial?: string; row?: OwnedSkill };
export function AccountWorkspace({ remote, revision, source, toolbar, primary, screen, navigate, settings, open, clearFailed }: {
  remote: AccountRemote; revision: string; source: string; toolbar: Element | null; primary: Element | null;
  screen: AccountPageName; navigate(page: AccountPageName): void; settings?: () => void; open(ns: string, slug: string, version: string, skillId?: number, versionId?: number): void;
  clearFailed?: boolean;
}) {
  const t = useT();
  const [modal, setModal] = useState<Modal | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Error | null>(null);
  const token = useRef<HTMLInputElement>(null);
  const accountMenu = useRef<HTMLButtonElement>(null);
  const loginForm = useId();
  const heading = useRef<HTMLHeadingElement>(null);
  const client = useQueryClient();
  useEffect(() => {
    const clear = (error: unknown) => {
      if (!(error instanceof Error) || error.name !== 'AccountExpired') return;
      setModal(null);
      client.setQueryData(['account-identity', revision], null);
      client.removeQueries({ predicate: q => q.queryKey[0] !== 'account-identity' && queryHasSource(q.queryKey, revision) });
      void client.invalidateQueries({ queryKey: ['skillhub-context'] });
    };
    const queries = client.getQueryCache().subscribe(event => {
      if (event.type === 'updated' && event.action.type === 'error' && queryHasSource(event.query.queryKey, revision)) clear(event.action.error);
    });
    const mutations = client.getMutationCache().subscribe(event => {
      if (event.type === 'updated' && event.action.type === 'error' && queryHasSource(event.mutation.options.mutationKey ?? [], revision)) clear(event.action.error);
    });
    return () => { queries(); mutations(); };
  }, [client, revision]);
  useEffect(() => { heading.current?.focus(); }, [screen]);
  const account = useQuery<AccountIdentity | null>({ queryKey: ['account-identity', revision], retry: false, networkMode: 'always',
    refetchOnWindowFocus: query => query.state.error?.name === 'AccountStorageError' ? false : 'always',
    refetchOnReconnect: query => query.state.error?.name !== 'AccountStorageError',
    queryFn: async ({ signal }) => {
      const result = await remote.accountIdentity(revision, signal);
      if (!result.ok) void client.invalidateQueries({ queryKey: ['skillhub-context'] });
      return valueOf(result);
    } });
  const identity = !account.isError && account.data;
  const spaces = useQuery({ queryKey: ['account-namespaces', revision], enabled: !!identity && (!!screen || typeof modal === 'object' && modal !== null),
    retry: false, queryFn: async ({ signal }) => valueOf(await remote.accountNamespaces(revision, signal)) });
  const selected = !spaces.isError && spaces.data?.find(ns => ns.slug === screen?.space);
  const show = (m: Modal) => { setError(null); setModal(m); };
  const configureSource = () => { setModal(null); settings?.(); };
  async function connection(login: boolean) {
    if (busy) return;
    setBusy(true); setError(null);
    try {
      if (login) {
        const raw = token.current?.value.trim() ?? '';
        if (token.current) token.current.value = '';
        valueOf(await remote.connectAccount(revision, raw, new AbortController().signal));
      } else { valueOf(await remote.disconnectAccount(revision)); }
      setModal(null);
      if (login) {
        client.removeQueries({ predicate: q => q.queryKey[0] !== 'skillhub-context' && queryHasSource(q.queryKey, revision) });
        await client.invalidateQueries({ queryKey: ['skillhub-context'] });
      }
    } catch (cause) { setError(cause instanceof Error ? cause : new Error(t('skillhub.account.connectionFailed'))); }
    finally {
      if (!login) {
        setModal(null); navigate(null);
        client.removeQueries({ predicate: q => q.queryKey[0] !== 'skillhub-context' && queryHasSource(q.queryKey, revision) });
        void client.invalidateQueries({ queryKey: ['skillhub-context'] });
      }
      setBusy(false);
    }
  }
  return <>
    {toolbar && createPortal(<>
      {identity ? <Menu.Root modal={false}><Menu.Trigger asChild><Button ref={accountMenu} aria-label={t('skillhub.account.accountMenu')}>{identity.displayName || identity.handle} ▾</Button></Menu.Trigger>
        <Menu.Portal container={toolbar}><Menu.Content className="astron-sh-account-menu" align="end" sideOffset={6}>
          <Menu.Item onSelect={() => navigate({})}>{t('skillhub.account.myNamespaces')}</Menu.Item><Menu.Item onSelect={() => show('settings')}>{t('skillhub.account.personalSettings')}</Menu.Item>
          {settings && <Menu.Item onSelect={configureSource}>{t('skillhub.account.skillSource')}</Menu.Item>}
          <Menu.Separator /><Menu.Item disabled={busy} onSelect={() => { void connection(false); }}>{t('skillhub.account.disconnect')}</Menu.Item>
      </Menu.Content></Menu.Portal></Menu.Root> : <>
        {account.isPending ? <Button disabled>{t('skillhub.account.connecting')}</Button> : <>
          {account.isError && <Button onClick={() => { void account.refetch(); }}>{t('skillhub.account.reconnect')}</Button>}
          <Button onClick={() => show('login')}>{t('skillhub.account.login')}</Button>
        </>}
      </>}
    </>, toolbar)}
    {primary && createPortal(<Button variant="default" onClick={() => show(identity ? { upload: true } : 'login')}>{t('skillhub.account.uploadSkill')}</Button>, primary)}
    {error && !modal && <AccountError error={error} />}
    {account.isError && <><AccountError error={account.error} />
      {!clearFailed && <Button disabled={busy} onClick={() => { void connection(false); }}>{t('skillhub.account.clearSavedLogin')}</Button>}</>}
    {clearFailed && <p role="alert" className="astron-sh-account-error">{t('skillhub.account.clearFailedNotice')}
      <Button disabled={busy} onClick={() => { void connection(false); }}>{t('skillhub.account.clearSavedLogin')}</Button></p>}
    {screen && <section className="astron-sh-account-page"><nav className="astron-sh-account-breadcrumbs" aria-label={t('skillhub.account.currentLocation')}><Button variant="ghost" size="sm" onClick={() => navigate(null)}>{t('skillhub.account.skillMarketplace')}</Button><span aria-hidden="true">/</span>
      {screen.space ? <><Button variant="ghost" size="sm" onClick={() => navigate({})}>{t('skillhub.account.myNamespaces')}</Button><span aria-hidden="true">/</span><span aria-current="page">{t('skillhub.account.spaceDetails')}</span></> : <span aria-current="page">{t('skillhub.account.myNamespaces')}</span>}</nav>
      {(!screen.space || !selected) && <header className="astron-sh-namespace-heading"><div><h1 ref={heading} tabIndex={-1}>{screen.space ? t('skillhub.account.namespace') : t('skillhub.account.myNamespaces')}</h1><p>{screen.space ? t('skillhub.account.viewSkillsMembers') : t('skillhub.account.viewManageSpaces')}</p></div>{!screen.space && spaces.data && !spaces.isError && <Badge variant="neutral">{t('skillhub.account.spaceCount', { count: spaces.data.length })}</Badge>}</header>}
      {!identity ? <Button onClick={() => show('login')}>{t('skillhub.account.loginToView')}</Button> : <><AccountError error={spaces.error} retry={() => { void spaces.refetch(); }} />
        {spaces.isLoading ? <p>{t('skillhub.account.loadingNamespaces')}</p> : spaces.isError ? null : screen.space ? selected
          ? <SpacePage source={source} key={selected.slug} space={selected} revision={revision} remote={remote} handle={identity.handle}
            upload={row => show({ upload: true, initial: selected.slug, row })} open={(slug, version, skillId, versionId) => open(selected.slug, slug, version, skillId, versionId)} /> : <p>{t('skillhub.account.namespaceAccessDenied')}</p>
          : spaces.data?.length ? <ul className="astron-sh-namespace-list" aria-label={t('skillhub.account.ownedNamespaces')}>{spaces.data.map(ns => <li key={ns.id} className="astron-sh-namespace-list-row"><div className="astron-sh-namespace-identity"><strong>{ns.displayName || ns.slug}</strong><p>@{ns.slug} · {namespaceTypeLabels(t)[ns.type] ?? t('skillhub.account.namespace')}</p></div>
            <div className="astron-sh-account-row-actions"><Badge variant={ns.status === 'ACTIVE' ? 'neutral' : 'warning'}>{namespaceStatusLabels(t)[ns.status] ?? t('skillhub.account.statusUnknown')}</Badge><span className="astron-sh-namespace-role">{roleLabels(t)[ns.currentUserRole]}</span><Button size="sm" onClick={() => navigate({ space: ns.slug })}>{t('skillhub.account.enterSpace')}</Button></div></li>)}</ul> : <p className="astron-sh-namespace-empty">{t('skillhub.account.noNamespaces')}</p>}</>}
    </section>}
    {(modal === 'login' || modal === 'settings') && <AccountDialog close={() => setModal(null)} returnFocus={accountMenu.current} busy={busy}
      title={modal === 'login' ? t('skillhub.account.loginSkillhub') : t('skillhub.account.personalSettings')} description={modal === 'login' ? t('skillhub.account.loginDescription') : t('skillhub.account.settingsDescription')} closeLabel={modal === 'settings' ? t('skillhub.account.done') : undefined}
      actions={modal === 'login' && <Button type="submit" form={loginForm} variant="default" disabled={busy}>{busy ? t('skillhub.account.verifying') : t('skillhub.account.login')}</Button>}>
      {modal === 'login' ? <><div className="astron-sh-account-source-row"><dl className="astron-sh-account-source"><dt>{t('skillhub.account.currentSkillSource')}</dt><dd>{source}</dd></dl>
        {settings && <Button size="sm" disabled={busy} onClick={configureSource}>{t('skillhub.account.changeSource')}</Button>}</div>
      <form id={loginForm} onSubmit={e => { e.preventDefault(); void connection(true); }}><label htmlFor={`${loginForm}-token`}>{t('skillhub.account.apiTokenLabel')}</label>
        <Input id={`${loginForm}-token`} ref={token} type="password" required autoFocus autoComplete="off" spellCheck={false} maxLength={4096} disabled={busy}
          placeholder={t('skillhub.account.apiTokenPlaceholder')} aria-invalid={!!error} aria-describedby={error ? `${loginForm}-error` : undefined} />
        <AccountError id={`${loginForm}-error`} error={error} />
      </form>
      <div className="astron-sh-account-token-help"><span>{t('skillhub.account.noTokenYet')}</span><SkillWebsiteLink webUrl={source + '/dashboard/tokens'} enabled label={t('skillhub.account.getFromSource')} /></div></> : <>
      <dl className="astron-sh-account-source"><dt>{t('skillhub.account.currentAccount')}</dt><dd>{identity ? identity.displayName || identity.handle : t('skillhub.account.notLoggedIn')}</dd><dt>{t('skillhub.account.skillSource')}</dt><dd>{source}</dd></dl>
      {settings && <div className="astron-sh-account-setting-row"><span>{t('skillhub.account.skillSource')}</span><Button onClick={configureSource}>{t('skillhub.account.manageSource')}</Button></div>}
      <div className="astron-sh-account-setting-row"><span>{t('skillhub.account.accessToken')}</span><Button onClick={() => show('login')}>{t('skillhub.account.changeToken')}</Button></div>
      <div className="astron-sh-account-setting-row"><span>{t('skillhub.account.appearance')}</span><AppearanceToggle /></div>
      <SkillWebsiteLink webUrl={source + '/settings/profile'} enabled label={t('skillhub.account.manageOnSource')} /></>}</AccountDialog>}
    {identity && modal && typeof modal === 'object' && <UploadSkill remote={remote} revision={revision} spaces={spaces.data ?? []}
      spacesLoading={spaces.isFetching && !spaces.data} spacesError={spaces.error} retrySpaces={() => { void spaces.refetch(); }}
      initial={modal.initial} row={modal.row} close={() => setModal(null)} />}
  </>;
}
