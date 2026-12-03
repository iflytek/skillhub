import { AccountWorkspace, type AccountPageName } from './account-workspace.js';
import { AppearanceToggle } from './appearance-toggle.js';
import { sameRegistry } from './registry-config.js';
import { DetailMeta, sourceHost } from './detail-presentation.js';
import { UpgradeControl } from './upgrade-control.js';
import { RemovalControl } from './removal-control.js';
import { SkillInstallDialog } from './install-dialog.js';
import { readCacheOptions } from './read-cache.js';
import { catalogLabel } from './catalog-label.js';
import { InstallationManagement } from './management-tool-view.js';
import { MarketCardActions } from './market-card-actions.js';
import { CardSkeletons, CatalogSkeleton, DetailSkeleton } from './loading-layout.js';
import { UiAvailabilityNotice, type UiAvailability } from './ui-availability.js';
import { WorkbenchStyles } from './installed-styles.js';
import { NativeControlStyles } from './native-control-styles.js';
import { catalogError } from './catalog-error.js';
import { FavoriteButton } from './favorite-button.js';
import { favoriteIdentity, favoriteSnapshot, filterFavorites, resolvedFavoriteItem } from './favorites.js';
import { useFavorites } from './use-favorites.js';
import { useT } from './use-t.js';
import { QueryClient, QueryClientProvider, useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react';
import { createPortal } from 'react-dom';
import type { TypertRemoteNamespaceMap } from '@deepseek-ai/dsh-typert-protocol';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { installedNavigationFor, type InstalledNavigation } from './installed-navigation.js';
import { InstalledSkills } from './installed-skills.js';
import type { InstalledServices } from './installed-skills.js';
import { DetailContent, type DetailContentHandle } from './detail-content.js';
import type { InstallationServices } from './install-control.js';
import { SelectField, Button, Input, Tabs, TabsContent, TabsList, TabsTrigger } from './ui.js';
import { Icon, SkillAvatar, SkillCard } from './skill-card.js';
import type { InfiniteData } from '@tanstack/react-query';
import type { CatalogPageResult, SkillList, InstalledSkillList, FavoriteSkill } from '../host/types.js';
import '../../lib/typert.remote-client.js';
import { zhT } from './strings.js';

type Item = SkillList['items'][number] & { skillId?: number; versionId?: number };
async function boundDetail(remote: Remote, revision: string, item: Item, signal: AbortSignal, t: Translate = zhT) {
  const detail = unwrap(await remote.getSkillDetail(revision, item.namespace, item.slug, item.latestVersion, signal), t);
  if ((item.skillId !== undefined && detail.skillId !== item.skillId)
    || (item.versionId !== undefined && detail.versionId !== item.versionId)) throw new Error(t('skillhub.catalog.skillIdentityChanged'));
  return detail;
}
type Remote = TypertRemoteNamespaceMap['skillhub'];
type Sort = 'newest' | 'downloads' | 'rating';
export interface CatalogNavigation {
  accountPage?: AccountPageName;
  detailSpace?: AccountPageName;
  installedNavigation?: InstalledNavigation;
  installedOrigin?: { sessionId: string; sourceRevision: string };
  tab: 'browse' | 'installed'; query: string; draft: string; sort?: Sort;
  labelSelection?: { sourceRevision: string; slug: string };
  favoriteOnly?: boolean; favoriteQuery?: string; favoriteDraft?: string; favoriteScrollTop?: number;
  selected: Item | null; sourceRevision: string | null; scrollTop: number;
}
export const createCatalogNavigation = (): CatalogNavigation => ({
  tab: 'browse', query: '', draft: '', selected: null, sourceRevision: null, scrollTop: 0,
});
function unwrap<T>(result: { ok: true; value: T } | { ok: false; error: { code: string; details?: unknown } }, t: Translate = zhT): T {
  if (result.ok) return result.value;
  throw catalogError(result.error, t);
}
export function CatalogPage({ remote, navigation, client, onReturn, onSettings, installation, installed, availability }: {
  remote: Remote; navigation: CatalogNavigation; client: QueryClient; onReturn: () => void; onSettings?: () => void; installation?: InstallationServices; installed?: InstalledServices; availability: UiAvailability;
}) {
  return <QueryClientProvider client={client}><Catalog remote={remote} navigation={navigation} onReturn={onReturn} onSettings={onSettings} installation={installation} installed={installed} availability={availability} /></QueryClientProvider>;
}
function Catalog({ remote, navigation, onReturn, onSettings, installation, installed, availability }: {
  remote: Remote; navigation: CatalogNavigation; onReturn: () => void; onSettings?: () => void; installation?: InstallationServices; installed?: InstalledServices; availability: UiAvailability;
}) {
  const t = useT();
  const queryClient = useQueryClient();
  const entries = useSyncExternalStore(availability.subscribe, availability.getSnapshot);
  const [accountPage, setAccountPage] = useState<AccountPageName>(navigation.accountPage ?? null);
  const [accountToolbar, setAccountToolbar] = useState<HTMLSpanElement | null>(null);
  const [uploadSlot, setUploadSlot] = useState<HTMLSpanElement | null>(null);
  // Keep account routes in the mounted view. Browser history carries only an opaque entry ID.
  const accountHistory = useRef(new Map<string, { page: AccountPageName; scrollTop: number }>());
  function navigateAccount(page: AccountPageName) {
    const current = navigation.accountPage ?? null;
    if ((!page && !current) || (page && current && current.space === page.space)) return;
    const entries = accountHistory.current;
    const previous = entries.get(history.state?.skillhubAccountEntry);
    if (previous) previous.scrollTop = scroller.current?.scrollTop ?? 0;
    else {
      const id = crypto.randomUUID();
      entries.set(id, { page: current, scrollTop: scroller.current?.scrollTop ?? 0 });
      history.replaceState({ ...history.state, skillhubAccountEntry: id }, '');
    }
    const id = crypto.randomUUID();
    entries.set(id, { page, scrollTop: 0 });
    history.pushState({ ...history.state, skillhubAccountEntry: id }, '');
    navigation.accountPage = page;
    setAccountPage(page);
    scroller.current?.scrollTo({ top: 0 });
  }
  const [sourceOpen, setSourceOpen] = useState(false);
  const [upgradeCandidate, setUpgradeCandidate] = useState<{ item: InstalledSkillList['items'][number]; revision: string; source: string } | null>(null);
  const [removalCandidate, setRemovalCandidate] = useState<{ item: InstalledSkillList['items'][number]; revision: string; source: string } | null>(null);
  const [installCandidate, setInstallCandidate] = useState<{ item: Item; revision: string } | null>(null);
  const [tab, setTab] = useState(navigation.tab);
  const [installedView, setInstalledView] = useState(0);
  const [installedOrigin, setInstalledOrigin] = useState(navigation.installedOrigin);
  const [draft, setDraft] = useState(navigation.draft);
  const [query, setQuery] = useState(navigation.query);
  const [favoriteOnly, setFavoriteOnly] = useState(navigation.favoriteOnly ?? false);
  const [favoriteQuery, setFavoriteQuery] = useState(navigation.favoriteQuery ?? '');
  const [favoriteDraft, setFavoriteDraft] = useState(navigation.favoriteDraft ?? '');
  const [favoriteOpening, setFavoriteOpening] = useState<{ revision: string; key: string } | null>(null);
  const [favoriteOpenError, setFavoriteOpenError] = useState<{ revision: string; item: FavoriteSkill; intent: 'detail' | 'install'; message: string } | null>(null);
  const [favoriteUndo, setFavoriteUndo] = useState<{ revision: string; item: FavoriteSkill } | null>(null);
  const favoriteFeedbackGeneration = useRef(0);
  const undoPending = useRef(false);
  const [sort, setSort] = useState<Sort>(navigation.sort ?? 'newest');
  const [labelSelection, setLabelSelection] = useState(navigation.labelSelection);
  const [selected, setSelected] = useState(navigation.selected);
  const scroller = useRef<HTMLElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const detailContent = useRef<DetailContentHandle>(null);
  const managementTarget = useRef<HTMLElement>(null);
  const lastCard = useRef<HTMLButtonElement | null>(null);
  const lastSelected = useRef(selected);
  const favoriteFilter = useRef<HTMLButtonElement>(null);
  const previousFavoriteOnly = useRef(favoriteOnly);
  const favoriteRequest = useRef<AbortController | null>(null);
  // This is local Host state, including sign-out cleanup while the browser is offline.
  const context = useQuery({ queryKey: ['skillhub-context'], queryFn: async () => unwrap(await remote.getContext(), t), retry: false, networkMode: 'always', refetchOnReconnect: true });
  const compatibility = useQuery({ queryKey: ['skillhub-compatibility'], queryFn: async () => unwrap(await remote.getCompatibility(), t), retry: false });
  const revision = context.data?.sourceRevision;
  const latestRevision = useRef(revision); latestRevision.current = revision;
  useLayoutEffect(() => {
    favoriteFeedbackGeneration.current++;
    setFavoriteUndo(null);
    return () => { favoriteFeedbackGeneration.current++; };
  }, [revision, selected, tab]);
  const favorites = useFavorites(remote, revision, !!context.data?.configured && tab === 'browse');
  const favoriteItems = useRef(favorites.items); favoriteItems.current = favorites.items;
  useLayoutEffect(() => () => { favoriteRequest.current?.abort(); favoriteRequest.current = null; }, [revision]);
  useLayoutEffect(() => {
    function restore(event: PopStateEvent) {
      const entry = accountHistory.current.get(event.state?.skillhubAccountEntry);
      if (!entry) return;
      navigation.accountPage = entry.page;
      navigation.selected = null;
      setSelected(null);
      setAccountPage(entry.page);
      requestAnimationFrame(() => scroller.current?.scrollTo({ top: entry.scrollTop }));
    }
    window.addEventListener('popstate', restore);
    return () => window.removeEventListener('popstate', restore);
  }, [navigation]);
  const previousRevision = useRef(revision);
  useLayoutEffect(() => {
    if (previousRevision.current && revision && previousRevision.current !== revision) {
      navigation.detailSpace = undefined;
      accountHistory.current.clear();
      navigation.accountPage = null;
      setAccountPage(null);
      setInstallCandidate(null); setUpgradeCandidate(null); setRemovalCandidate(null);
      navigation.selected = null; setSelected(null);
      navigation.installedOrigin = undefined; setInstalledOrigin(undefined);
      setFavoriteOpening(null); setFavoriteOpenError(null);
    }
    previousRevision.current = revision;
  }, [revision, navigation]);
  // Share the installed tab's cache and settled-operation invalidation, without blocking market reads.
  const inventory = useQuery({ queryKey: ['skillhub-installed', installed?.sessionId, revision],
    enabled: !!installed && !!revision && !!context.data?.configured && tab === 'browse', retry: false,
    queryFn: async ({ signal }) => unwrap(await installed!.list(revision!, signal), t) });
  const label = labelSelection && labelSelection.sourceRevision === revision ? labelSelection.slug : '';
  const labels = useQuery({ ...readCacheOptions, queryKey: ['skillhub-labels', revision], enabled: !!context.data?.configured && !favoriteOnly && tab === 'browse', retry: false,
    queryFn: async ({ signal }) => unwrap(await remote.listLabels(revision!, signal), t) });
  useLayoutEffect(() => {
    if (revision && labelSelection && labelSelection.sourceRevision !== revision) {
      navigation.labelSelection = undefined; setLabelSelection(undefined);
      navigation.scrollTop = 0; if (scroller.current) scroller.current.scrollTop = 0;
    }
  }, [revision, labelSelection, navigation]);
  const installedNavigation = installed && revision ? installedNavigationFor(navigation, installed.sessionId, revision) : undefined;
  const sourceMatches = !selected || revision === navigation.sourceRevision;
  const listing = useInfiniteQuery({
    ...readCacheOptions,
    queryKey: ['skillhub-catalog', revision, query, sort, label], enabled: !!context.data?.configured && tab === 'browse' && !favoriteOnly,
    initialPageParam: 0, retry: false,
    queryFn: async ({ signal, pageParam }) => unwrap(await (label ? remote.listCatalogByLabel(revision!, query, pageParam, sort, label, signal)
      : remote.listCatalog(revision!, query, pageParam, sort, signal)), t),
    getNextPageParam: last => last.mode === 'paged' && last.hasMore ? last.page + 1 : undefined,
  });
  const pages = listing.data?.pages;
  const items = Array.from(new Map((pages?.flatMap(page => page.items) ?? []).map(item => [`${item.namespace}/${item.slug}`, item])).values());
  const limited = pages?.[0]?.mode === 'limited';
  const visibleFavorites = filterFavorites(favorites.items, favoriteQuery);
  const detail = useQuery({
    ...readCacheOptions,
    queryKey: ['skillhub-detail', revision, selected?.namespace, selected?.slug, selected?.latestVersion, selected?.skillId, selected?.versionId],
    enabled: !!selected && !!context.data?.configured && sourceMatches,
    queryFn: async ({ signal }) => boundDetail(remote, revision!, selected!, signal, t), retry: false,
  });
  const browseReady = favoriteOnly ? favorites.ready && !favorites.loading : !!pages;
  // Radix Presence mounts the tab body in a later commit than the route change.
  // Restore after that body exists, not against a short, empty scroll container.
  const restoreBrowse = useCallback((node: HTMLDivElement | null) => {
    if (!node || tab !== 'browse' || selected || !browseReady) return;
    const filterChanged = previousFavoriteOnly.current !== favoriteOnly;
    previousFavoriteOnly.current = favoriteOnly;
    if (scroller.current) scroller.current.scrollTop = favoriteOnly ? navigation.favoriteScrollTop ?? 0 : navigation.scrollTop;
    if (!filterChanged) {
      if (lastCard.current?.isConnected) lastCard.current.focus({ preventScroll: true });
      else if (favoriteOnly) favoriteFilter.current?.focus({ preventScroll: true });
    }
  }, [tab, selected, favoriteOnly, navigation, browseReady]);
  useLayoutEffect(() => {
    if (tab === 'browse' && selected) {
      if (scroller.current) scroller.current.scrollTop = 0;
      heading.current?.focus();
    }
  }, [selected, tab]);
  function back() {
    navigation.selected = null;
    setSelected(null);
    if (navigation.detailSpace) navigateAccount(navigation.detailSpace);
    navigation.detailSpace = undefined;
  }
  function rememberScroll() {
    const top = scroller.current?.scrollTop ?? 0;
    if (favoriteOnly) navigation.favoriteScrollTop = top;
    else navigation.scrollTop = top;
  }
  function cancelFavoriteOpen() {
    favoriteRequest.current?.abort(); favoriteRequest.current = null;
    setFavoriteOpening(null); setFavoriteOpenError(null);
  }
  function openSkill(item: Item, button?: HTMLButtonElement) {
    cancelFavoriteOpen();
    lastSelected.current = item;
    if (button) lastCard.current = button;
    rememberScroll();
    navigation.selected = item; navigation.sourceRevision = revision!;
    setSelected(item);
  }
  async function openFavorite(item: FavoriteSkill, intent: 'detail' | 'install', button?: HTMLButtonElement) {
    if (!revision) return;
    const captured = revision; cancelFavoriteOpen();
    const controller = new AbortController(); favoriteRequest.current = controller;
    setFavoriteOpening({ revision: captured, key: favoriteIdentity(item) });
    try {
      const resolved = unwrap(await remote.resolveFavoriteVersion(captured, item.namespace, item.slug, controller.signal), t);
      if (controller.signal.aborted || favoriteRequest.current !== controller || latestRevision.current !== captured) return;
      if (!favoriteItems.current.some(saved => favoriteIdentity(saved) === favoriteIdentity(item))) return;
      const current = resolvedFavoriteItem(item, resolved, t);
      if (intent === 'install') setInstallCandidate({ item: current, revision: captured });
      else openSkill(current, button);
    } catch (failure) {
      if (!controller.signal.aborted && favoriteRequest.current === controller && latestRevision.current === captured) {
        setFavoriteOpenError({ revision: captured, item, intent, message: failure instanceof Error ? failure.message : t('skillhub.catalog.skillUnreadable') });
      }
    } finally {
      if (favoriteRequest.current === controller) { favoriteRequest.current = null; setFavoriteOpening(null); }
    }
  }
  function favoriteAction(item: FavoriteSkill, showLabel = false) {
    const pressed = favorites.items.some(saved => favoriteIdentity(saved) === favoriteIdentity(item));
    return <FavoriteButton item={item} showLabel={showLabel} pressed={pressed} disabled={!favorites.ready} busy={favorites.loading || favorites.saving}
      onToggle={() => {
        if (!revision) return;
        const captured = revision, generation = favoriteFeedbackGeneration.current;
        const focused = document.activeElement;
        const removedCard = !selected && favoriteOnly && pressed;
        if (pressed && favoriteOpening?.key === favoriteIdentity(item)) cancelFavoriteOpen();
        void favorites.save(item, !pressed).then(saved => {
          if (latestRevision.current !== captured || favoriteFeedbackGeneration.current !== generation) return;
          // Reconciliation can remove the card even when the write response was lost.
          if (removedCard) returnFavoriteNoticeFocus(focused, generation);
          if (!saved) return;
          if (pressed) {
            setFavoriteUndo({ revision: captured, item: favoriteSnapshot(item) });
            setFavoriteOpenError(current => current && favoriteIdentity(current.item) === favoriteIdentity(item) ? null : current);
          } else setFavoriteUndo(current => current && favoriteIdentity(current.item) === favoriteIdentity(item) ? null : current);
        });
      }} />;
  }
  async function undoFavorite() {
    if (!favoriteUndo || favoriteUndo.revision !== revision || !favorites.ready || favorites.saving || undoPending.current) return;
    const removed = favoriteUndo, generation = favoriteFeedbackGeneration.current, focused = document.activeElement;
    undoPending.current = true;
    try {
      if (await favorites.save(removed.item, true) && latestRevision.current === removed.revision && favoriteFeedbackGeneration.current === generation) {
        setFavoriteUndo(current => current === removed ? null : current);
        returnFavoriteNoticeFocus(focused, generation);
      }
    } finally { undoPending.current = false; }
  }
  function returnFavoriteNoticeFocus(focused: Element | null, generation: number) {
    if (!(focused instanceof HTMLElement)) return;
    requestAnimationFrame(() => {
      if (favoriteFeedbackGeneration.current === generation && !focused.isConnected && document.activeElement === document.body) {
        (favoriteFilter.current ?? heading.current)?.focus({ preventScroll: true });
      }
    });
  }
  function leaveCatalog() {
    favoriteFeedbackGeneration.current++;
    setFavoriteUndo(null); cancelFavoriteOpen();
    if (!selected && tab === 'browse') rememberScroll();
    onReturn();
  }
  function manageSkill(item: NonNullable<typeof inventory.data>['items'][number], intent: 'remove' | 'upgrade') {
    if (intent === 'remove') { if (revision && context.data) setRemovalCandidate({ item, revision, source: item.registry ?? context.data.registryUrl }); return; }
    if (revision && context.data) setUpgradeCandidate({ item, revision, source: item.registry ?? context.data.registryUrl });
  }
  function openInstalledChanges(item: InstalledSkillList['items'][number], upgrade: boolean, version?: string, requestedRevision = revision) {
    if (!installed || !installedNavigation || !revision || requestedRevision !== revision || requestedRevision !== latestRevision.current) return;
    installed.management?.assertCurrent();
    Object.assign(installedNavigation, { selected: item, intent: upgrade ? 'upgrade' : 'local-changes', changeVersion: version });
    const origin = { sessionId: installed.sessionId, sourceRevision: revision };
    navigation.installedOrigin = origin; setInstalledOrigin(origin);
    navigation.selected = null; setSelected(null);
    navigation.tab = 'installed'; setTab('installed');
    setInstalledView(value => value + 1);
  }
  function error(message: string, retry: () => void) {
    return <div role="alert" className="astron-sh-error"><p>{message}</p><Button onClick={retry}>{t('skillhub.catalog.retry')}</Button></div>;
  }
  function changeTab(value: string) {
    cancelFavoriteOpen();
    if (!selected && tab === 'browse') rememberScroll();
    navigation.installedOrigin = undefined; setInstalledOrigin(undefined);
    navigation.selected = null; setSelected(null);
    navigation.tab = value as typeof tab; setTab(value as typeof tab);
  }
  function resetListing(next: string, nextSort: Sort, nextLabel = label) {
    queryClient.setQueryData<InfiniteData<CatalogPageResult>>(['skillhub-catalog', revision, next, nextSort, nextLabel], data =>
      data ? { pages: data.pages.slice(0, 1), pageParams: data.pageParams.slice(0, 1) } : undefined);
    navigation.scrollTop = 0; if (scroller.current) scroller.current.scrollTop = 0;
  }
  function changeLabel(slug: string) {
    if (!revision || slug === label) return;
    resetListing(query, sort, slug);
    const next = { sourceRevision: revision, slug };
    navigation.labelSelection = next; setLabelSelection(next);
  }
  function search(next: string) {
    resetListing(next, sort);
    navigation.query = next; navigation.scrollTop = 0; setQuery(next);
    if (next === query) void listing.refetch();
  }
  function searchFavorites(next: string) {
    cancelFavoriteOpen();
    navigation.favoriteQuery = next; navigation.favoriteScrollTop = 0; setFavoriteQuery(next);
    if (scroller.current) scroller.current.scrollTop = 0;
  }
  function toggleFavorites() {
    cancelFavoriteOpen(); rememberScroll();
    navigation.favoriteOnly = !favoriteOnly; setFavoriteOnly(!favoriteOnly);
  }
  return <section ref={scroller} className="skillhub-controls astron-sh-catalog" aria-label={t('skillhub.catalog.plazaAria')}>
    <NativeControlStyles /><WorkbenchStyles /><UiAvailabilityNotice availability={availability} />
    {favoriteUndo && favoriteUndo.revision === revision && tab === 'browse' && createPortal(<aside className="skillhub-controls astron-sh-management-notice" aria-label={t('skillhub.catalog.favoriteNotice', { name: favoriteUndo.item.displayName || favoriteUndo.item.slug })}>
      <div role="status"><strong>{t('skillhub.catalog.favoriteRemoved')}</strong> <Button size="sm" variant="ghost" disabled={!favorites.ready} aria-disabled={favorites.saving || undefined} aria-busy={favorites.saving || undefined} onClick={() => { void undoFavorite(); }}>{t('skillhub.catalog.undo')}</Button>
        <p className="astron-sh-favorite-undo-name" title={`@${favoriteUndo.item.namespace}/${favoriteUndo.item.slug}`}>{favoriteUndo.item.displayName || favoriteUndo.item.slug}</p></div>
      <Button size="icon" variant="ghost" aria-label={t('skillhub.catalog.closeFavoriteNotice')} onClick={() => { const focused = document.activeElement; setFavoriteUndo(null); returnFavoriteNoticeFocus(focused, favoriteFeedbackGeneration.current); }}>×</Button>
    </aside>, scroller.current?.closest('dialog') ?? document.body)}
    {upgradeCandidate && installed && <UpgradeControl key={`${installed.sessionId}:${upgradeCandidate.revision}:${upgradeCandidate.item.itemKey}`} presentation="dialog" eligible
      services={installed} sourceRevision={upgradeCandidate.revision} source={upgradeCandidate.source} item={upgradeCandidate.item} onClosed={() => setUpgradeCandidate(null)} />}
    {removalCandidate && installed && <RemovalControl key={`${installed.sessionId}:${removalCandidate.revision}:${removalCandidate.item.itemKey}`} presentation="dialog"
      services={installed} sourceRevision={removalCandidate.revision} source={removalCandidate.source} item={removalCandidate.item}
      eligible={['present', 'missing'].includes(removalCandidate.item.state)} onClosed={() => setRemovalCandidate(null)} />}
    {installCandidate && installation && <SkillInstallDialog client={queryClient} identity={JSON.stringify([installCandidate.revision, installCandidate.item.namespace, installCandidate.item.slug, installCandidate.item.latestVersion])}
      services={installation} initiatedFrom="plaza" close={() => setInstallCandidate(null)} onManage={item => { setInstallCandidate(null); manageSkill(item, 'remove'); }} load={async signal => {
        const source = unwrap(await remote.getContext(), t);
        if (source.sourceRevision !== installCandidate.revision) throw new Error(t('skillhub.catalog.sourceChangedReselect'));
        const detail = await boundDetail(remote, installCandidate.revision, installCandidate.item, signal, t);
        return { detail, sourceRevision: source.sourceRevision };
      }} />}

    <Tabs value={tab} onValueChange={value => { navigateAccount(null); changeTab(value); }}>
    <header className="astron-sh-catalog-header"><div className="astron-sh-location"><Icon name="library" /><strong>SkillHub</strong><span>{t('skillhub.catalog.workbench')}</span></div>
      <TabsList className="astron-sh-directory-tabs" aria-label={t('skillhub.catalog.directory')}><TabsTrigger value="browse" onClick={() => { navigation.detailSpace = undefined; navigateAccount(null); if (selected) back(); }}>{t('skillhub.catalog.discoverSkills')}</TabsTrigger><TabsTrigger value="installed" onClick={() => {
        navigation.detailSpace = undefined; navigateAccount(null);
        navigation.installedOrigin = undefined; setInstalledOrigin(undefined);
        if (installedNavigation?.selected) {
          installedNavigation.selected = null; installedNavigation.intent = 'detail'; installedNavigation.changeVersion = undefined;
          setInstalledView(value => value + 1);
        }
      }}>{t('skillhub.catalog.installedSkills')}</TabsTrigger></TabsList>
      <div className="astron-sh-toolbar-actions"><AppearanceToggle /><span ref={setAccountToolbar} />{onSettings && <Button variant="ghost" size="sm" aria-label={t('skillhub.catalog.settings')} title={t('skillhub.catalog.settings')} onClick={() => { favoriteFeedbackGeneration.current++; setFavoriteUndo(null); cancelFavoriteOpen(); if (!selected && tab === 'browse') rememberScroll(); onSettings(); }}><Icon name="settings" />{t('skillhub.catalog.settingsShort')}</Button>}<Button variant="ghost" className="astron-sh-icon-button" aria-label={t('skillhub.catalog.viewCurrentSource')} title={context.data?.registryUrl || t('skillhub.catalog.sourceNotConfigured')} onClick={() => setSourceOpen(value => !value)}><Icon name="info" /></Button>
      {(installation || installed) && <Button variant="ghost" className="astron-sh-icon-button" aria-label={t('skillhub.catalog.backToSession')} title={t('skillhub.catalog.closeAndReturn')} onClick={leaveCatalog}><Icon name="close" /></Button>}</div>
    </header>
    {revision && context.data?.configured && <AccountWorkspace key={revision} remote={remote} source={context.data.registryUrl} revision={revision}
      toolbar={accountToolbar} primary={uploadSlot} screen={accountPage} navigate={navigateAccount} settings={onSettings} clearFailed={context.data.accountClearFailed}
      open={(namespace, slug, version, skillId, versionId) => { navigation.detailSpace = accountPage; navigateAccount(null); changeTab('browse'); openSkill({ namespace, slug, skillId, versionId, latestVersion: version, summary: '' }); }} />}
    <div className="astron-sh-workbench-frame" hidden={!!accountPage}>
    {sourceOpen && <p className="astron-sh-source-info" role="status">{t('skillhub.catalog.currentSourcePrefix')}{context.data?.registryUrl || t('skillhub.catalog.sourceNotConfigured')}</p>}
    {(compatibility.isError || compatibility.data?.dependencyBaseline === 'unverified') && <div role="alert" className="astron-sh-error">
      <p>{compatibility.isError ? t('skillhub.catalog.compatCheckUnavailable') : t('skillhub.catalog.compatBaselineUnverified', { version: compatibility.data?.candidateDshVersion })}</p>
      <Button onClick={() => { void compatibility.refetch(); }}>{t('skillhub.catalog.reverifyVersion')}</Button></div>}
    {context.isPending ? <CatalogSkeleton tab={tab} draft={draft} /> : context.isError ? error(context.error.message, () => { void context.refetch(); })
      : selected && context.data.configured ? <div className="astron-sh-detail-surface">
          <Button className="astron-sh-detail-back" variant="ghost" onClick={back}><Icon name="arrow-left" />{t('skillhub.catalog.backToPlaza')}</Button>
          <div className="astron-sh-detail-heading"><SkillAvatar name={sourceMatches ? detail.data?.title || selected.displayName : selected.displayName} slug={selected.slug} namespace={selected.namespace} />
            <div className="astron-sh-detail-identity"><h2 ref={heading} tabIndex={-1}>{sourceMatches ? detail.data?.title || selected.displayName || selected.slug : selected.displayName || selected.slug}</h2>
              <p>@{selected.namespace}/{selected.slug} · {selected.latestVersion}</p></div>
            <div className="astron-sh-detail-actions">{sourceMatches && detail.data && !detail.isError && <Button size="sm" variant="ghost" className="astron-sh-manage-installations" onClick={() => detailContent.current?.showManagement()}><Icon name="folder-open" />{t('skillhub.catalog.manageInstallations')}</Button>}{sourceMatches && favoriteAction({ ...selected, displayName: detail.data?.title || selected.displayName, summary: detail.data?.summary ?? selected.summary }, true)}{sourceMatches && installation && <MarketCardActions label={t('skillhub.catalog.useSkill')} records={inventory.data?.items.filter(item => sameRegistry(item.registry, context.data.registryUrl) && item.namespace === selected.namespace && item.slug === selected.slug) ?? []}
              sourceRevision={revision!} services={installed} verified={!!inventory.data && !inventory.isError && inventory.data.complete && !inventory.data.unavailable.length}
              onInstall={() => setInstallCandidate({ item: selected, revision: revision! })} />}</div></div>
          {favorites.error && <div role="alert" className="astron-sh-favorite-feedback"><p>{favorites.error}</p><Button size="sm" variant="ghost" disabled={favorites.fetching || favorites.saving} onClick={favorites.retry}>{t('skillhub.catalog.reloadFavorites')}</Button></div>}
          <p className="astron-sh-detail-summary">{sourceMatches ? detail.data?.summary ?? selected.summary : selected.summary}</p>
          {!sourceMatches ? error(t('skillhub.catalog.sourceChangedBackToPlaza'), back)
            : detail.isPending ? <DetailSkeleton />
              : detail.isError ? error(detail.error.message, () => { void detail.refetch(); })
                 : <><DetailMeta detail={detail.data} websiteEnabled={sourceMatches && !detail.isError} />
                  <div className="astron-sh-detail-layout"><article className="astron-sh-detail-main astron-sh-documentation" aria-label={t('skillhub.catalog.skillDocumentation')}>
                  <DetailContent ref={detailContent} managementTarget={managementTarget} detail={detail.data} modes={context.data.detailTabs} remote={remote} retry={() => { void detail.refetch(); }}
                    cacheIdentity={JSON.stringify([installation?.sessionId ?? installed?.sessionId, revision, selected.namespace, selected.slug, selected.latestVersion])}
                    onContextStale={() => { void detail.refetch(); }}
                    onSelectVersion={version => { const next = { ...selected, skillId: detail.data?.skillId, versionId: undefined, latestVersion: version }; navigation.selected = next; setSelected(next); }} />
                </article><aside ref={managementTarget} tabIndex={-1} aria-label={t('skillhub.catalog.installationManagement')} className="astron-sh-detail-aside">
                  {installed?.management ? <InstallationManagement identity={{ ...selected, registry: context.data.registryUrl }} revision={revision!} services={{ ...installed.management, openChanges: openInstalledChanges }} useSkill={installed.skillUse}
                    onInstall={inventory.data?.items.some(item => sameRegistry(item.registry, context.data.registryUrl) && item.namespace === selected.namespace && item.slug === selected.slug) ? () => setInstallCandidate({ item: selected, revision: revision! }) : undefined} />
                    : <div className="astron-sh-empty"><p>{t('skillhub.catalog.openSessionFirst')}</p><Button onClick={onReturn}>{t('skillhub.catalog.goToSession')}</Button></div>}

                </aside></div></>}
        </div> : <>
          <TabsContent value="installed">{installedOrigin && (installedOrigin.sessionId !== installed?.sessionId || installedOrigin.sourceRevision !== revision)
            ? <p role="alert">{t('skillhub.catalog.sessionOrSourceChanged')}</p>
            : installed ? <InstalledSkills key={`${installed.sessionId}:${revision}:${installedView}`} services={installed} onInstall={item => setInstallCandidate({ item: { namespace: item.namespace, slug: item.slug, latestVersion: item.version, summary: '' }, revision: revision! })} onRemove={item => manageSkill(item, 'remove')} onUpgrade={item => manageSkill(item, 'upgrade')} navigation={installedNavigation!} source={context.data.registryUrl} sourceRevision={revision!} remote={remote} modes={context.data.detailTabs} scrollContainer={scroller} />
              : <div className="astron-sh-empty"><p>{t('skillhub.catalog.openSessionForRecords')}</p><Button onClick={onReturn}>{t('skillhub.catalog.goToSession')}</Button></div>
            }</TabsContent><TabsContent value="browse"><div ref={restoreBrowse} className="astron-sh-browse-view">
              <div className="astron-sh-workbench-heading"><div><h1>{t('skillhub.catalog.discoverSkills')}</h1><p>{t('skillhub.catalog.browseTagline')}</p></div><span className="astron-sh-upload-slot" ref={setUploadSlot} />{context.data.configured && <span className="astron-sh-catalog-source-label" title={context.data.registryUrl}><Icon name="library" />{sourceHost(context.data.registryUrl, t)}</span>}</div>
              {!context.data.configured ? <div className="astron-sh-empty"><h2>{t('skillhub.catalog.connectSkillHub')}</h2><p>{entries.configuration ? t('skillhub.catalog.configureSource') : t('skillhub.catalog.configurationUnavailable')}</p><Button onClick={() => { void context.refetch(); }}>{t('skillhub.catalog.refreshConnection')}</Button></div> : <>
              <form className="astron-sh-search-form" onSubmit={event => { event.preventDefault(); if (favoriteOnly) searchFavorites(favoriteDraft.trim()); else search(draft.trim()); }}>
                <div className="astron-sh-search-field"><Button type="submit" variant="ghost" size="icon" className="astron-sh-search-submit" aria-label={t('skillhub.catalog.search')}><Icon name="search" /></Button><Input aria-label={favoriteOnly ? t('skillhub.catalog.searchLocalFavorites') : t('skillhub.catalog.searchSkills')} placeholder={favoriteOnly ? t('skillhub.catalog.searchFavoritesPlaceholder') : t('skillhub.catalog.searchPlaceholder')} value={favoriteOnly ? favoriteDraft : draft} onChange={event => {
                  if (favoriteOnly) { navigation.favoriteDraft = event.target.value; setFavoriteDraft(event.target.value); }
                  else { navigation.draft = event.target.value; setDraft(event.target.value); }
                }} /></div>
                {(favoriteOnly ? favoriteDraft || favoriteQuery : draft || query) && <Button variant="ghost" onClick={() => {
                  if (favoriteOnly) { navigation.favoriteDraft = ''; setFavoriteDraft(''); searchFavorites(''); }
                  else { navigation.draft = ''; setDraft(''); search(''); }
                }}>{t('skillhub.catalog.clear')}</Button>}
                {!favoriteOnly && !limited && <label><SelectField label={t('skillhub.catalog.sortBy')} value={sort} onValueChange={next => { const value = next as Sort; resetListing(query, value); navigation.sort = value; setSort(value); }} options={[{ value: 'newest', label: t('skillhub.catalog.sortNewest') }, { value: 'downloads', label: t('skillhub.catalog.sortDownloads') }, { value: 'rating', label: t('skillhub.catalog.sortRating') }]} /></label>}
              </form>
              <div className="astron-sh-catalog-filter-row">{!favoriteOnly && (label || !!labels.data?.items.length) && <div className="astron-sh-label-filter" role="group" aria-label={t('skillhub.catalog.skillLabels')}>
                <Button size="sm" variant="ghost" aria-pressed={!label} onClick={() => changeLabel('')}>{t('skillhub.catalog.all')}</Button>
                {labels.data?.items.map(item => <Button key={item.slug} size="sm" variant="ghost" aria-pressed={label === item.slug} onClick={() => changeLabel(item.slug)}>{catalogLabel(item, t)}</Button>)}
                {label && !labels.data?.items.some(item => item.slug === label) && <Button size="sm" variant="ghost" aria-pressed="true" onClick={() => changeLabel('')}>{t('skillhub.catalog.clearLabel', { label })}</Button>}
              </div>}
              <Button ref={favoriteFilter} size="sm" variant={favoriteOnly ? 'outline' : 'ghost'} className="astron-sh-favorite-filter" aria-pressed={favoriteOnly} onClick={toggleFavorites}><Icon name="heart" />{t('skillhub.catalog.favoritesOnly')}</Button></div>
              {!favoriteOnly && labels.isError && <p className="astron-sh-label-note" role="status">{t('skillhub.catalog.labelsUnavailable')}<Button size="sm" variant="ghost" disabled={labels.isFetching} onClick={() => { void labels.refetch(); }}>{t('skillhub.catalog.retryLabels')}</Button>{label && <Button size="sm" variant="ghost" onClick={() => changeLabel('')}>{t('skillhub.catalog.clearLabelFilter')}</Button>}</p>}
              <div className="astron-sh-result-bar"><div className="astron-sh-result-summary">
                <p role="status">{favoriteOnly ? favorites.ready ? t('skillhub.catalog.favoritesCount', { count: visibleFavorites.length }) : favorites.loading ? t('skillhub.catalog.loadingFavorites') : t('skillhub.catalog.localFavorites') : pages ? <><strong>{t('skillhub.catalog.allSkills')}</strong><span>{t('skillhub.catalog.itemCount', { count: pages[0]!.total })}</span></> : t('skillhub.catalog.skillDirectory')}</p></div>

              </div>
              {favorites.error && <div role="alert" className="astron-sh-favorite-feedback"><p>{favorites.error}</p><Button size="sm" variant="ghost" disabled={favorites.fetching || favorites.saving} onClick={favorites.retry}>{t('skillhub.catalog.reloadFavorites')}</Button></div>}
              {favoriteOpening?.revision === revision && <p role="status" className="astron-sh-label-note">{t('skillhub.catalog.loadingSelectedSkill')}</p>}
              {favoriteOpenError && favoriteOpenError.revision === revision && <div role="alert" className="astron-sh-favorite-feedback"><p>{favoriteOpenError.message}</p><Button size="sm" variant="ghost" onClick={() => { void openFavorite(favoriteOpenError.item, favoriteOpenError.intent); }}>{t('skillhub.catalog.retry')}</Button><Button size="sm" variant="ghost" onClick={() => setFavoriteOpenError(null)}>{t('skillhub.catalog.close')}</Button></div>}
              {installed && inventory.isPending && !inventory.data && <p className="astron-sh-label-note" role="status">{t('skillhub.catalog.verifyingLocalInstall')}</p>}
              {installed && !inventory.isFetching && (inventory.isError || !inventory.data || !inventory.data.complete || inventory.data.unavailable.length > 0) && <p className="astron-sh-label-note" role="status">{t('skillhub.catalog.partialInstallUnverified')}<Button size="sm" variant="ghost" onClick={() => { void inventory.refetch(); }}>{t('skillhub.catalog.reverify')}</Button></p>}
              {!favoriteOnly && limited && <p role="status" className="astron-sh-source">{t('skillhub.catalog.limitedSearch')}</p>}
              {favoriteOnly ? favorites.loading ? <CardSkeletons /> : !favorites.ready ? null : visibleFavorites.length === 0
                ? <div className="astron-sh-empty"><p>{favorites.items.length ? t('skillhub.catalog.noMatchingFavorites') : t('skillhub.catalog.noFavoritesYet')}</p>{favorites.items.length ? <Button variant="outline" onClick={() => { navigation.favoriteDraft = ''; setFavoriteDraft(''); searchFavorites(''); }}>{t('skillhub.catalog.clearSearch')}</Button> : <Button variant="outline" onClick={toggleFavorites}>{t('skillhub.catalog.browseSkills')}</Button>}</div>
                : <div className="astron-sh-card-grid">{visibleFavorites.map(item => <SkillCard key={favoriteIdentity(item)} item={item} favoriteAction={favoriteAction(item)}

                  actions={<MarketCardActions presentation="status" records={inventory.data?.items.filter(record => sameRegistry(record.registry, context.data.registryUrl) && record.namespace === item.namespace && record.slug === item.slug) ?? []}
                    services={installed} sourceRevision={revision!} verified={!!inventory.data && !inventory.isError && inventory.data.complete && !inventory.data.unavailable.length}
                    onInstall={() => { void openFavorite(item, 'install'); }} onManage={() => { void openFavorite(item, 'detail'); }} />}
                  ref={node => { if (lastSelected.current?.namespace === item.namespace && lastSelected.current?.slug === item.slug) lastCard.current = node; }}
                  onOpen={event => { void openFavorite(item, 'detail', event.currentTarget); }} />)}</div>
              : listing.isPending ? <CardSkeletons /> : listing.isError && !pages ? error(listing.error.message, () => { void listing.refetch(); }) : <>
                {items.length === 0 ? <p className="astron-sh-empty">{listing.hasNextPage ? t('skillhub.catalog.noPublishedInBatch') : t('skillhub.catalog.noMatchingSkills')}</p>
                  : <div className="astron-sh-card-grid">{items.map(item => <SkillCard key={`${item.namespace}/${item.slug}`} item={item} version={item.latestVersion}

                    actions={<MarketCardActions presentation="status" records={inventory.data?.items.filter(record => sameRegistry(record.registry, context.data.registryUrl) && record.namespace === item.namespace && record.slug === item.slug) ?? []}
                      services={installed} sourceRevision={revision!}
                      verified={!!inventory.data && !inventory.isError && inventory.data.complete && !inventory.data.unavailable.length}
                      onInstall={() => revision && setInstallCandidate({ item, revision })} onManage={() => openSkill(item)} />}
                    ref={node => { if (lastSelected.current?.namespace === item.namespace && lastSelected.current?.slug === item.slug) lastCard.current = node; }}
                    onOpen={event => openSkill(item, event.currentTarget)} />)}</div>}
                {listing.isRefetchError && <div role="alert" className="astron-sh-error"><p>{t('skillhub.catalog.refreshFailed')}{listing.error.message}</p><Button disabled={listing.isFetching} onClick={() => { void listing.refetch(); }}>{t('skillhub.catalog.refreshAgain')}</Button></div>}
                {listing.isFetchNextPageError && <p role="alert">{t('skillhub.catalog.nextBatchUnavailable')}</p>}
                {pages && <div className="astron-sh-load-more"><span>{t('skillhub.catalog.shownItems', { shown: items.length, total: pages[0]!.total })}</span>{listing.hasNextPage && <Button variant="ghost" disabled={listing.isFetching} onClick={() => { void listing.fetchNextPage(); }}><Icon name="arrow-right" />{listing.isFetchingNextPage ? t('skillhub.catalog.loadingMore') : listing.isFetchNextPageError ? t('skillhub.catalog.reloadNextBatch') : t('skillhub.catalog.loadMore')}</Button>}</div>}
              </>}
            </>}</div></TabsContent>
        </>}
    </div></Tabs>
  </section>;
}
