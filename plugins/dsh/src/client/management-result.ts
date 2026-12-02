import { z } from 'zod';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zh } from './locales/mgmt.js';

function msg(key: string, t?: Translate, params?: Record<string, unknown>): string {
  if (t) return t(key, params);
  const template = zh[key] ?? key;
  return params ? template.replace(/\{(\w+)\}/g, (_, name: string) => String(params[name] ?? '')) : template;
}

const text = z.string().min(1).max(2048);
const item = z.object({ itemKey: text, namespace: text, slug: text, version: text,
  sourceKind: z.literal('local-import').optional(), scope: z.enum(['user', 'project']), registry: text.optional(), currentSource: z.boolean().optional(), locationKey: text.optional(), installationState: z.enum(['enabled', 'disabled']).optional(), state: z.enum(['present', 'missing', 'metadata-invalid', 'mismatch', 'unreadable']) });
const base = { schemaVersion: z.literal(1), toolCallId: text, sourceRevision: text, sourceLabel: text };
const installed = z.object({ ...base, kind: z.literal('skillhub-installed'), items: z.array(item),
  complete: z.boolean(), issues: z.array(z.string()), unavailable: z.array(z.enum(['user', 'project'])) });
const check = z.object({ state: z.enum(['upgradable', 'current', 'blocked', 'unavailable']), currentVersion: text,
  candidateVersion: text.nullable(), reason: z.string(), checkedAt: text });
const update = z.object({ ...base, kind: z.literal('skillhub-update-check'), item, check });
const operation = z.object({ operationId: z.uuid(), context: z.object({ hostInstanceId: z.uuid() }) });
const management = z.object({ ...base, kind: z.literal('skillhub-management'), item,
  action: z.enum(['upgrade', 'uninstall', 'enable', 'disable']), status: z.enum(['awaiting-confirmation', 'cancelled', 'blocked', 'accepted']),
  candidateVersion: text.nullable(), reason: z.string(), confirmationRef: text.nullable(), operation: operation.nullable() });
const operationResult = z.object({ schemaVersion: z.literal(1), kind: z.literal('skillhub-operation'), toolCallId: text, operation: operation.extend({ kind: z.string(), namespace: text.optional(), slug: text, version: text, targetLabel: text, phase: z.string(), warningCount: z.number(), discovery: z.enum(['unconfirmed', 'confirmed', 'failed']).optional(), recovery: z.enum(['not-needed', 'restored', 'incomplete', 'unknown']).optional() }).nullable() });
export const availabilitySchema = z.object({ installation: z.object({ namespace: text, slug: text, version: text, scope: z.enum(['user', 'project']) }).optional(), scope: z.enum(['user', 'project']).optional(), checkedAt: text, name: z.string().max(128).regex(/^[a-z0-9]+(?:-[a-z0-9]+)*$/).optional(),
  installationState: z.enum(['enabled', 'disabled']).optional(), association: z.enum(['managed-reference', 'not-associated']), integrity: z.enum(['verified', 'changed', 'missing', 'unknown']),
  discovery: z.enum(['winner', 'shadowed', 'not-discovered', 'unknown']),
  invocation: z.object({ userInvocable: z.boolean(), modelInvocable: z.boolean() }).optional(),
  reason: z.enum(['installation-disabled', 'observed', 'host-unavailable', 'files-missing', 'files-unreadable', 'local-changes', 'baseline-unverified',
    'definition-unverified', 'snapshot-unavailable', 'snapshot-incomplete', 'observation-changed', 'not-discovered', 'same-name-winner', 'definition-changed', 'read-failed']) });
const availability = z.object({ schemaVersion: z.literal(1), kind: z.literal('skillhub-availability'), toolCallId: text, diagnosis: availabilitySchema });
const schema = z.discriminatedUnion('kind', [installed, update, management, operationResult, availability]);
export type ManagementViewResult = z.infer<typeof schema>;
export type ManagementReceipt = z.infer<typeof management>;
/** Transcript metadata is display data, never authority to mutate. Host rechecks every reference. */
export function parseManagementResult(value: unknown, callId: string): ManagementViewResult | undefined {
  const result = schema.safeParse(value);
  if (!result.success || result.data.toolCallId !== callId) return undefined;
  if (result.data.kind === 'skillhub-management' && ((result.data.status === 'awaiting-confirmation' && !result.data.confirmationRef)
    || (result.data.status === 'accepted' && !result.data.operation))) return undefined;
  return result.data;
}
const reasonKeys: Record<string, string> = {
  'already-enabled': 'skillhub.mgmt.reasonAlreadyEnabled',
  'already-disabled': 'skillhub.mgmt.reasonAlreadyDisabled',
  'same-content': 'skillhub.mgmt.reasonSameContent',
  'local-changes': 'skillhub.mgmt.reasonLocalChanges',
  'remote-older': 'skillhub.mgmt.reasonRemoteOlder',
  'unknown-order': 'skillhub.mgmt.reasonUnknownOrder',
  'same-version-content-changed': 'skillhub.mgmt.reasonSameVersionContentChanged',
  'shared-target': 'skillhub.mgmt.reasonSharedTarget',
  'record-changed': 'skillhub.mgmt.reasonRecordChanged',
  'recovery-required': 'skillhub.mgmt.reasonRecoveryRequired',
  'metadata-invalid': 'skillhub.mgmt.reasonMetadataInvalid',
  'other-source': 'skillhub.mgmt.reasonOtherSource',
  'local-record-unverified': 'skillhub.mgmt.reasonLocalRecordUnverified',
  'missing-fingerprint': 'skillhub.mgmt.reasonMissingFingerprint',
};
export function managementReason(reason: string, t?: Translate): string {
  return msg(reasonKeys[reason] ?? 'skillhub.mgmt.reasonDefault', t);
}
