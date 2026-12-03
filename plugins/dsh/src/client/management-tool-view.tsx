import { packageDownload } from './package-transfer.js';
import { ManagementNoticeBoundary, useManagementNotice } from './management-notice.js';
import * as DropdownMenu from '@radix-ui/react-dropdown-menu';
import { createContext, useEffect, useContext, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import { QueryClientProvider, useQuery, type QueryClient } from '@tanstack/react-query';
import type { ToolCallViewProps } from '@deepseek-ai/dsh-client-ui-tool/client';
import type { RemoteResult } from '@deepseek-ai/dsh-typert-protocol';
import type { ConversationManagementResult, InstalledSkillList, InstalledUpdateCheck, SkillAvailability } from '../host/types.js';
import type { InstallationServices } from './install-control.js';
import { parseManagementResult, managementReason, type ManagementViewResult, type ManagementReceipt } from './management-result.js';
import { NativeControlStyles } from './native-control-styles.js';
import { ConversationStyles } from './conversation-styles.js';
import { Badge, Button, Dialog, DialogContent, DialogTitle, DialogDescription } from './ui.js';
import { SkillPrimaryActions, type SelectSkillUse, skillInstallationSummary } from './skill-primary-actions.js';
import { UseSkillButton } from './use-skill.js';
import type { SkillUseServices } from './use-skill.js';
import { useInstallationOperation } from './use-installation-operation.js';
import { useT } from './use-t.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zh } from './locales/mgmt.js';

function text(key: string, t?: Translate, params?: Record<string, unknown>): string {
  if (t) return t(key, params);
  const template = zh[key] ?? key;
  return params ? template.replace(/\{(\w+)\}/g, (_, name: string) => String(params[name] ?? '')) : template;
}

export interface ManagementViewServices {
  openChanges?(item: InstalledSkillList['items'][number], upgrade: boolean, version?: string, revision?: string): void;
  selectSkillUse?: SelectSkillUse;
  client: QueryClient;
  installation: InstallationServices;
  refreshInstalled(signal: AbortSignal): Promise<{ sourceRevision: string; list: InstalledSkillList }>;
  exportPackage?(revision: string, itemKey: string, signal: AbortSignal): Promise<RemoteResult<{ filename: string; base64: string }>>;
  availability?(revision: string, itemKey: string, signal: AbortSignal): Promise<RemoteResult<SkillAvailability>>;
  check(revision: string, itemKey: string, signal: AbortSignal): Promise<RemoteResult<InstalledUpdateCheck>>;
  begin(revision: string, itemKey: string, action: 'upgrade' | 'uninstall' | 'enable' | 'disable', version: string | null, requestKey: string, signal: AbortSignal): Promise<RemoteResult<ConversationManagementResult>>;
  confirm(ref: string, confirmed: boolean, signal: AbortSignal): Promise<RemoteResult<ConversationManagementResult>>;
  assertCurrent(): void;
}
type Item = InstalledSkillList['items'][number];
const scopeLabel = (scope: string, t?: Translate) => scope === 'user' ? text('skillhub.mgmt.currentUser', t) : text('skillhub.mgmt.currentProject', t);
class ManagementRequestError extends Error {
  constructor(readonly code: string, message = text('skillhub.mgmt.managementRequestNotConfirmed', undefined)) { super(message); }
}
function read<T>(response: RemoteResult<T>, t?: Translate): T {
  if (!response.ok) throw new ManagementRequestError(response.error.code, text('skillhub.mgmt.managementRequestNotConfirmed', t));
  return response.value;
}
function stale(error: unknown): boolean {
  return error instanceof ManagementRequestError && ['skillhub/context-stale', 'skillhub/request-conflict'].includes(error.code);
}
function failureMessage(error: unknown, t?: Translate): string {
  return stale(error) ? text('skillhub.mgmt.failureStale', t) : text('skillhub.mgmt.failureUnavailable', t);
}
/** Validate the historical reference without rebinding it to a newer version or another scope. */
export async function verifyManagementReference(services: ManagementViewServices, revision: string, itemKey: string, signal: AbortSignal, t?: Translate): Promise<Item> {
  services.assertCurrent();
  const list = read(await services.installation.installed(revision, signal), t);
  services.assertCurrent(); signal.throwIfAborted();
  const item = list.items.find(item => item.itemKey === itemKey);
  if (!item) {
    if (!list.complete || list.unavailable.length) throw new ManagementRequestError('skillhub/installation-unavailable', text('skillhub.mgmt.managementRequestNotConfirmed', t));
    throw new ManagementRequestError('skillhub/context-stale', text('skillhub.mgmt.managementRequestNotConfirmed', t));
  }
  return item;
}
/** Only reference validation retires a row; task selection cancellation belongs to UseSkillButton. */
export function verifiedManagementUse(services: ManagementViewServices, revision: string, itemKey: string, onInvalid: (message: string) => void, t?: Translate): InstallationServices['skillUse'] {
  const use = services.installation.skillUse;
  return use ? { useSkill: async (...args) => {
    try {
      const item = await verifyManagementReference(services, revision, itemKey, args[2], t);
      if (item.installationState === 'disabled') throw new ManagementRequestError('skillhub/context-stale', text('skillhub.mgmt.managementRequestNotConfirmed', t));
    }
    catch (failure) { onInvalid(failureMessage(failure, t)); throw failure; }
    await use.useSkill(...args);
  } } : undefined;
}
export function ManagementToolView(props: ToolCallViewProps & { services: ManagementViewServices }) {
  const t = useT();
  const staleResponse = props.phase !== 'preparing' && props.phase !== 'start' && props.block.meta && typeof props.block.meta === 'object' && Reflect.get(props.block.meta, 'status') === 'not-confirmed' && Reflect.get(props.block.meta, 'reason') === 'CONTEXT_STALE';
  const result = props.phase === 'preparing' || props.phase === 'start' ? undefined : parseManagementResult(props.block.meta, props.callId);
  return <QueryClientProvider client={props.services.client}><div className="skillhub-controls">
    <NativeControlStyles /><ConversationStyles /><ManagementStyles />
    <section className={`astron-sh-conversation-result astron-sh-management-view ${result?.kind === 'skillhub-installed' ? 'astron-sh-management-catalog' : 'astron-sh-management-compact'}`} aria-label={t('skillhub.mgmt.skillHubManagement')}>
      {props.phase === 'preparing' || props.phase === 'start' ? <p role="status">{t('skillhub.mgmt.processingManagementRequest')}</p>
        : props.block.isError || !result ? <ManagementRefreshBoundary services={props.services}><p role="alert">{staleResponse ? t('skillhub.mgmt.failureStale') : t('skillhub.mgmt.managementRequestUnconfirmed')}</p><RefreshInstalled /></ManagementRefreshBoundary>
          : <ManagementContent key={props.callId} result={result} services={props.services} />}
      {props.phase !== 'preparing' && props.phase !== 'start' && props.block.isError && props.inspect && <details className="astron-sh-conversation-provenance"><summary>{t('skillhub.mgmt.operationDetails')}</summary><Button size="sm" variant="ghost" onClick={props.inspect}>{t('skillhub.mgmt.viewCallDetails')}</Button></details>}
    </section>
  </div></QueryClientProvider>;
}
export function ManagementContent({ result, services }: { result: ManagementViewResult; services: ManagementViewServices }) {
  return <ManagementRefreshBoundary services={services} previousRevision={'sourceRevision' in result ? result.sourceRevision : undefined}><ManagementResultContent result={result} services={services} /></ManagementRefreshBoundary>;
}
function ManagementResultContent({ result, services }: { result: ManagementViewResult; services: ManagementViewServices }) {
  if (result.kind === 'skillhub-availability') return <AvailabilityResult value={result.diagnosis} standalone />;
  if (result.kind === 'skillhub-operation') return <ManagementOperation result={result} services={services} />;
  if (result.kind === 'skillhub-management') return <ManagementConfirmation initial={result} services={services} />;
  if (result.kind === 'skillhub-update-check') return <ManagementRow item={result.item} revision={result.sourceRevision} services={services} initialCheck={result.check} checkOnly />;
  return <InstalledList list={result} revision={result.sourceRevision} services={services} />;
}
export function availabilityNotice(value: SkillAvailability, t?: Translate): { message: string; success: boolean } {
  if (value.installationState === 'disabled') return { message: value.discovery === 'winner' ? text('skillhub.mgmt.availabilityDisabledWithCache', t) : text('skillhub.mgmt.availabilityDisabled', t), success: false };
  const restricted = [value.invocation?.userInvocable === false ? text('skillhub.mgmt.userInvocation', t, { state: text('skillhub.mgmt.disabled', t) }) : '', value.invocation?.modelInvocable === false ? text('skillhub.mgmt.modelInvocation', t, { state: text('skillhub.mgmt.disabled', t) }) : ''].filter(Boolean);
  if (restricted.length) return { message: text('skillhub.mgmt.availabilityRestricted', t, { restrictions: restricted.join(text('skillhub.mgmt.listSeparator', t)) }), success: false };
  if (value.reason === 'observed') return { message: value.association === 'not-associated' ? text('skillhub.mgmt.availabilitySameNameUnassociated', t) : text('skillhub.mgmt.availabilityDiscovered', t), success: value.association !== 'not-associated' };
  const keys: Partial<Record<SkillAvailability['reason'], string>> = {
    'same-name-winner': 'skillhub.mgmt.availabilitySameNameWinner',
    'host-unavailable': 'skillhub.mgmt.availabilityHostUnavailable',
    'files-missing': 'skillhub.mgmt.availabilityFilesMissing',
    'files-unreadable': 'skillhub.mgmt.availabilityFilesUnreadable',
    'local-changes': 'skillhub.mgmt.availabilityLocalChanges',
    'baseline-unverified': 'skillhub.mgmt.availabilityBaselineUnverified',
    'definition-unverified': 'skillhub.mgmt.availabilityDefinitionUnverified',
    'snapshot-unavailable': 'skillhub.mgmt.availabilitySnapshotUnavailable',
    'snapshot-incomplete': 'skillhub.mgmt.availabilitySnapshotIncomplete',
    'observation-changed': 'skillhub.mgmt.availabilityObservationChanged',
    'not-discovered': 'skillhub.mgmt.availabilityNotDiscovered',
    'definition-changed': 'skillhub.mgmt.availabilityDefinitionChanged',
    'read-failed': 'skillhub.mgmt.availabilityReadFailed',
  };
  return { message: text(keys[value.reason] ?? 'skillhub.mgmt.availabilityFallback', t), success: false };
}
export function AvailabilityResult({ value, standalone = false }: { value: SkillAvailability; standalone?: boolean }) {
  const t = useT();
  const messages: Record<SkillAvailability['reason'], [string, string]> = {
    'installation-disabled': [t('skillhub.mgmt.availabilityDisabled'), t('skillhub.mgmt.availabilityDisabledAdvice')],
    observed: [value.association === 'not-associated' ? t('skillhub.mgmt.observedUnassociated') : t('skillhub.mgmt.observedConsistent'), t('skillhub.mgmt.observedAdvice')],
    'host-unavailable': [t('skillhub.mgmt.avrHostUnavailableMessage'), t('skillhub.mgmt.avrHostUnavailableAdvice')],
    'files-missing': [t('skillhub.mgmt.avrFilesMissingMessage'), t('skillhub.mgmt.avrFilesMissingAdvice')],
    'files-unreadable': [t('skillhub.mgmt.avrFilesUnreadableMessage'), t('skillhub.mgmt.avrFilesUnreadableAdvice')],
    'local-changes': [t('skillhub.mgmt.avrLocalChangesMessage'), t('skillhub.mgmt.avrLocalChangesAdvice')],
    'baseline-unverified': [t('skillhub.mgmt.avrBaselineUnverifiedMessage'), t('skillhub.mgmt.avrBaselineUnverifiedAdvice')],
    'definition-unverified': [t('skillhub.mgmt.avrDefinitionUnverifiedMessage'), t('skillhub.mgmt.avrDefinitionUnverifiedAdvice')],
    'snapshot-unavailable': [t('skillhub.mgmt.avrSnapshotUnavailableMessage'), t('skillhub.mgmt.avrSnapshotUnavailableAdvice')],
    'snapshot-incomplete': [t('skillhub.mgmt.avrSnapshotIncompleteMessage'), t('skillhub.mgmt.avrSnapshotIncompleteAdvice')],
    'observation-changed': [t('skillhub.mgmt.avrObservationChangedMessage'), t('skillhub.mgmt.avrObservationChangedAdvice')],
    'not-discovered': [t('skillhub.mgmt.avrNotDiscoveredMessage'), t('skillhub.mgmt.avrNotDiscoveredAdvice')],
    'same-name-winner': [t('skillhub.mgmt.avrSameNameWinnerMessage'), t('skillhub.mgmt.avrSameNameWinnerAdvice')],
    'definition-changed': [t('skillhub.mgmt.avrDefinitionChangedMessage'), t('skillhub.mgmt.avrDefinitionChangedAdvice')],
    'read-failed': [t('skillhub.mgmt.avrReadFailedMessage'), t('skillhub.mgmt.avrReadFailedAdvice')],
  };
  const [message, advice] = messages[value.reason];
  return <div className="astron-sh-management-availability" role="status" aria-label={t('skillhub.mgmt.skillAvailability')}>
    {standalone && <p><strong>{value.installation ? `@${value.installation.namespace}/${value.installation.slug} · v${value.installation.version}` : value.name ?? t('skillhub.mgmt.skillAvailability')}</strong>{value.scope && ` · ${scopeLabel(value.scope, t)}`}</p>}
    {value.installationState === 'disabled' && <p>{t('skillhub.mgmt.availabilityDisabled')}</p>}
    {(value.installationState !== 'disabled' || value.reason !== 'installation-disabled') && <p>{message}</p>}
    {value.installationState === 'disabled' && value.discovery === 'winner' && <p>{t('skillhub.mgmt.availabilityDisabledWinnerNote')}</p>}
    {value.invocation && <p>{t('skillhub.mgmt.userInvocation', { state: value.invocation.userInvocable ? t('skillhub.mgmt.allowed') : t('skillhub.mgmt.disabled') })} · {t('skillhub.mgmt.modelInvocation', { state: value.invocation.modelInvocable ? t('skillhub.mgmt.allowed') : t('skillhub.mgmt.disabled') })}</p>}<small>{advice}</small>
  </div>;
}
function ManagementOperation({ result, services }: { result: Extract<ManagementViewResult, { kind: 'skillhub-operation' }>; services: ManagementViewServices }) {
  const t = useT();
  const original = result.operation;
  const query = useQuery({ queryKey: ['skillhub-management-operation', services.installation.sessionId, original?.context.hostInstanceId, original?.operationId],
    enabled: false, retry: false, queryFn: async () => {
      services.assertCurrent();
      if (!original) return null;
      const value = read(await services.installation.operation(original.operationId, original.context.hostInstanceId), t);
      services.assertCurrent(); return value;
    } });
  const op = query.data === undefined ? original : query.data;
  const verb = op?.kind === 'enable' ? t('skillhub.mgmt.actionEnable') : op?.kind === 'disable' ? t('skillhub.mgmt.actionDisable') : op?.kind === 'upgrade' ? t('skillhub.mgmt.actionUpgrade') : op?.kind === 'uninstall' ? t('skillhub.mgmt.actionUninstall') : t('skillhub.mgmt.actionOperation');
  const needsQuery = !!original && (query.isError || !op || op.phase !== 'completed' || op.warningCount > 0
    || ['incomplete', 'unknown'].includes(op.recovery ?? ''));
  return <div className="astron-sh-management-operation" aria-label={t('skillhub.mgmt.operationQueryResult')}>
    {op ? <><strong>{verb}{op.phase === 'completed' ? t('skillhub.mgmt.phaseCompleted') : op.phase === 'failed' ? t('skillhub.mgmt.phaseNotCompleted') : ['unknown', 'recovery-required'].includes(op.phase) ? t('skillhub.mgmt.phasePendingVerification') : t('skillhub.mgmt.phaseProcessing')}</strong>
      <span>{op.namespace ? `@${op.namespace}/${op.slug}` : op.slug} · v{op.version} · {op.targetLabel}</span>{op.warningCount > 0 && <p role="alert">{t('skillhub.mgmt.hasWarnings')}</p>}
      {op.recovery && ['incomplete', 'unknown'].includes(op.recovery) && <small>{t('skillhub.mgmt.recoveryStatePending')}</small>}</> : <p role="alert">{t('skillhub.mgmt.cannotReadOperation')}</p>}
    {query.isError && <p role="alert">{t('skillhub.mgmt.queryFailedRetry')}</p>}
    {needsQuery && <Button size="sm" variant="ghost" disabled={query.isFetching} onClick={() => void query.refetch()}>{query.isFetching ? t('skillhub.mgmt.querying') : t('skillhub.mgmt.queryOriginalOperation')}</Button>}
  </div>;
}
/** Input is already scoped to one verified Registry revision; no target is merged away. */
export function groupManagementItems(items: Item[]): Item[][] {
  const groups = new Map<string, Item[]>();
  for (const item of items) {
    const key = JSON.stringify([item.registry, item.namespace, item.slug]);
    const group = groups.get(key);
    if (group) group.push(item); else groups.set(key, [item]);
  }
  return [...groups.values()];
}
export function managementTargetLabel(items: Item[], item: Item, t?: Translate): string {
  const siblings = items.filter(candidate => candidate.scope === item.scope);
  return text(item.scope === 'user' ? 'skillhub.mgmt.currentUser' : 'skillhub.mgmt.currentProject', t) + (siblings.length > 1 ? ` ${siblings.findIndex(candidate => candidate.itemKey === item.itemKey) + 1}` : '');
}
function InstalledList({ list, revision, services, refreshed = false }: { list: InstalledSkillList; revision: string; services: ManagementViewServices; refreshed?: boolean }) {
  const t = useT();
  const [limit, setLimit] = useState(6);
  const groups = groupManagementItems(list.items);
  return <><header className="astron-sh-conversation-heading"><h3>{t('skillhub.mgmt.skillsCount', { count: String(groups.length) })} · {t('skillhub.mgmt.installationsCount', { count: String(list.items.length) })}</h3><span>{t('skillhub.mgmt.managedInstallations')}{refreshed ? t('skillhub.mgmt.refreshedSuffix') : ''}</span></header>
    {(!list.complete || list.unavailable.length > 0) && <p role="alert">{t('skillhub.mgmt.partialLocationsUnavailable')}{list.unavailable.map(scope => scopeLabel(scope, t)).join(t('skillhub.mgmt.listSeparator'))}{list.unavailable.length > 0 ? t('skillhub.mgmt.stateUnknown') : ''}</p>}
    {!list.items.length && <p>{list.complete && !list.unavailable.length ? t('skillhub.mgmt.noManagedInstallations') : t('skillhub.mgmt.noInstallationRecords')}</p>}
    <div className="astron-sh-management-list" data-single={groups.length === 1}>{groups.slice(0, limit).map(items => <ManagementGroup key={JSON.stringify([items[0]!.registry, items[0]!.namespace, items[0]!.slug])} items={items} revision={revision} services={services} verified={list.complete && !list.unavailable.length} />)}</div>
    {groups.length > limit && <Button size="sm" variant="ghost" onClick={() => setLimit(value => value + 6)}>{t('skillhub.mgmt.viewMore')}</Button>}
    {(!list.complete || list.unavailable.length > 0) && <RefreshInstalled />}
  </>;
}
/** Refresh is allowed only after accepted success, using a stable Host location identity. */
export async function refreshManagementLocation(services: ManagementViewServices, revision: string, item: Item, t?: Translate): Promise<InstalledSkillList> {
  services.assertCurrent();
  const current = await services.refreshInstalled(new AbortController().signal);
  services.assertCurrent();
  if (current.sourceRevision !== revision || !item.locationKey || !current.list.complete || current.list.unavailable.includes(item.scope)
    || current.list.items.filter(candidate => candidate.locationKey === item.locationKey).length !== 1) throw new ManagementRequestError('skillhub/context-stale', text('skillhub.mgmt.managementRequestNotConfirmed', t));
  return current.list;
}
function ManagementGroup({ items, revision, services, verified }: { items: Item[]; revision: string; services: ManagementViewServices; verified: boolean }) {
  const t = useT();
  const identity = items[0]!;
  return <article className="astron-sh-management-group" aria-label={`${identity.namespace}/${identity.slug}`}>
    <div className="astron-sh-management-name"><strong>{identity.slug}</strong><span>@{identity.namespace}</span>{identity.sourceKind === 'local-import' ? <span>{t('skillhub.mgmt.localImport')}</span> : identity.currentSource === false && <span title={identity.registry}>{t('skillhub.mgmt.otherSource')}</span>}</div>
    <span>{skillInstallationSummary(items, t)}</span>
    <SkillPrimaryActions items={items} revision={revision} verified={verified} summaryVisible select={services.selectSkillUse} useSkill={services.installation.skillUse} onManage={services.installation.manageInstalled ? () => services.installation.manageInstalled!(revision, identity) : undefined} />
  </article>;
}

/** Read-only position inventory rendered directly in a skill detail, never a management modal. */
export function InstallationManagement({ identity, revision, services, useSkill, onInstall, onUsed, updateChecks, primaryAction }: {
  primaryAction?: ReactNode; updateChecks?: Record<string, InstalledUpdateCheck>; identity: Pick<Item, 'registry' | 'namespace' | 'slug'>; revision: string; services: ManagementViewServices; onInstall?(): void; onUsed?(): void; useSkill?: SkillUseServices;
}) {
  const t = useT();
  const [receipt, setReceipt] = useState<ConversationManagementResult>();
  const [container, setContainer] = useState<HTMLElement | null>(null);
  const scoped = useMemo(() => useSkill ? { ...services, installation: { ...services.installation, skillUse: useSkill } } : services, [services, useSkill]);
  const query = useQuery({ queryKey: ['skillhub-installed', services.installation.sessionId, revision, 'management-locations', identity.registry, identity.namespace, identity.slug],
    gcTime: 0, retry: false, refetchOnWindowFocus: false, refetchOnReconnect: false, queryFn: async ({ signal }) => {
      services.assertCurrent();
      const list = read(await services.installation.installed(revision, signal), t);
      services.assertCurrent(); signal.throwIfAborted(); return list;
    } });
  return <section ref={setContainer} className="skillhub-controls astron-sh-install-management" aria-label={t('skillhub.mgmt.installationManagement')}><NativeControlStyles /><ConversationStyles />
    <ManagementNoticeBoundary container={container} key={`${revision}:${identity.namespace}/${identity.slug}:${services.installation.sessionId}`}><header className="astron-sh-management-heading"><h3>{t('skillhub.mgmt.installationManagement')}</h3>{primaryAction}</header>
    {query.isPending ? <p role="status">{t('skillhub.mgmt.readingInstallationLocations')}</p> : query.isError ? <p role="alert">{t('skillhub.mgmt.installationRecordsUnavailable')}<Button size="sm" variant="ghost" onClick={() => void query.refetch()}>{t('skillhub.mgmt.reread')}</Button></p> : <>
      {(!query.data.complete || query.data.unavailable.length > 0) && <p role="alert">{t('skillhub.mgmt.partialLocationsIncomplete')}</p>}
      <ManagementLocations items={query.data.items.filter(item => (identity.registry ? item.registry === identity.registry : item.currentSource !== false) && item.namespace === identity.namespace && item.slug === identity.slug)} revision={revision} services={scoped} updateChecks={updateChecks} onUsed={onUsed} onManagement={setReceipt} />
    </>}
    {onInstall && <Button size="sm" variant="outline" onClick={onInstall}>{t('skillhub.mgmt.installOtherLocation')}</Button>}
    {receipt && container && <Dialog open onOpenChange={open => { if (!open) setReceipt(undefined); }}><DialogContent container={container}>
      <DialogTitle>{receipt.action === 'enable' ? t('skillhub.mgmt.enableSkill') : receipt.action === 'disable' ? t('skillhub.mgmt.disableSkill') : receipt.action === 'upgrade' ? t('skillhub.mgmt.updateSkill') : t('skillhub.mgmt.uninstallSkill')}</DialogTitle>
      <DialogDescription className="astron-sh-sr-only">{t('skillhub.mgmt.verifyLocationBeforeConfirm')}</DialogDescription>
      <Button size="icon" variant="ghost" className="astron-sh-confirm-close" aria-label={t('skillhub.mgmt.closeOperationConfirmation')} onClick={() => setReceipt(undefined)}>×</Button>
      <ManagementConfirmation key={receipt.confirmationRef ?? receipt.operation?.operationId ?? receipt.item.itemKey} initial={receipt} services={scoped} presentation="dialog" onCancelled={() => setReceipt(undefined)} />
    </DialogContent></Dialog>}
  </ManagementNoticeBoundary></section>;
}
export function ManagementLocations({ items, revision, services, onUsed, onManagement, updateChecks }: {
  items: Item[]; updateChecks?: Record<string, InstalledUpdateCheck>; revision: string; services: ManagementViewServices; onUsed?(): void; onManagement?(result: ConversationManagementResult): void;
}) {
  const t = useT();
  return <>{!items.length && <p role="status">{t('skillhub.mgmt.noInstallationRecordsForSkill')}</p>}{items.map(item => {
    const siblings = items.filter(candidate => candidate.scope === item.scope);
    const label = (item.scope === 'user' ? t('skillhub.mgmt.allProjects') : t('skillhub.mgmt.thisProjectOnly'))
      + (siblings.length > 1 ? ` ${siblings.findIndex(candidate => candidate.itemKey === item.itemKey) + 1}` : '');
    return <section key={item.locationKey ?? item.itemKey} className="astron-sh-management-location-row" aria-label={`${label}${item.sourceKind === 'local-import' ? '' : ` v${item.version}`}`}>
      <ManagementRow key={item.itemKey} item={item} revision={revision} services={services} initialCheck={updateChecks?.[item.itemKey]} grouped targetLabel={label} expanded onUsed={onUsed} onManagement={onManagement} />
    </section>;
  })}</>;
}
const RefreshContext = createContext<{ pending: boolean; failed: boolean; refresh(): void } | undefined>(undefined);
/** A refresh replaces the tool body; it never nests current records under a historical installation. */
function ManagementRefreshBoundary({ services, previousRevision, children }: { services: ManagementViewServices; previousRevision?: string; children: ReactNode }) {
  const t = useT();
  const id = useId();
  const query = useQuery({ queryKey: ['skillhub-installed', services.installation.sessionId, 'management-refresh', id],
    enabled: false, retry: false, queryFn: async ({ signal }) => { services.assertCurrent(); const value = await services.refreshInstalled(signal); services.assertCurrent(); return value; } });
  const state = { pending: query.isFetching, failed: query.isError, refresh: () => { void query.refetch(); } };
  return <RefreshContext.Provider value={state}>{query.data ? <section aria-label={t('skillhub.mgmt.refreshedInstallationRecords')}>
    {previousRevision && previousRevision !== query.data.sourceRevision && <p role="status">{t('skillhub.mgmt.sourceChangedRecordsReread')}</p>}
    {query.isError ? <RefreshInstalled /> : <fieldset disabled={query.isFetching} style={{ border: 0, padding: 0, margin: 0, minWidth: 0 }}>
      <InstalledList key={query.dataUpdatedAt} list={query.data.list} revision={query.data.sourceRevision} services={services} refreshed />
    </fieldset>}
  </section> : children}</RefreshContext.Provider>;
}
function RefreshInstalled() {
  const t = useT();
  const state = useContext(RefreshContext);
  if (!state) return null;
  return <div className="astron-sh-management-refresh"><Button size="sm" variant="outline" disabled={state.pending} onClick={state.refresh}>{state.pending ? t('skillhub.mgmt.requerying') : t('skillhub.mgmt.requery')}</Button>
    {state.failed && <p role="alert">{t('skillhub.mgmt.readFailedRetry')}</p>}
  </div>;
}
function Identity({ item, compact = false, targetLabel }: { item: Item; compact?: boolean; targetLabel?: string }) {
  const t = useT();
  return <div className="astron-sh-management-identity"><strong>@{item.namespace}/{item.slug}</strong>{!compact && <span>{item.sourceKind === 'local-import' ? t('skillhub.mgmt.localSkill') : `v${item.version}`}</span>}<span className="astron-sh-management-location">{targetLabel ?? scopeLabel(item.scope, t)}</span></div>;
}
function ManagementRow({ item, revision, services, initialCheck, checkOnly = false, grouped = false, expanded = false, targetLabel, onPendingMutation, onManagement, onUsed }: {
  item: Item; revision: string; services: ManagementViewServices; initialCheck?: InstalledUpdateCheck; checkOnly?: boolean; grouped?: boolean; expanded?: boolean; targetLabel?: string;
  onUsed?(): void; onPendingMutation?(pending: boolean): void; onManagement?(result: ConversationManagementResult): void;
}) {
  const t = useT();
  const [check, setCheck] = useState(initialCheck);
  const notify = useManagementNotice();
  const noticeTitle = `${targetLabel ?? scopeLabel(item.scope, t)} · ${item.sourceKind === 'local-import' ? t('skillhub.mgmt.localSkill') : `v${item.version}`}`;
  const availabilityId = useId();
  const availability = useQuery({ queryKey: ['skillhub-availability', services.installation.sessionId, revision, item.itemKey, availabilityId],
    enabled: false, retry: false, gcTime: 0, queryFn: async ({ signal }) => {
      await verifyManagementReference(services, revision, item.itemKey, signal, t);
      if (!services.availability) throw new Error('Availability service unavailable');
      const value = read(await services.availability(revision, item.itemKey, signal), t);
      services.assertCurrent(); signal.throwIfAborted(); return value;
    } });

  useEffect(() => {
    if (!expanded || !notify) return;
    if (availability.isFetching) { notify(undefined); return; }
    if (availability.isError) notify({ title: noticeTitle, content: <p>{stale(availability.error) ? t('skillhub.mgmt.recordsChangedRequery') : t('skillhub.mgmt.availabilityUnverifiableRetry')}</p> });
    else if (availability.data) { const summary = availabilityNotice(availability.data, t); notify({ title: noticeTitle, success: summary.success, content: <p>{summary.message}</p> }); }
  }, [expanded, notify, noticeTitle, availability.dataUpdatedAt, availability.errorUpdatedAt, availability.isFetching, availability.isError, availability.error, availability.data, t]);
  const changes = services.installation.upgrades?.changes;
  const localChanges = useQuery({ queryKey: ['skillhub-local-summary', services.installation.sessionId, revision, item.itemKey],
    enabled: item.sourceKind !== 'local-import' && expanded && item.state === 'present' && !!changes && !!services.openChanges, retry: false, gcTime: 0,
    queryFn: async ({ signal }) => { services.assertCurrent(); const result = read(await changes!.inspect(revision, item.itemKey, signal), t); services.assertCurrent(); signal.throwIfAborted(); return result; } });
  const exportRequest = useRef<AbortController>();
  const exportBusy = useRef(false);
  const [exporting, setExporting] = useState(false);
  const [exportError, setExportError] = useState('');
  useEffect(() => () => exportRequest.current?.abort(), [revision, item.itemKey]);
  async function exportSelected() {
    if (!services.exportPackage || exportBusy.current) return;
    const controller = new AbortController(); exportRequest.current = controller;
    exportBusy.current = true; setExporting(true); setExportError('');
    try {
      await verifyManagementReference(services, revision, item.itemKey, controller.signal, t);
      const result = read(await services.exportPackage(revision, item.itemKey, controller.signal), t);
      controller.signal.throwIfAborted(); services.assertCurrent();
      packageDownload(result.base64, result.filename, t);
      notify?.({ title: noticeTitle, success: true, content: <p>{t('skillhub.mgmt.packageDownloaded')}</p> });
    } catch (failure) {
      if (!controller.signal.aborted) {
        const message = stale(failure) ? t('skillhub.mgmt.recordsChangedRefreshExport') : t('skillhub.mgmt.exportFailedRetry');
        setExportError(message);
        notify?.({ title: noticeTitle, content: <p>{message}</p> });
      }
    } finally { exportBusy.current = false; if (!controller.signal.aborted) setExporting(false); }
  }
  const [moreOpen, setMoreOpen] = useState(false);
  const [useError, setUseError] = useState('');
  const moreTrigger = useRef<HTMLButtonElement>(null);
  const [pending, setPending] = useState(false);
  const lock = useRef(false);
  const [error, setError] = useState('');
  const [management, setManagement] = useState<ConversationManagementResult>();
  const request = useRef<{ action: string; version: string | null; key: string }>();
  const skillUse = useMemo(() => verifiedManagementUse(services, revision, item.itemKey, setError, t), [services, revision, item.itemKey, t]);
  async function run(action: 'check' | 'upgrade' | 'uninstall' | 'enable' | 'disable') {
    if (lock.current || error) return;
    if (expanded) notify?.(undefined);
    lock.current = true; setPending(true); if (action !== 'check') onPendingMutation?.(true);
    try {
      const signal = new AbortController().signal;
      await verifyManagementReference(services, revision, item.itemKey, signal, t);
      if (action === 'check') {
        const result = read(await services.check(revision, item.itemKey, signal), t); setCheck(result);
        if (expanded && notify && ['current', 'unavailable'].includes(result.state)) notify({ title: noticeTitle, success: result.state === 'current', content: <p>{result.state === 'current' ? t('skillhub.mgmt.alreadyLatestVersion') : t('skillhub.mgmt.updateCheckIncompleteRetry')}</p> });
      }
      else {
        if (action === 'upgrade' && services.openChanges) { services.openChanges(item, true, check?.candidateVersion ?? undefined, revision); return; }
        const version = action === 'upgrade' ? check?.candidateVersion ?? null : null;
        if (!request.current || request.current.action !== action || request.current.version !== version) request.current = { action, version, key: crypto.randomUUID() };
        const result = read(await services.begin(revision, item.itemKey, action, version, request.current.key, signal), t);
        if (result.status === 'cancelled') { request.current = undefined; return; }
        if (onManagement) onManagement(result); else setManagement(result);
      }
    } catch (failure) { if (action === 'check' && expanded && notify && !stale(failure)) notify({ title: noticeTitle, content: <p>{t('skillhub.mgmt.updateCheckIncompleteRetry')}</p> }); else setError(failureMessage(failure, t)); }
    finally { lock.current = false; setPending(false); if (action !== 'check') onPendingMutation?.(false); }
  }
  if (management) return <ManagementConfirmation initial={management} services={services} onCancelled={() => { request.current = undefined; setManagement(undefined); }} />;
  return <article className={checkOnly ? 'astron-sh-management-check' : 'astron-sh-management-row'} aria-label={checkOnly ? t('skillhub.mgmt.updateCheck') : undefined}
    onBlur={event => { if (!expanded && !event.currentTarget.contains(event.relatedTarget as Node | null)) setMoreOpen(false); }}
    onKeyDown={event => { if (!expanded && event.key === 'Escape' && moreOpen) { event.preventDefault(); setMoreOpen(false); moreTrigger.current?.focus(); } }}>
    {expanded && <header className="astron-sh-position-heading"><div className="astron-sh-position-summary"><div className="astron-sh-position-title"><h4>{targetLabel ?? scopeLabel(item.scope, t)}</h4><Badge variant={item.state !== 'present' ? 'warning' : item.installationState === 'disabled' ? 'neutral' : 'info'}>{item.state === 'present' ? item.installationState === 'disabled' ? t('skillhub.mgmt.installedDisabled') : t('skillhub.mgmt.installedEnabled') : t('skillhub.mgmt.installationPendingVerification')}</Badge></div>{item.sourceKind !== 'local-import' && <span className="astron-sh-position-version">v{item.version}</span>}</div>
        {expanded && !checkOnly && <UseSkillButton services={skillUse} revision={revision} itemKey={item.itemKey} onUsed={onUsed} onHandoff={onUsed} onError={setUseError} renderAction={useAction => (
          <DropdownMenu.Root modal={false} open={moreOpen} onOpenChange={setMoreOpen}>
            <DropdownMenu.Trigger asChild><Button ref={moreTrigger} size="sm" variant="ghost" aria-label={t('skillhub.mgmt.manageScope', { scope: targetLabel ?? scopeLabel(item.scope, t) })} disabled={pending || exporting}>{t('skillhub.mgmt.manage')}<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true"><path d="m6 9 6 6 6-6" /></svg></Button></DropdownMenu.Trigger>
            <DropdownMenu.Portal container={moreTrigger.current?.closest('dialog') ?? undefined}>
              <DropdownMenu.Content className="skillhub-controls astron-sh-position-menu" align="end" sideOffset={4} collisionPadding={8}>
                {item.state === 'present' && item.installationState !== 'disabled' && <DropdownMenu.Item disabled={useAction.disabled} onSelect={useAction.run}>{t('skillhub.mgmt.useThisLocation')}</DropdownMenu.Item>}
                {services.openChanges && item.sourceKind !== 'local-import' && item.state === 'present' && <DropdownMenu.Item onSelect={() => services.openChanges!(item, false, undefined, revision)}>{t('skillhub.mgmt.viewLocalChanges')}</DropdownMenu.Item>}
                {services.exportPackage && item.state === 'present' && <DropdownMenu.Item disabled={exporting || pending} onSelect={() => { void exportSelected(); }}>{t('skillhub.mgmt.exportPackage')}</DropdownMenu.Item>}
                {services.availability && <DropdownMenu.Item disabled={availability.isFetching} onSelect={() => { void availability.refetch(); }}>{t('skillhub.mgmt.checkAvailability')}</DropdownMenu.Item>}
                {item.currentSource !== false && item.state === 'present' && <DropdownMenu.Item onSelect={() => { void run('check'); }}>{t('skillhub.mgmt.checkForUpdates')}</DropdownMenu.Item>}
                {item.state === 'present' && <DropdownMenu.Item onSelect={() => { void run(item.installationState === 'disabled' ? 'enable' : 'disable'); }}>{item.installationState === 'disabled' ? t('skillhub.mgmt.actionEnable') : t('skillhub.mgmt.actionDisable')}</DropdownMenu.Item>}
                {item.state === 'present' && <DropdownMenu.Item onSelect={() => { void run('uninstall'); }}>{t('skillhub.mgmt.actionUninstall')}</DropdownMenu.Item>}
              </DropdownMenu.Content>
            </DropdownMenu.Portal>
          </DropdownMenu.Root>
        )} />}
    </header>}
    {item.sourceKind !== 'local-import' && expanded && changes && services.openChanges && item.state === 'present' && <div className="astron-sh-local-state">
      {localChanges.data?.status === 'ready' && localChanges.data.changes.length > 0 && <Button size="sm" variant="ghost" className="astron-sh-local-state-trigger" onClick={() => services.openChanges!(item, false, undefined, revision)}><Badge variant="warning">{t('skillhub.mgmt.localChangesCount', { count: String(localChanges.data.changes.length) })}</Badge></Button>}
      {(localChanges.isError || localChanges.data?.status === 'blocked') && <span className="astron-sh-local-state-unknown">{t('skillhub.mgmt.localStateUnconfirmed')} <Button size="sm" variant="ghost" aria-label={t('skillhub.mgmt.recheckLocalChanges', { scope: targetLabel ?? scopeLabel(item.scope, t) })} disabled={localChanges.isFetching} onClick={() => void localChanges.refetch()}>{t('skillhub.mgmt.retry')}</Button></span>}
    </div>}
    {!expanded && (grouped ? <span className="astron-sh-management-version">{targetLabel && `${targetLabel} · `}{check?.state !== 'upgradable' && (item.sourceKind === 'local-import' ? t('skillhub.mgmt.localSkill') : `v${item.version}`)}</span> : <Identity item={item} compact={checkOnly && check?.state === 'upgradable'} />)}
    {error ? <><p role="alert">{error}</p><RefreshInstalled /></> : <>
      {!expanded && item.installationState === 'disabled' && <span role="status">{t('skillhub.mgmt.installedDisabled')}</span>}
      {item.state !== 'present' && <p role="alert">{item.state === 'missing' ? t('skillhub.mgmt.installationFilesMissing') : t('skillhub.mgmt.installationRecordPendingVerification')}</p>}
      {check && (!expanded || !notify || ['upgradable', 'blocked'].includes(check.state)) && <p role={check.state === 'unavailable' || check.state === 'blocked' ? 'alert' : 'status'}>{check.state === 'upgradable' ? `v${check.currentVersion} → v${check.candidateVersion}` : check.state === 'current' ? t('skillhub.mgmt.alreadyLatestVersion') : check.state === 'unavailable' ? t('skillhub.mgmt.updateCheckIncompleteRetry') : managementReason(check.reason, t)}</p>}
      {checkOnly && check?.state === 'blocked' && ['local-record-unverified', 'record-changed', 'metadata-invalid'].includes(check.reason) && <RefreshInstalled />}
      {!checkOnly && item.state !== 'present' && item.state !== 'missing' && <RefreshInstalled />}
      <div className="astron-sh-management-actions">
        {check?.state === 'upgradable' && <Button size="sm" variant={expanded ? 'outline' : 'default'} disabled={pending} onClick={() => void run('upgrade')}>{t('skillhub.mgmt.actionUpgrade')}</Button>}
        {!expanded && check?.state === 'unavailable' && <Button size="sm" variant="ghost" disabled={pending} onClick={() => void run('check')}>{pending ? t('skillhub.mgmt.checking') : t('skillhub.mgmt.retryCheck')}</Button>}
        {!expanded && !checkOnly && item.state === 'present' && item.installationState === 'disabled' && <Button size="sm" disabled={pending} onClick={() => void run('enable')}>{t('skillhub.mgmt.actionEnable')}</Button>}
        {!expanded && !checkOnly && !check && item.state === 'present' && item.installationState !== 'disabled' && <UseSkillButton services={skillUse} revision={revision} itemKey={item.itemKey} onUsed={onUsed} onHandoff={onUsed} label={expanded ? t('skillhub.mgmt.useThisLocation') : t('skillhub.mgmt.useThisSkill')} onError={setUseError} />}
        {!expanded && !checkOnly && (services.availability || item.state === 'present') && <Button ref={moreTrigger} size="sm" variant="ghost" className="astron-sh-management-more-trigger" aria-label={t('skillhub.mgmt.moreActions')} aria-expanded={moreOpen} disabled={pending} onClick={() => setMoreOpen(value => !value)}>···</Button>}
        {!checkOnly && item.state === 'missing' && <Button size="sm" disabled={pending} onClick={() => void run('uninstall')}>{t('skillhub.mgmt.cleanUpRecord')}</Button>}
      </div>
      {!notify && exportError && <p role="alert">{exportError}</p>}
      {useError && <p className="astron-sh-management-use-error" role="alert">{useError}</p>}
      {(!expanded || !notify || (availability.isError && stale(availability.error))) && (availability.isFetching ? <p role="status">{t('skillhub.mgmt.checkingAvailability')}</p> : availability.isError ? <><p role="alert">{stale(availability.error) ? t('skillhub.mgmt.recordsChangedRequery') : t('skillhub.mgmt.availabilityUnverifiable')}</p>{stale(availability.error) && <RefreshInstalled />}</> : availability.data && <AvailabilityResult value={availability.data} />)}
      {!expanded && moreOpen && <div className="astron-sh-management-more-content" aria-label={t('skillhub.mgmt.skillActions')}>
        {services.availability && <Button size="sm" variant="ghost" disabled={pending || availability.isFetching} onClick={() => { setMoreOpen(false); if (!availability.isFetching) void availability.refetch(); }}>{t('skillhub.mgmt.checkAvailability')}</Button>}
        {item.currentSource !== false && !check && item.state === 'present' && <Button size="sm" variant="ghost" disabled={pending} onClick={() => { setMoreOpen(false); void run('check'); }}>{t('skillhub.mgmt.checkForUpdates')}</Button>}
        {item.state === 'present' && item.installationState !== 'disabled' && <Button size="sm" variant="ghost" disabled={pending} onClick={() => { setMoreOpen(false); void run('disable'); }}>{t('skillhub.mgmt.actionDisable')}</Button>}
        {item.state === 'present' && <Button size="sm" variant="ghost" disabled={pending} onClick={() => { setMoreOpen(false); void run('uninstall'); }}>{t('skillhub.mgmt.actionUninstall')}</Button>}
      </div>}
    </>}
  </article>;
}
export function ManagementConfirmation({ initial, services, onCancelled, onCompleted, targetLabel, presentation = 'card', title }: { presentation?: 'card' | 'dialog'; title?: string; initial: ManagementReceipt; services: ManagementViewServices; onCancelled?(): void; onCompleted?(): void; targetLabel?: string }) {
  const t = useT();
  const [result, setResult] = useState(initial);
  const [pending, setPending] = useState(false);
  const lock = useRef(false);
  const [error, setError] = useState('');
  const [expired, setExpired] = useState(false);
  const decision = useRef(false);
  const operation = useInstallationOperation(services.installation, result.operation?.context.hostInstanceId ?? '', result.status === 'accepted' ? result.operation?.operationId : undefined);
  async function confirm(confirmed: boolean) {
    if (!result.confirmationRef || lock.current || expired) return;
    if (confirmed && result.action === 'upgrade' && services.openChanges) { services.openChanges(result.item, true, result.candidateVersion ?? undefined, result.sourceRevision); return; }
    lock.current = true; decision.current = confirmed; setPending(true); setError('');
    try { services.assertCurrent(); const next = read(await services.confirm(result.confirmationRef, confirmed, new AbortController().signal), t); setResult(next); if (next.status === 'cancelled') onCancelled?.(); }
    catch (failure) { setExpired(stale(failure)); setError(stale(failure) ? failureMessage(failure, t) : t('skillhub.mgmt.confirmResultUnavailable')); }
    finally { lock.current = false; setPending(false); }
  }
  const toggle = result.action === 'enable' || result.action === 'disable';
  const verb = result.action === 'enable' ? t('skillhub.mgmt.actionEnable') : result.action === 'disable' ? t('skillhub.mgmt.actionDisable') : result.action === 'upgrade' ? t('skillhub.mgmt.actionUpgrade') : result.item.state === 'missing' ? t('skillhub.mgmt.cleanUpRecord') : t('skillhub.mgmt.actionUninstall');
  const completed = operation.data?.phase === 'completed';
  useEffect(() => { if (completed && toggle && operation.data?.warningCount === 0 && !operation.data.resultDetails?.warnings.length && !['incomplete', 'unknown'].includes(operation.data.recovery)) onCompleted?.(); }, [completed, toggle, onCompleted, operation.data]);
  const warned = (operation.data?.warningCount ?? 0) > 0 || !!operation.data?.resultDetails?.warnings.length;
  const recoveryPending = !!operation.data && ['incomplete', 'unknown'].includes(operation.data.recovery);
  return <article className={`astron-sh-management-receipt ${completed ? 'is-complete' : ''}`} aria-label={t('skillhub.mgmt.verbSkill', { verb })}>{presentation === 'dialog' && toggle ? <div className="astron-sh-toggle-identity"><strong>{title || result.item.slug}</strong><span>@{result.item.namespace}/{result.item.slug} · {result.item.sourceKind === 'local-import' ? t('skillhub.mgmt.localSkill') : `v${result.item.version}`}</span><span className="astron-sh-toggle-scope">{result.item.scope === 'user' ? t('skillhub.mgmt.allProjectsCurrentUser') : t('skillhub.mgmt.thisProjectOnly')}</span></div> : <Identity item={result.item} compact targetLabel={targetLabel} />}
    {!(presentation === 'dialog' && toggle) && <p className="astron-sh-management-version">{result.item.sourceKind === 'local-import' ? t('skillhub.mgmt.localSkill') : `v${result.item.version}`}{result.action === 'upgrade' && result.candidateVersion ? ` → v${result.candidateVersion}` : ''}</p>}
    {expired ? <><p role="alert">{error}</p><RefreshInstalled /></> : <>
      {toggle && result.status === 'awaiting-confirmation' && <p>{result.action === 'disable' ? t('skillhub.mgmt.disablePositionNote') : t('skillhub.mgmt.enablePositionNote')}</p>}
      {result.status === 'awaiting-confirmation' && (error ? <><p role="alert">{error}</p><Button size="sm" disabled={pending} onClick={() => void confirm(decision.current)}>{t('skillhub.mgmt.retryOriginalRequest')}</Button></> : <>{!(presentation === 'dialog' && toggle) && <p>{t('skillhub.mgmt.confirmVerbInstallation', { verb })}{result.item.scope === 'user' ? t('skillhub.mgmt.affectsMultipleProjects') : t('skillhub.mgmt.affectsCurrentProjectOnly')}</p>}
        <div className={presentation === 'dialog' ? 'astron-sh-dialog-actions' : 'astron-sh-management-actions'}><Button size="sm" disabled={pending} onClick={() => void confirm(false)}>{t('skillhub.mgmt.cancel')}</Button><Button size="sm" variant={result.action === 'uninstall' ? 'destructive' : 'default'} disabled={pending || !result.confirmationRef} onClick={() => void confirm(true)}>{pending ? t('skillhub.mgmt.processingEllipsis') : result.action === 'upgrade' && services.openChanges ? t('skillhub.mgmt.viewChangesAndUpdate') : t('skillhub.mgmt.confirmVerb', { verb })}</Button></div></>)}
      {result.status === 'cancelled' && <><p role="status">{t('skillhub.mgmt.cancelledNoAction', { verb })}</p></>}
      {result.status === 'blocked' && <><p role="alert">{managementReason(result.reason, t)}</p>{['record-changed', 'local-record-unverified', 'metadata-invalid'].includes(result.reason) && <RefreshInstalled />}</>}
      {result.status === 'accepted' && <div aria-live="polite">
        {operation.isError || operation.data === null ? <p role="alert">{t('skillhub.mgmt.operationStatusUnconfirmedRetry')}</p>
          : completed ? <p role="status">{t('skillhub.mgmt.verbCompleted', { verb })}{warned ? t('skillhub.mgmt.warnedSuffix') : t('skillhub.mgmt.sentenceEnd')}</p>
            : operation.data?.phase === 'failed' ? <p role="alert">{t('skillhub.mgmt.verbNotCompleted', { verb })}</p>
              : operation.data && ['unknown', 'recovery-required'].includes(operation.data.phase) ? <p role="alert">{t('skillhub.mgmt.resultPendingVerification')}</p> : <p role="status">{t('skillhub.mgmt.verbInProgress', { verb })}</p>}
        {recoveryPending && <p role="alert">{t('skillhub.mgmt.recoveryStatePendingFull')}</p>}
        {(warned || recoveryPending || operation.isError || operation.data === null || (!!operation.data && ['failed', 'unknown', 'recovery-required'].includes(operation.data.phase))) && <Button size="sm" variant="ghost" disabled={operation.isFetching} onClick={() => void operation.refetch()}>{t('skillhub.mgmt.queryOperationStatus')}</Button>}
      </div>}
    </>}
  </article>;
}
function ManagementStyles() {
  return <style>{`
.skillhub-controls .astron-sh-management-view{width:100%;max-width:380px;box-sizing:border-box;padding:10px 12px;border:0;border-radius:6px;background:var(--astron-sh-soft);font-size:13px;line-height:20px}
.skillhub-controls .astron-sh-management-view .astron-sh-conversation-heading{margin:0 0 4px;gap:8px}
.skillhub-controls .astron-sh-management-view .astron-sh-conversation-heading h3{font-size:12px;font-weight:500;color:var(--astron-sh-muted)}
.skillhub-controls .astron-sh-management-view .astron-sh-conversation-heading>span{font-size:11px}
.skillhub-controls .astron-sh-management-view p{margin:0;font-size:12px;line-height:20px}
.skillhub-controls .astron-sh-management-view:has(.astron-sh-management-list){max-width:720px;padding:0;background:transparent}
.skillhub-controls .astron-sh-management-view:has(.astron-sh-management-list[data-single=true]){max-width:380px}
.skillhub-controls .astron-sh-management-list{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));align-items:stretch;gap:10px}
.skillhub-controls .astron-sh-management-list>.astron-sh-management-group,.skillhub-controls .astron-sh-management-list>.astron-sh-management-receipt{padding:10px;border:1px solid var(--astron-sh-border);border-radius:7px;background:var(--astron-sh-soft)}
.skillhub-controls .astron-sh-management-row,.skillhub-controls .astron-sh-management-check,.skillhub-controls .astron-sh-management-receipt{display:flex;align-items:center;flex-wrap:wrap;gap:4px 10px;min-width:0;overflow-wrap:anywhere}
.skillhub-controls .astron-sh-management-row{padding:5px 0}
.skillhub-controls .astron-sh-management-row+.astron-sh-management-row{border-top:1px solid var(--astron-sh-border)}
.skillhub-controls .astron-sh-management-identity{display:flex;align-items:baseline;flex-wrap:wrap;gap:2px 8px;min-width:0;overflow-wrap:anywhere}
.skillhub-controls .astron-sh-management-identity strong{font-size:13px;font-weight:600;min-width:0}
.skillhub-controls .astron-sh-management-identity span,.skillhub-controls .astron-sh-management-version{font-size:12px;color:var(--astron-sh-muted)}
.skillhub-controls .astron-sh-management-actions{display:flex;flex-wrap:wrap;align-items:center;gap:4px;margin-left:auto}
.skillhub-controls .astron-sh-management-view .astron-sh-button{min-height:28px;padding:3px 8px;margin:0;font-size:12px;line-height:20px;border-radius:5px}
.skillhub-controls .astron-sh-management-receipt>div[aria-live]{display:flex;align-items:center;flex-wrap:wrap;gap:4px 8px}
.skillhub-controls .astron-sh-management-receipt.is-complete [role=status]{color:var(--astron-sh-accent)}
.skillhub-controls .astron-sh-management-operation{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 10px;font-size:12px;overflow-wrap:anywhere}
.skillhub-controls .astron-sh-management-operation small{color:var(--astron-sh-muted)}
.skillhub-controls .astron-sh-management-refresh{display:flex;align-items:center;flex-wrap:wrap;gap:4px 8px}
.skillhub-controls .astron-sh-management-view .astron-sh-conversation-provenance{margin-top:4px}
.skillhub-controls .astron-sh-management-group{min-width:0;container-type:inline-size;display:grid;grid-template-rows:minmax(20px,auto) auto;align-content:start;gap:4px}
.skillhub-controls .astron-sh-management-name{display:flex;align-items:baseline;flex-wrap:wrap;gap:4px 8px;margin-bottom:0;min-height:20px;overflow-wrap:anywhere}
.skillhub-controls .astron-sh-management-name strong{font-size:13px}.skillhub-controls .astron-sh-management-name span{font-size:11px;color:var(--astron-sh-muted)}
.skillhub-controls .astron-sh-management-targets{display:grid;grid-template-rows:minmax(28px,auto) auto;gap:4px;min-width:0}
.skillhub-controls .astron-sh-management-position{display:flex;align-items:center;min-height:28px;min-width:0;font-size:11px;color:var(--astron-sh-muted)}
.skillhub-controls .astron-sh-management-targets .astron-sh-tabs-list{margin:0;padding:2px;gap:2px;border:1px solid var(--astron-sh-border);border-radius:5px;background:transparent;flex-wrap:wrap}
.skillhub-controls .astron-sh-management-targets .astron-sh-tabs-trigger{min-height:22px;padding:1px 6px;font-size:11px;line-height:20px;border:0;border-radius:3px;color:var(--astron-sh-muted)}
.skillhub-controls .astron-sh-management-targets .astron-sh-tabs-trigger[data-state=active]{background:color-mix(in srgb,var(--astron-sh-fg) 9%,transparent);color:var(--astron-sh-fg);box-shadow:none}
.skillhub-controls .astron-sh-management-target-content{min-width:0;margin:0}
.skillhub-controls .astron-sh-management-target-content>.astron-sh-management-row{padding:0;min-height:28px}
.skillhub-controls .astron-sh-management-view .astron-sh-management-more-trigger{width:28px;min-width:28px;padding:3px 0;border:1px solid var(--astron-sh-border)}
.skillhub-controls .astron-sh-management-more-content{display:flex;justify-content:flex-end;align-items:center;gap:4px;flex-basis:100%;min-width:0;padding-top:3px;border-top:1px solid var(--astron-sh-border)}
.skillhub-controls .astron-sh-management-availability{flex-basis:100%;min-width:0;overflow-wrap:anywhere}
.skillhub-controls .astron-sh-management-use-error{flex-basis:100%;min-width:0;overflow-wrap:anywhere;color:var(--astron-sh-muted)}
.skillhub-controls .astron-sh-management-actions:empty{display:none}
@container(max-width:440px){.skillhub-controls .astron-sh-management-row>.astron-sh-management-identity{flex-basis:100%}.skillhub-controls .astron-sh-management-actions{margin-left:auto}}
`}</style>;
}
