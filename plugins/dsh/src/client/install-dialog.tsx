import { useRef, useState } from 'react';
import { QueryClientProvider, useQuery, type QueryClient } from '@tanstack/react-query';
import { useT } from './use-t.js';
import type { SkillDetail, HostInstallRequest, InstalledSkillList } from '../host/types.js';
import { InstallationProgressPanel, type InstallationProgressJob } from './installation-progress.js';
import { InstallControl, type InstallationServices } from './install-control.js';
import { Dialog, DialogContent, DialogDescription, DialogTitle, Button } from './ui.js';
import { NativeControlStyles } from './native-control-styles.js';
import { SkillAvatar } from './skill-card.js';
import { OperationSurfaceStyles } from './operation-styles.js';

/** A fresh, identity-bound read for confirmation; no navigation or write on opening. */
export function SkillInstallDialog({ client, identity, load, services, initiatedFrom, close, onManage }: {
  client: QueryClient; identity: string; load(signal: AbortSignal): Promise<{ detail: SkillDetail; sourceRevision: string }>;
  services: InstallationServices; initiatedFrom: HostInstallRequest['initiatedFrom']; close(): void; onManage?(item: InstalledSkillList['items'][number]): void;
}) {
  const [container, setContainer] = useState<HTMLDivElement | null>(null);
  const t = useT();
  const opener = useRef(typeof document === 'undefined' ? null : document.activeElement);
  return <div ref={setContainer} className="skillhub-controls"><NativeControlStyles /><OperationSurfaceStyles />{container && <Dialog open onOpenChange={open => { if (!open) close(); }}>
    <DialogContent className="astron-sh-dialog astron-sh-operation-dialog" container={container} onCloseAutoFocus={event => { event.preventDefault(); if (opener.current instanceof HTMLElement && opener.current.isConnected) opener.current.focus(); }}>
      <DialogTitle>{t('skillhub.install.installSkill')}</DialogTitle><DialogDescription>{t('skillhub.install.chooseSkillScope')}</DialogDescription>
      <QueryClientProvider client={client}><Content identity={identity} load={load} services={services} initiatedFrom={initiatedFrom} close={close} onManage={onManage} /></QueryClientProvider>
    </DialogContent>
  </Dialog>}</div>;
}
function Content({ identity, load, services, initiatedFrom, close, onManage }: {
  identity: string; load(signal: AbortSignal): Promise<{ detail: SkillDetail; sourceRevision: string }>;
  services: InstallationServices; initiatedFrom: HostInstallRequest['initiatedFrom']; close(): void; onManage?(item: InstalledSkillList['items'][number]): void;
}) {
  const [job, setJob] = useState<InstallationProgressJob | null>(null);
  const t = useT();
  const result = useQuery({ queryKey: ['skillhub-install-confirmation', services.sessionId, identity], gcTime: 0, retry: false,
    refetchOnWindowFocus: false, refetchOnReconnect: false, queryFn: ({ signal }) => load(signal) });
  if (result.isPending) return <><p role="status">{t('skillhub.install.verifyingVersionAndLocation')}</p><Button onClick={close}>{t('skillhub.install.cancel')}</Button></>;
  if (result.isError) return <><p role="alert">{t('skillhub.install.cannotReadInstallInfo')}</p><div className="astron-sh-dialog-actions"><Button onClick={close}>{t('skillhub.install.cancel')}</Button><Button onClick={() => { void result.refetch(); }}>{t('skillhub.install.retry')}</Button></div></>;
  return <div className="astron-sh-install-dialog-layout">
    <div className="astron-sh-install-dialog-identity"><SkillAvatar name={result.data.detail.title} namespace={result.data.detail.namespace} slug={result.data.detail.slug} />
      <div><strong>{result.data.detail.title}</strong><p>@{result.data.detail.namespace}/{result.data.detail.slug} · {result.data.detail.version}</p></div></div>
    {job ? <><dl className="astron-sh-install-confirmed-scope"><dt>{t('skillhub.install.installScope')}</dt><dd>{job.scope === 'project' ? t('skillhub.install.thisProjectOnly') : t('skillhub.install.allProjects')}</dd></dl>
      <InstallationProgressPanel job={job} services={services} onUsed={close} /><p className="astron-sh-install-close-note">{t('skillhub.install.closeNote')}</p><div className="astron-sh-dialog-actions"><Button autoFocus onClick={close}>{t('skillhub.install.close')}</Button></div></>
      : <InstallControl key={result.data.sourceRevision} detail={result.data.detail} sourceRevision={result.data.sourceRevision} services={services} initiatedFrom={initiatedFrom}
        presentation="dialog" onClose={close} onManage={onManage} onSubmitted={value => { setJob(value); }} onContextStale={() => { void result.refetch(); }} />}
  </div>;
}
