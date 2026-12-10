import { exactInstalledSkill, UseSkillButton } from './use-skill.js';
import { matchesReceipt, resolveReceiptContext, readReceiptInventory, type ReceiptReads } from './receipt-context.js';
import { receiptInventoryIssue, receiptPresentation } from './install-receipt-presentation.js';
import { Button } from './ui.js';
import { ConversationStyles } from './conversation-styles.js';
import { SkillAvatar } from './skill-card.js';
import { readableDate } from './skill-presentation.js';
import { OperationDetails } from './operation-details.js';
import { NativeControlStyles } from './native-control-styles.js';
import type { ToolCallViewProps } from '@deepseek-ai/dsh-client-ui-tool/client';
import { useState } from 'react';
import { QueryClientProvider, useQuery } from '@tanstack/react-query';
import type { QueryClient } from '@tanstack/react-query';
import type { InstallationServices } from './install-control.js';
import { parseInstallResult, parseInstallFailure, parsePendingInstallResult, isCancelledInstallResult } from './install-result.js';
import type { InstallFailure } from './install-result.js';
import type { InstallResult, PendingInstallResult } from './install-result.js';
import { SkillInstallDialog } from './install-dialog.js';
import type { SearchViewServices } from './conversation-detail.js';
import { useInstallationOperation } from './use-installation-operation.js';
import { useT } from './use-t.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';

export interface InstallViewServices {
  client: QueryClient;
  receipt: ReceiptReads;
  confirmation?: SearchViewServices;
  installation: Pick<InstallationServices, 'sessionId' | 'operation' | 'installed' | 'skillUse'>;
  openInstalled(result: InstallResult): Promise<void>;
}

export class CatalogUnavailableError extends Error {}

function failureMessages(t: Translate = zhT): Record<InstallFailure['code'], string> {
  return {
    CONTEXT_STALE: t('skillhub.install.failureContextStale'),
    REQUEST_CONFLICT: t('skillhub.install.failureRequestConflict'),
    SOURCE_NOT_CONFIGURED: t('skillhub.install.failureSourceNotConfigured'),
    SOURCE_DENIED: t('skillhub.install.failureSourceDenied'),
    SKILL_UNAVAILABLE: t('skillhub.install.failureSkillUnavailable'),
    RATE_LIMITED: t('skillhub.install.failureRateLimited'),
    SOURCE_UNAVAILABLE: t('skillhub.install.failureSourceUnavailable'),
    TARGET_UNAVAILABLE: t('skillhub.install.failureTargetUnavailable'),
    UNCONFIRMED: t('skillhub.install.failureUnconfirmed'),
  };
}

export function InstallToolView(props: ToolCallViewProps & { services: InstallViewServices }) {
  return <div className="skillhub-controls" style={{ minWidth: 0, overflowWrap: 'anywhere', font: 'inherit' }}>
    <NativeControlStyles /><ConversationStyles />
    <InstallToolViewContent {...props} />
  </div>;
}

function InstallToolViewContent(props: ToolCallViewProps & { services: InstallViewServices }) {
  const t = useT();
  if (props.phase === 'preparing') return <p role="status">{t('skillhub.install.preparingRequest')}</p>;
  if (props.phase === 'start') return <p role="status">{t('skillhub.install.verifyingSkillAndLocation')}</p>;
  if (props.block.isError) return <section aria-label={t('skillhub.install.installRequestUnconfirmed')}>
    <p role="alert">{t('skillhub.install.installRequestUnconfirmedBody')}</p>
    {props.inspect && <button onClick={props.inspect}>{t('skillhub.install.viewCallDetails')}</button>}
  </section>;
  if (isCancelledInstallResult(props.block.meta)) return <p role="status">{t('skillhub.install.installNotSubmitted')}</p>;
  const failure = parseInstallFailure(props.block.meta);
  if (failure) return <section aria-label={t('skillhub.install.installRequestUnconfirmed')}>
    <p role="alert">{failureMessages(t)[failure.code]}</p>
    {props.inspect && <button onClick={props.inspect}>{t('skillhub.install.viewCallDetails')}</button>}
  </section>;
  const pending = parsePendingInstallResult(props.block.meta);
  if (pending) return <PendingInstallation result={pending} services={props.services.confirmation} />;
  const result = parseInstallResult(props.block.meta);
  if (!result) return <section aria-label={t('skillhub.install.installRecord')}>
    <p>{t('skillhub.install.recordFormatUnrecognized')}</p>
    {props.inspect && <button onClick={props.inspect}>{t('skillhub.install.viewCallDetails')}</button>}
  </section>;
  return <QueryClientProvider client={props.services.client}>
    <InstallationResult result={result} services={props.services.installation} receipt={props.services.receipt} openInstalled={props.services.openInstalled} />
  </QueryClientProvider>;
}

function InstallationResult({ result, services, receipt, openInstalled }: {
  result: InstallResult; services: InstallViewServices['installation']; receipt: ReceiptReads; openInstalled: InstallViewServices['openInstalled'];
}) {
  const [actionStatus, setActionStatus] = useState('');
  const [opening, setOpening] = useState(false);
  const t = useT();
  const query = useInstallationOperation(services, result.hostInstanceId, result.operationId);
  const operation = query.data;
  const mismatch = !!operation && !matchesReceipt(operation, result);
  const canInspectCurrent = !query.isError && !mismatch && (operation?.phase === 'completed'
    || (operation?.phase === 'failed' && ['not-needed', 'restored'].includes(operation.recovery)));
  const context = useQuery({ queryKey: ['skillhub-receipt-context', services.sessionId, result.hostInstanceId,
    result.operationId, result.sourceLabel, result.sourceRevision, receipt.sessionGeneration], retry: false, enabled: canInspectCurrent,
    queryFn: ({ signal }) => resolveReceiptContext(receipt, result, signal) });
  const current = useQuery({ queryKey: ['skillhub-installed', services.sessionId, context.data?.sourceRevision,
    'receipt', result.hostInstanceId, result.operationId, result.sourceLabel, receipt.sessionGeneration], retry: false,
    enabled: canInspectCurrent && !!context.data && !context.isFetching && !context.isError,
    queryFn: ({ signal }) => readReceiptInventory(receipt, result, context.data!, signal) });
  const entries = current.data?.items.filter(item => item.registry?.replace(/\/+$/, '') === result.sourceLabel.replace(/\/+$/, '') && item.namespace === result.namespace && item.slug === result.slug) ?? [];
  const inventoryIssue = canInspectCurrent ? receiptInventoryIssue(result, context.isError ? undefined : current.data, context.isError || current.isError, t) : null;
  const inventoryPending = canInspectCurrent && (!context.isError && (context.isPending || context.isFetching || current.isPending || current.isFetching));
  const presentation = receiptPresentation(operation, query.isError || !!mismatch, inventoryPending, inventoryIssue, t);
  return <section aria-label={t('skillhub.install.installResult')} className="astron-sh-conversation-result astron-sh-conversation-install">
    <header className="astron-sh-conversation-identity"><SkillAvatar slug={result.slug} namespace={result.namespace} /><div><h4>{result.slug}</h4><p>@{result.namespace}/{result.slug}</p></div><span className="astron-sh-install-badge" data-tone={presentation.tone}>{presentation.label}</span></header>
    <p className="astron-sh-conversation-caption">v{result.version} · {result.targetLabel}</p>
    <p className="astron-sh-install-outcome" role={presentation.tone === 'warning' ? 'alert' : 'status'}>{presentation.message}</p>
    <div className="astron-sh-install-actions">{canInspectCurrent && operation?.phase === 'completed' && !context.isError && context.data && entries.some(item => item.state === 'present' && item.installationState !== 'disabled' && item.version === result.version && (item.scope === 'user' ? '当前用户' : '当前项目') === operation.targetLabel) && <UseSkillButton services={services.skillUse} revision={context.data.sourceRevision} resolve={async signal => {
      const inventory = await readReceiptInventory(receipt, result, context.data!, signal);
      const scope = operation.targetLabel === '当前用户' ? 'user' : operation.targetLabel === '当前项目' ? 'project' : undefined;
      return scope ? exactInstalledSkill(inventory, { ...result, registry: result.sourceLabel, scope })?.itemKey ?? '' : '';
    }} />}<Button variant="outline" disabled={query.isFetching || inventoryPending} onClick={() => {
      // Settled operation reads invalidate the enabled current-inventory query in the shared hook.
      void query.refetch();
    }}>{query.isFetching || inventoryPending ? t('skillhub.install.verifyingEllipsis') : t('skillhub.install.verifyStatus')}</Button>
    {canInspectCurrent && <Button variant="ghost" disabled={opening} onClick={() => {
      setOpening(true); setActionStatus('');
      void openInstalled(result).catch(error => setActionStatus(error instanceof CatalogUnavailableError
        ? t('skillhub.install.marketplaceUnavailable')
        : t('skillhub.install.sessionChangedOpenInstalled')))
        .finally(() => setOpening(false));
    }}>{t('skillhub.install.viewInInstalled')}</Button>}</div>
    <details className="astron-sh-install-record"><summary>{t('skillhub.install.installRecordSummary')}</summary>
      {!query.isError && !mismatch && operation?.phase === 'completed' && <p>
        {t('skillhub.install.lastVerified')}{operation.discovery === 'confirmed' ? t('skillhub.install.dshFoundSkillContent') : t('skillhub.install.dshSkillContentNotConfirmed')}
        {query.dataUpdatedAt > 0 && <> · {readableDate(new Date(query.dataUpdatedAt).toISOString(), true)}</>}
      </p>}
    {canInspectCurrent && <section className="astron-sh-current-install-record" aria-label={t('skillhub.install.currentInstallRecord')}>
      <h4>{t('skillhub.install.currentSessionVisibleRecords')}</h4>
      {context.isError ? <p role="alert">{context.error.message}</p> : context.isFetching || current.isPending || current.isFetching ? <p role="status">{t('skillhub.install.verifyingCurrentRecords')}</p>
        : current.isError ? <p role="alert">{current.error.message}</p>
          : <>
            {!current.data.complete && <p role="alert">{t('skillhub.install.currentRecordsIncomplete')}</p>}
            {entries.length ? <ul>{entries.map(item => <li key={item.itemKey}>
              {item.scope === 'project' ? t('skillhub.install.currentProject') : t('skillhub.install.currentUser')} · {item.version} · {item.installationState === 'disabled' ? t('skillhub.install.disabled') : item.state === 'present' ? t('skillhub.install.fileExists') : t('skillhub.install.localStateAbnormal')}
            </li>)}</ul> : current.data.complete ? <p>{t('skillhub.install.noRecordInCurrentScope')}</p> : null}
          </>}
    </section>}

    {!query.isError && !mismatch && operation && <OperationDetails operation={operation} />}
    <details className="astron-sh-conversation-provenance"><summary>{t('skillhub.install.operationInfo')}</summary><p>{result.sourceLabel} · {result.hostLabel}</p><p>{t('skillhub.install.originalRequestAcceptedAt')} <time dateTime={result.createdAt}>{readableDate(result.createdAt, true)}</time></p><p>{t('skillhub.install.operationId')}<code>{result.operationId}</code></p>
      <button onClick={() => {
        if (!navigator.clipboard?.writeText) { setActionStatus(t('skillhub.install.clipboardUnavailable')); return; }
        void navigator.clipboard.writeText(result.operationId).then(() => setActionStatus(t('skillhub.install.operationIdCopied')),
          () => setActionStatus(t('skillhub.install.copyFailed')));
      }}>{t('skillhub.install.copyOperationId')}</button>
    </details>
    </details>
    {actionStatus && <p role="status">{actionStatus}</p>}
  </section>;
}

export function PendingInstallation({ result, services }: { result: PendingInstallResult; services?: SearchViewServices }) {
  const [open, setOpen] = useState(false);
  const t = useT();
  return <section className="astron-sh-conversation-result astron-sh-conversation-install" aria-label={t('skillhub.install.chooseInstallScope')}>
    <header className="astron-sh-conversation-identity"><SkillAvatar slug={result.slug} namespace={result.namespace} />
      <div><h4>{result.slug}</h4><p>@{result.namespace}/{result.slug} · v{result.version}</p></div>
      <span className="astron-sh-install-badge" data-tone="warning">{t('skillhub.install.waitingConfirmation')}</span></header>
    <p>{t('skillhub.install.notInstalledChooseScope')}</p>
    <p className="astron-sh-conversation-caption">{t('skillhub.install.currentProjectCaption')}<br />{t('skillhub.install.currentUserCaption')}</p>
    <Button disabled={!services} onClick={() => setOpen(true)}>{t('skillhub.install.chooseScopeAndInstall')}</Button>
    {!services && <p role="alert">{t('skillhub.install.cannotOpenConfirmation')}</p>}
    <p className="astron-sh-conversation-caption">{t('skillhub.install.pendingRecordNote')}</p>
    {open && services && <SkillInstallDialog client={services.client} services={services.installation} initiatedFrom="conversation"
      identity={JSON.stringify([result.toolCallId, result.selectionRef])} close={() => setOpen(false)} load={async signal => {
        const [context, detail] = await Promise.all([services.remote.getContext(), services.openDetail(result.selectionRef, signal)]);
        if (!context.ok || !detail.ok || context.value.sourceRevision !== result.sourceRevision) throw new Error(t('skillhub.install.selectionStale'));
        return { detail: detail.value, sourceRevision: context.value.sourceRevision };
      }} />}
  </section>;
}
