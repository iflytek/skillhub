import type { RemoteResult } from '@deepseek-ai/dsh-typert-protocol';
import type { CatalogContext, InstalledSkillList, NativeOperation } from '../host/types.js';
import type { InstallResult } from './install-result.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zh } from './locales/mgmt.js';

function msg(key: string, t?: Translate): string {
  return t ? t(key) : (zh[key] ?? key);
}

export interface ReceiptReads {
  sessionGeneration: string;
  context(): Promise<RemoteResult<CatalogContext>>;
  operation(id: string, host: string): Promise<RemoteResult<NativeOperation | null>>;
  installed(revision: string, signal: AbortSignal): Promise<RemoteResult<InstalledSkillList>>;
  /** Captures the exact controller-owned Session generation, not just its id. */
  assertCurrent(): void;
}

/** Project identity can change while the controller retains the same AgentContext object. */
export function receiptSessionGuard(current: () => { scope: object | undefined; cwd: string | undefined }, t?: Translate): () => void {
  const captured = current();
  return () => {
    const now = current();
    if (!captured.scope || !captured.cwd || now.scope !== captured.scope || now.cwd !== captured.cwd) {
      throw new Error(msg('skillhub.mgmt.sessionOrProjectChanged', t));
    }
  };
}

function read<T>(response: RemoteResult<T>, t?: Translate): T {
  if (!response.ok) throw new Error(msg('skillhub.mgmt.installRecordUnverifiable', t));
  return response.value;
}

export function matchesReceipt(operation: NativeOperation | null | undefined, result: InstallResult): boolean {
  return !!operation && operation.operationId === result.operationId && operation.kind === 'install'
    && operation.context.hostInstanceId === result.hostInstanceId && operation.namespace === result.namespace
    && operation.slug === result.slug && operation.version === result.version
    && operation.context.sourceIdentity === result.sourceLabel && operation.context.sourceRevision === result.sourceRevision
    && operation.targetLabel === result.targetLabel;
}

/** Durable receipts authorize only a fresh read, never revive expired selections or write references. */
export async function resolveReceiptContext(reads: ReceiptReads, result: InstallResult, signal: AbortSignal, t?: Translate): Promise<CatalogContext> {
  const check = () => { signal.throwIfAborted(); reads.assertCurrent(); };
  check();
  const before = read(await reads.context(), t);
  check();
  if (!before.configured || before.registryUrl !== result.sourceLabel) throw new Error(msg('skillhub.mgmt.sourceChanged', t));
  const operation = read(await reads.operation(result.operationId, result.hostInstanceId), t);
  check();
  if (!matchesReceipt(operation, result) || !(operation!.phase === 'completed'
    || (operation!.phase === 'failed' && ['not-needed', 'restored'].includes(operation!.recovery)))) {
    throw new Error(msg('skillhub.mgmt.installReceiptUnverifiable', t));
  }
  const context = read(await reads.context(), t);
  check();
  if (!context.configured || context.registryUrl !== result.sourceLabel || context.sourceRevision !== before.sourceRevision) throw new Error(msg('skillhub.mgmt.sourceChanged', t));
  return context;
}

export async function readReceiptInventory(reads: ReceiptReads, result: InstallResult, expected: CatalogContext,
  signal: AbortSignal, t?: Translate): Promise<InstalledSkillList> {
  const current = await resolveReceiptContext(reads, result, signal, t);
  if (current.sourceRevision !== expected.sourceRevision) throw new Error(msg('skillhub.mgmt.sourceChangedReverify', t));
  const inventory = read(await reads.installed(current.sourceRevision, signal), t);
  signal.throwIfAborted(); reads.assertCurrent();
  const after = await resolveReceiptContext(reads, result, signal, t);
  signal.throwIfAborted(); reads.assertCurrent();
  if (after.sourceRevision !== current.sourceRevision || after.registryUrl !== current.registryUrl) throw new Error(msg('skillhub.mgmt.sourceChanged', t));
  return inventory;
}
