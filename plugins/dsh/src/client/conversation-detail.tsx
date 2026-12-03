import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { QueryClientProvider, useMutation, useQuery } from '@tanstack/react-query';
import type { QueryClient } from '@tanstack/react-query';
import type { RemoteResult, TypertRemoteNamespaceMap } from '@deepseek-ai/dsh-typert-protocol';
import type { ConversationDetail as ConversationDetailData } from '../host/types.js';
import { NativeControlStyles } from './native-control-styles.js';
import { SkillAvatar, SkillMetrics } from './skill-card.js';
import { DetailContent } from './detail-content.js';
import { SkillInstallDialog } from './install-dialog.js';
import { SkillPrimaryActions } from './skill-primary-actions.js';
import { InstallationManagement } from './management-tool-view.js';
import { SkillWebsiteLink } from './skill-website-link.js';
import { Button } from './ui.js';
import type { InstallationServices } from './install-control.js';
import { useT } from './use-t.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import '../../lib/typert.remote-client.js';
import type { ConversationSearchResult } from '../host/search-result.js';
import { zhT } from './strings.js';

export interface SearchViewServices {
  client: QueryClient;
  remote: TypertRemoteNamespaceMap['skillhub'];
  openDetail: (reference: string, signal: AbortSignal) => Promise<RemoteResult<ConversationDetailData>>;
  reopenDetail: (callId: string, reference: string, signal: AbortSignal) => Promise<RemoteResult<ConversationDetailData>>;
  acknowledgeDetail: (reference: string, token: string) => Promise<RemoteResult<boolean>>;
  installation: InstallationServices;
  openCatalog: (result: ConversationSearchResult) => Promise<void>;
}
class StaleDetailError extends Error {}
function value<T>(result: RemoteResult<T>, t: Translate = zhT): T {
  if (result.ok) return result.value;
  if (result.error.code === 'skillhub/context-stale') throw new StaleDetailError(t('skillhub.ui.searchReferenceStale'));
  throw new Error(t('skillhub.ui.detailTemporarilyUnavailable'));
}
export function ConversationDetail({ reference, callId, originalSource, services, close, browseVersions, allowHistoricalReopen = true }: {
  reference: string; callId: string; originalSource: string; services: SearchViewServices; close: () => void; browseVersions?: () => void; allowHistoricalReopen?: boolean;
}) {
  const t = useT();
  const dialog = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const element = dialog.current!;
    const previous = document.activeElement;
    element.showModal();
    return () => { element.close(); if (previous instanceof HTMLElement && previous.isConnected) previous.focus(); };
  }, []);
  return <dialog ref={dialog} className="skillhub-controls astron-sh-detail-drawer" aria-label={t('skillhub.ui.skillDetails')} onCancel={event => { event.preventDefault(); close(); }}
    style={{ margin: '0 0 0 auto', height: '100dvh', maxHeight: '100dvh', width: 'min(1080px, 100vw)', maxWidth: '100vw', boxSizing: 'border-box', border: '1px solid #8885', padding: 24, overflowY: 'auto', font: 'inherit', lineHeight: 1.6, overflowWrap: 'anywhere' }}>
    <NativeControlStyles />
    <button autoFocus onClick={close} style={{ float: 'right', minHeight: 40 }} aria-label={t('skillhub.ui.closeSkillDetails')}>{t('skillhub.ui.close')}</button>
    <QueryClientProvider client={services.client}><Content reference={reference} callId={callId} originalSource={originalSource} services={services} close={close} browseVersions={browseVersions} allowHistoricalReopen={allowHistoricalReopen} /></QueryClientProvider>
  </dialog>;
}
function Content({ reference, callId, originalSource, services, close, browseVersions, allowHistoricalReopen }: { reference: string; callId: string; originalSource: string; services: SearchViewServices; close(): void; browseVersions?: () => void; allowHistoricalReopen: boolean }) {
  const t = useT();
  const [reopening, setReopening] = useState(false);
  const query = useQuery({ queryKey: ['skillhub-conversation-detail', services.installation.sessionId, callId, reference, reopening], retry: false, gcTime: 0, refetchOnWindowFocus: false, refetchOnReconnect: false,
    queryFn: async ({ signal }) => {
      const [context, detail] = await Promise.all([services.remote.getContext(), reopening && allowHistoricalReopen ? services.reopenDetail(callId, reference, signal) : services.openDetail(reference, signal)]);
      return { context: value(context, t), detail: value(detail, t) };
    },
  });
  if (query.isPending || query.isFetching) return <p role="status">{t('skillhub.ui.readingSkillDetails')}</p>;
  if (query.isError) return <div role="alert">
    <p>{t('skillhub.ui.originalSearchSource', { source: originalSource })}</p>
    {query.error instanceof StaleDetailError
      ? <><p>{reopening || !allowHistoricalReopen ? t('skillhub.ui.cannotReverifyRecord') : query.error.message}</p>
        {!reopening && allowHistoricalReopen && <button onClick={() => setReopening(true)}>{t('skillhub.ui.reopenDetails')}</button>}</>
      : <><p>{query.error.message}</p><button onClick={() => { void query.refetch(); }}>{t('skillhub.ui.retry')}</button></>}
  </div>;
  const { context, detail } = query.data;
  return <>
    {reopening && <p role="status">{t('skillhub.ui.detailReverified')}</p>}
    <div className="astron-sh-detail-heading"><SkillAvatar name={detail.title} slug={detail.slug} namespace={detail.namespace} /><div><h2>{detail.title}</h2><p>@{detail.namespace}/{detail.slug} · {detail.version}</p></div><SkillWebsiteLink webUrl={detail.webUrl} enabled={context.configured} /></div><p>{detail.summary}</p><SkillMetrics item={detail} />
    <Acknowledgment key={detail.detailToken} reference={detail.selectionRef} token={detail.detailToken} acknowledge={services.acknowledgeDetail} />
    <ConversationSkillActions detail={detail} revision={context.sourceRevision} services={services} close={close}>
    <article className="astron-sh-documentation"><DetailContent detail={detail} modes={context.detailTabs} remote={services.remote} retry={() => { void query.refetch(); }} cacheIdentity={JSON.stringify([services.installation.sessionId, context.sourceRevision, detail.namespace, detail.slug, detail.version])} onContextStale={() => { void query.refetch(); }} onSelectVersion={browseVersions} versionActionLabel={t('skillhub.ui.goToMarketplaceVersion')} /></article></ConversationSkillActions>
    <details className="astron-sh-conversation-provenance"><summary>{t('skillhub.ui.sourceInfo')}</summary><p>{t('skillhub.ui.originalSearchSource', { source: originalSource })}</p><p>{t('skillhub.ui.currentDetailSource', { url: context.registryUrl })}</p></details>
  </>;
}
function ConversationSkillActions({ detail, revision, services, close, children }: { detail: ConversationDetailData; revision: string; services: SearchViewServices; close(): void; children: ReactNode }) {
  const t = useT();
  const [install, setInstall] = useState(false);
  const inventory = useQuery({ queryKey: ['skillhub-installed', services.installation.sessionId, revision], retry: false,
    queryFn: async ({ signal }) => value(await services.installation.installed(revision, signal), t) });
  const records = inventory.data?.items.filter(item => item.currentSource !== false && item.namespace === detail.namespace && item.slug === detail.slug) ?? [];
  const verified = !!inventory.data && !inventory.isError && inventory.data.complete && !inventory.data.unavailable.length;
  return <>
    {records.length ? <SkillPrimaryActions items={records} revision={revision} verified={verified} select={services.installation.management?.selectSkillUse}
      useSkill={services.installation.skillUse} label={t('skillhub.ui.useInstalledVersion')} onUsed={close} />
      : <Button disabled={!verified} onClick={() => setInstall(true)}>{t('skillhub.ui.install')}</Button>}
    <div className="astron-sh-detail-layout"><div className="astron-sh-detail-main">{children}</div><aside className="astron-sh-detail-aside">
      {services.installation.management && <InstallationManagement identity={detail} revision={revision} services={services.installation.management} onUsed={close}
        onInstall={records.length ? () => setInstall(true) : undefined} />}
    </aside></div>
    {install && <SkillInstallDialog client={services.client} identity={detail.detailToken} services={services.installation} initiatedFrom="conversation" close={() => setInstall(false)}
      load={async signal => {
        const context = value(await services.remote.getContext(), t);
        if (context.sourceRevision !== revision) throw new Error(t('skillhub.ui.sourceChangedReopen'));
        return { detail: value(await services.openDetail(detail.selectionRef, signal), t), sourceRevision: revision };
      }} />}
  </>;
}
function Acknowledgment({ reference, token, acknowledge }: {
  reference: string; token: string; acknowledge: SearchViewServices['acknowledgeDetail'];
}) {
  const t = useT();
  const { mutate, isError } = useMutation({ mutationFn: async () => {
    if (!value(await acknowledge(reference, token), t)) throw new Error('Display acknowledgment refused.');
  }, retry: false });
  useEffect(() => {
    let sent = false;
    const confirm = () => { if (!sent && document.visibilityState === 'visible') { sent = true; mutate(); } };
    confirm(); document.addEventListener('visibilitychange', confirm);
    return () => document.removeEventListener('visibilitychange', confirm);
  }, [mutate]);
  return isError ? <p role="alert">{t('skillhub.ui.detailConfirmFailed')}</p> : null;
}
