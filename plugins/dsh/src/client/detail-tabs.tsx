import { catalogError } from './catalog-error.js';
import { forwardRef, useEffect, useImperativeHandle, useRef, useState, type RefObject } from 'react';
import { Tabs, TabsList, TabsTrigger, TabsContent, Button, Dialog, DialogContent, DialogTitle, DialogDescription } from './ui.js';
import { SkillAvatar, Icon } from './skill-card.js';
import { readableDate, validRating, validCount } from './skill-presentation.js';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import type { TypertRemoteNamespaceMap } from '@deepseek-ai/dsh-typert-protocol';
import type { SkillDetail, SkillHubConfig } from '../host/types.js';
import type { ReactNode } from 'react';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { useT } from './use-t.js';
import '../../lib/typert.remote-client.js';
import { readCacheOptions } from './read-cache.js';
import { SkillFiles } from './skill-files.js';
import { zhT } from './strings.js';

type Remote = TypertRemoteNamespaceMap['skillhub'];
type Tab = 'details' | 'files' | 'versions' | 'securityAudit' | 'reviews';
function tabNames(t: Translate = zhT): Record<Tab, string> {
  return {
    details: t('skillhub.catalog.tabOverview'),
    files: t('skillhub.catalog.tabFiles'),
    versions: t('skillhub.catalog.tabVersions'),
    securityAudit: t('skillhub.catalog.tabSecurityAudit'),
    reviews: t('skillhub.catalog.tabReviews'),
  };
}
export interface DetailTabsHandle { showManagement(): void }

type DetailTabsProps = {
  localPackage?: boolean; detail: SkillDetail; modes: SkillHubConfig['detailTabs']; remote: Remote; children: ReactNode; onSelectVersion?(version: string): void; versionActionLabel?: string; cacheIdentity?: string; onContextStale?(): void; managementTarget?: RefObject<HTMLElement>;
};
export const DetailTabs = forwardRef<DetailTabsHandle, DetailTabsProps>(function DetailTabs({ detail, modes, remote, children, onSelectVersion, versionActionLabel, cacheIdentity, onContextStale, localPackage = false, managementTarget }, ref) {
  const t = useT();
  const names = tabNames(t);
  const identity = cacheIdentity ?? JSON.stringify([detail.namespace, detail.slug, detail.version]);
  const client = useQueryClient();
  const uiKey = ['skillhub-detail-ui', identity];
  const saved = client.getQueryData<{ selected: Tab; pages: { versions: number; reviews: number } }>(uiKey);
  const [pages, setPages] = useState(saved?.pages ?? { versions: 0, reviews: 0 });
  const [selected, setSelected] = useState<Tab>(saved?.selected === 'securityAudit' ? 'details' : saved?.selected ?? 'details');
  const [managementRequested, setManagementRequested] = useState(false);
  useImperativeHandle(ref, () => ({ showManagement() { setSelected('details'); setManagementRequested(true); } }), []);
  const [container, setContainer] = useState<HTMLDivElement | null>(null);
  const auditVisible = !localPackage && (modes.securityAudit === 'show' || modes.securityAudit === 'auto' && detail.tabs.securityAudit === 'available');
  const [auditOpen, setAuditOpen] = useState(saved?.selected === 'securityAudit' && auditVisible);
  useEffect(() => { client.setQueryData(['skillhub-detail-ui', identity], { selected, pages }); }, [client, identity, selected, pages]);
  const visible: Tab[] = ['details'];
  if (!localPackage) {
    visible.push('files');
    for (const tab of ['versions', 'reviews'] as const) {
      if (modes[tab] === 'show' || modes[tab] === 'auto' && detail.tabs[tab] === 'available') visible.push(tab);
    }
  }
  const active = visible.includes(selected) ? selected : 'details';
  useEffect(() => {
    if (!managementRequested || active !== 'details') return;
    const target = managementTarget?.current;
    if (target?.isConnected) { target.focus({ preventScroll: true }); target.scrollIntoView({ block: 'nearest' }); }
    setManagementRequested(false);
  }, [managementRequested, active, managementTarget]);
  return <div ref={setContainer} className="astron-sh-reading-card" data-detail-view={active}><style>{`
    .skillhub-controls .astron-sh-detail-tabbar{display:flex;align-items:center;gap:8px;padding-right:12px;min-width:0;border-bottom:1px solid var(--astron-sh-border)}
    .skillhub-controls .astron-sh-detail-tabbar>.astron-sh-tabs-list{flex:1;min-width:0;border-bottom:0}
    .skillhub-controls .astron-sh-detail-tabbar>button{flex:none}
    .skillhub-controls .astron-sh-audit-dialog-title{margin:0;font-size:18px;line-height:24px}
    .skillhub-controls .astron-sh-audit-dialog-copy{margin:16px 0;color:var(--astron-sh-muted);font-size:13px;line-height:20px}
  `}</style><Tabs value={active} onValueChange={value => setSelected(value as Tab)}>
    <div className="astron-sh-detail-tabbar"><TabsList aria-label={t('skillhub.catalog.skillDetails')}>{visible.map(tab => <TabsTrigger key={tab} value={tab}>{names[tab]}</TabsTrigger>)}</TabsList>
      {auditVisible && <Button variant="ghost" size="sm" onClick={() => setAuditOpen(true)}><Icon name="info" />{t('skillhub.catalog.tabSecurityAudit')}</Button>}</div>
    {visible.map(tab => <TabsContent key={tab} value={tab}>
      {active !== tab ? null : tab === 'details' ? <><div className="astron-sh-reading-body">{children}</div><footer className="astron-sh-panel-footer"><span>SKILL.md</span>{!localPackage && <span>{t('skillhub.catalog.currentVersion', { version: detail.version })}</span>}</footer></>
        : tab === 'files' ? <SkillFiles key={detail.detailToken} rootName={detail.slug} token={detail.detailToken} identity={identity} remote={remote} onContextStale={onContextStale} />
          : tab === 'securityAudit' ? null
        : <>
          <ModulePage key={`${identity}/${tab}`} cacheIdentity={identity} page={pages[tab]} setPage={page => setPages(previous => ({ ...previous, [tab]: page }))} onContextStale={onContextStale} tab={tab} token={detail.detailToken} remote={remote} detail={detail} onSelectVersion={onSelectVersion} versionActionLabel={versionActionLabel} /></>}
    </TabsContent>)}
  </Tabs>{auditVisible && <Dialog open={auditOpen} onOpenChange={setAuditOpen}><DialogContent container={container} style={{ maxWidth: 416 }}>
    <DialogTitle className="astron-sh-audit-dialog-title">{t('skillhub.catalog.tabSecurityAudit')}</DialogTitle>
    <DialogDescription className="astron-sh-audit-dialog-copy">{t('skillhub.catalog.auditAnonymousUnavailable')}</DialogDescription>
    <p className="astron-sh-audit-dialog-copy">{t('skillhub.catalog.auditDisclaimer')}</p>
    <Button autoFocus onClick={() => setAuditOpen(false)}>{t('skillhub.catalog.close')}</Button>
  </DialogContent></Dialog>}</div>;
});

function ModulePage({ tab, token, remote, detail, onSelectVersion, versionActionLabel, cacheIdentity, onContextStale, page, setPage }: { page: number; setPage(page: number): void; tab: 'versions' | 'reviews'; token: string; remote: Remote; detail: SkillDetail; onSelectVersion?(version: string): void; versionActionLabel?: string; cacheIdentity?: string; onContextStale?(): void }) {
  const t = useT();
  const names = tabNames(t);
  const result = useQuery({ ...readCacheOptions, queryKey: ['skillhub-module', cacheIdentity, tab, page], retry: false,
    queryFn: async ({ signal }) => {
      const response = tab === 'versions' ? await remote.listVersions(token, page, signal) : await remote.listReviews(token, page, signal);
      if (!response.ok) {
        const error = response.error;
        if (error.code === 'skillhub/registry-error' && error.details.reason === 'AUTH_REQUIRED') throw catalogError(error, t);
        if (error.code === 'skillhub/context-stale') throw new StaleModuleError(t('skillhub.catalog.detailsExpired'));
        if (error.code === 'skillhub/registry-error') {
          if (error.details.reason === 'ANONYMOUS_DENIED') throw new Error(t('skillhub.catalog.anonymousReadDenied'));
          if (error.details.reason === 'NOT_FOUND') throw new Error(t('skillhub.catalog.moduleNotFound'));
        }
        throw new Error(t('skillhub.catalog.moduleUnavailable'));
      }
      return response.value;
    },
  });
  const staleToken = useRef<string | null>(null);
  useEffect(() => {
    if (!(result.error instanceof StaleModuleError)) return;
    if (staleToken.current === null) { staleToken.current = token; onContextStale?.(); }
    else if (staleToken.current !== token) { staleToken.current = null; void result.refetch(); }
  }, [result.error, token, onContextStale, result.refetch]);
  if (result.isPending) return <div className="astron-sh-reading-body" role="status">{t('skillhub.catalog.readingModule', { name: names[tab] })}</div>;
  if (result.isError) return <div className="astron-sh-reading-body" role="alert"><p>{result.error.message}</p><Button onClick={() => { void result.refetch(); }}>{t('skillhub.catalog.retry')}</Button></div>;
  const data = result.data;
  return <>
    <div className="astron-sh-reading-body">
      {tab === 'reviews' && <div className="astron-sh-review-overview"><div><strong>{validRating(detail.ratingAvg) ? detail.ratingAvg.toFixed(1) : '—'}</strong><div>
        {validRating(detail.ratingAvg) && <Rating score={detail.ratingAvg} />}
        <p>{validCount(detail.ratingCount) ? t('skillhub.catalog.ratingCount', { count: detail.ratingCount }) : t('skillhub.catalog.ratingCountUnavailable')} · {t('skillhub.catalog.totalReviews', { count: data.total })}</p>
      </div></div><span className="astron-sh-read-only">{t('skillhub.catalog.readOnly')}</span></div>}
      {data.items.length === 0 ? <div className="astron-sh-module-empty"><Icon name="info" /><h3>{t('skillhub.catalog.noModuleInfo', { name: names[tab] })}</h3><p>{tab === 'reviews' ? t('skillhub.catalog.reviewsPlaceholder') : t('skillhub.catalog.versionsPlaceholder')}</p></div> : data.items.map(item => 'version' in item
        ? <article key={item.version} className="astron-sh-version-row"><span className="astron-sh-version-dot" /><div><h3>{item.version}{item.version === detail.version && <span className="astron-sh-version-current">{t('skillhub.catalog.currentlyViewing')}</span>}</h3>
          <p className="astron-sh-review-text">{item.changelog || t('skillhub.catalog.noReleaseNotes')}</p><p className="astron-sh-version-meta"><time dateTime={item.publishedAt ?? undefined}>{readableDate(item.publishedAt)}</time> · {item.downloadAvailable ? t('skillhub.catalog.downloadable') : t('skillhub.catalog.notDownloadable')}</p>{onSelectVersion && <Button variant="outline" disabled={!item.downloadAvailable || (!versionActionLabel && item.version === detail.version)} onClick={() => onSelectVersion(item.version)}>{versionActionLabel || (item.version === detail.version ? t('skillhub.catalog.currentlyViewingVersion') : t('skillhub.catalog.viewThisVersion'))}</Button>}</div></article>
        : <article key={item.id} className="astron-sh-review"><SkillAvatar name={item.displayName || t('skillhub.catalog.user')} slug={String(item.id)} namespace="reviews" /><div>
          <header><strong>{item.displayName || t('skillhub.catalog.user')}</strong><time dateTime={item.createdAt}>{readableDate(item.createdAt)}</time></header>
          <Rating score={item.score} /><p className="astron-sh-review-text">{item.reviewText || t('skillhub.catalog.noReviewText')}</p>
        </div></article>)}
      {tab === 'reviews' && <p className="astron-sh-review-note"><Icon name="info" />{t('skillhub.catalog.reviewNote')}</p>}
    </div>
    <nav aria-label={t('skillhub.catalog.modulePagination', { name: names[tab] })} className="astron-sh-panel-footer">
      <span role="status">{t('skillhub.catalog.paginationStatus', { page: page + 1, total: data.total })}</span><div>
      <Button variant="ghost" disabled={page === 0} onClick={() => setPage(page - 1)}>{t('skillhub.catalog.previousPage')}</Button>
      <Button variant="ghost" disabled={(page + 1) * data.size >= data.total} onClick={() => setPage(page + 1)}>{t('skillhub.catalog.nextPage')}</Button>
      </div>
    </nav>
  </>;
}
class StaleModuleError extends Error {}
function Rating({ score }: { score: number }) {
  const t = useT();
  return <span className="astron-sh-stars" aria-label={t('skillhub.catalog.ratingLabel', { score })} title={`${score} / 5`}>
    {[1, 2, 3, 4, 5].map(value => <span key={value} data-filled={value <= Math.round(score)}><Icon name="star" /></span>)}
    <span className="astron-sh-rating-number">{score.toFixed(1)}</span>
  </span>;
}
