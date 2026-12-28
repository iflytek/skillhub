import { isAbsolute, join } from 'node:path'
import { SkillHubClient } from '../clients/skillhub-client'
import { canonicalizeExistingPath } from '../platform/paths'
import { installSkill } from '../services/install-service'
import type { InventoryStore } from '../stores/inventory-store'
import type { NativeInstallExecution, NativeRecoveryResult } from './native-contract'
import { reconcileCommittedInstallation, settleUnpreparedInstallationFailure } from './install-recovery'
import type { OperationStore } from './operation-store'
import { createInstallTransactionObserver } from './transaction-journal'
import { confirmExistingNativeInstall } from './native-installed'

/** Claim an accepted operation exactly once before performing network or target writes. */
export async function executeNativeInstall(operations: OperationStore, inventory: InventoryStore, request: NativeInstallExecution & { archive?: Uint8Array }): Promise<NativeRecoveryResult> {
  request = { ...request }
  const record = await operations.get(request.operationId, request.ownerId)
  if (!record || record.operation.kind !== 'install' || record.operation.status.phase !== 'accepted') throw new Error('Installation is not owned and accepted')
  const operation = record.operation
  // Accepted operations have not started any filesystem work. Rejecting their execution before
  // mutation must close them so a pre-F1 or mismatched request cannot leave a permanent pending op.
  const rejectAccepted = async (message: string): Promise<never> => {
    try {
      const latest = await operations.get(record.operationId, record.ownerId)
      if (latest?.operation.status.phase === 'accepted') {
        await operations.update(latest.operationId, latest.ownerId, latest.revision, {
          ...latest.operation.status, phase: 'failed', files: 'failed', recovery: 'not-needed'
        })
      }
    } catch (closeError) {
      throw new Error(`${message} The accepted operation could not be closed automatically (${closeError instanceof Error ? closeError.message : String(closeError)}); recover it before retrying.`)
    }
    throw new Error(message)
  }
  if (!isAbsolute(request.root)) {
    return rejectAccepted('Accepted installation root is not an absolute path; the accepted operation was closed. Retry with a supported installation request.')
  }
  if (!/^[a-zA-Z0-9][a-zA-Z0-9._-]*$/.test(request.slug)) {
    return rejectAccepted('Accepted installation uses a slug outside the supported local ASCII lifecycle; the accepted operation was closed. Retry with an ASCII kebab-case SKILL.md name (metadata.display-name can carry the display name).')
  }
  if (operation.context.sourceIdentity !== request.registry || operation.namespace !== request.namespace
    || operation.slug !== request.slug || operation.version !== request.version
    || !request.fingerprint || !Number.isInteger(request.versionId) || request.versionId <= 0) {
    return rejectAccepted('Installation request no longer matches its accepted snapshot; the accepted operation was closed. Retry with a current installation request.')
  }
  const root = request.root
  const target = join(root, request.slug)
  if (operation.targetPaths?.length !== 1 || operation.targetPaths[0] !== target) {
    return rejectAccepted('Installation target no longer matches its accepted snapshot; the accepted operation was closed. Retry with a current installation request.')
  }
  // Revision CAS arbitrates two runtime instances, including simultaneous retries.
  await operations.update(record.operationId, record.ownerId, record.revision, { ...operation.status, phase: 'staging' })
  let coreStarted = false
  try {
    if (await canonicalizeExistingPath(root) !== root) throw new Error('Installation target changed')
    await request.authorize([root, target], 'staging')
    const existing = request.registry === 'local:import' ? undefined : await confirmExistingNativeInstall(operations, inventory, request)
    if (existing) return existing
    const client = new SkillHubClient(request.registry)
    const imported = request.registry === 'local:import'
    if (imported !== !!request.archive || imported && (request.namespace !== 'local' || request.version !== 'local')) throw new Error('Invalid local package source')
    const resolved = imported ? { namespace: request.namespace, slug: request.slug, version: request.version, versionId: 1, fingerprint: request.fingerprint, downloadUrl: '' } : await client.resolve(request.namespace, request.slug, request.version)
    if (resolved.namespace !== request.namespace || resolved.slug !== request.slug || resolved.version !== request.version
      || resolved.versionId !== request.versionId || resolved.fingerprint !== request.fingerprint) throw new Error('Installation release changed')
    const observer = await createInstallTransactionObserver(operations, record.operationId, record.ownerId)
    coreStarted = true
    await installSkill({ registry: request.registry, namespace: request.namespace, slug: request.slug,
      version: request.version, resolved, client, ...(imported ? {packageBytes: request.archive, metadataSource: 'local-import' as const} : {}), force: false, inventoryStore: inventory,
      targets: [{ agent: 'dsh', rootDir: root, scope: request.scope, source: 'explicit' }],
      transactionObserver: observer, authorizeTargetMutation: request.authorize, validateStagedSkill: request.validateStaged })
    const result = await reconcileCommittedInstallation({ operations, inventory,
      operationId: record.operationId, ownerId: record.ownerId, trustedTargetPaths: [target] })
    return { operationId: result.operationId, revision: result.revision, outcome: result.outcome, reason: result.reason }
  } catch (error) {
    if (coreStarted) {
      // The shared core has finished its finally cleanup. Inspect under target locks; never
      // roll back or delete anything here, and keep uncertainty on lock/inspection failure.
      try {
        await settleUnpreparedInstallationFailure({ operations, inventory,
          operationId: record.operationId, ownerId: record.ownerId, trustedTargetPaths: [target] })
      } catch { /* Preserve the original failure and require explicit recovery below. */ }
    }
    const current = await operations.get(record.operationId, record.ownerId)
    if (current && ['staging', 'revalidating', 'committing'].includes(current.operation.status.phase)) {
      await operations.update(current.operationId, current.ownerId, current.revision, {
        ...current.operation.status, phase: coreStarted ? 'recovery-required' : 'failed',
        files: coreStarted ? 'unknown' : 'failed', recovery: coreStarted ? 'unknown' : 'not-needed'
      })
    }
    throw error
  }
}
