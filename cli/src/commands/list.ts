import { stat } from 'node:fs/promises'
import { ConfigStore } from '../stores/config-store'
import { InventoryStore } from '../stores/inventory-store'
import { resolveRegistry } from '../services/registry-service'
import { inspectTargets, matchesTargetFilters } from '../services/upgrade-service'

export interface ListCommandOptions {
  agent?: string[] | undefined
  dir?: string | undefined
  registry?: string | undefined
  json?: boolean | undefined
}

export async function listCommand(options: ListCommandOptions): Promise<string> {
  const configStore = new ConfigStore()
  const registry = resolveRegistry(options, process.env, await configStore.read())
  const store = new InventoryStore()
  const inventory = await store.read()

  // Flatten targets
  type FlatTarget = {
    namespace: string
    slug: string
    version: string
    agent: string
    installDir: string
    installedAt: string
    status: string
    changedFiles?: string[]
    reason?: string
  }
  const flat: FlatTarget[] = []

  for (const item of inventory.items) {
    if (item.registry !== registry) continue
    for (const target of item.targets) {
      if (!matchesTargetFilters(target, options.agent, options.dir)) continue

      let status = 'ok'
      let changedFiles: string[] | undefined
      let reason: string | undefined

      try {
        await stat(target.installDir)
      } catch {
        status = 'missing'
      }

      // Reuse the same read-only local-change inspection as `upgrade`/`outdated`
      // so `list` surfaces Agent-modified content instead of a bare existence check.
      if (status !== 'missing') {
        try {
          const inspection = await inspectTargets(item, [target])
          const hardConflict = inspection.hardConflicts[0]
          if (hardConflict) {
            status = 'unverified'
            reason = hardConflict
          } else if (inspection.baselineMissing) {
            status = 'unverified'
            reason = 'installed metadata has no file baseline'
          } else if (inspection.changedFiles.length > 0) {
            status = 'modified'
            changedFiles = inspection.changedFiles
          } else if (!inspection.metadataCurrent) {
            status = 'unverified'
            reason = 'installed metadata does not match the inventory record'
          }
        } catch {
          status = 'unverified'
          reason = 'local files could not be inspected'
        }
      }

      flat.push({
        namespace: item.namespace,
        slug: item.slug,
        version: target.version,
        agent: target.agent,
        installDir: target.installDir,
        installedAt: target.installedAt,
        status,
        ...(changedFiles ? { changedFiles } : {}),
        ...(reason ? { reason } : {})
      })
    }
  }

  if (options.json) {
    return JSON.stringify({ ok: true, items: flat })
  }

  if (flat.length === 0) return 'No skills installed.'

  return flat.map(t =>
    `${t.namespace}/${t.slug}@${t.version}  ${t.agent}  ${t.installDir}  ${t.installedAt}  ${t.status}` +
    (t.status === 'modified' && t.changedFiles?.length
      ? ` [local changes: ${t.changedFiles.length} file${t.changedFiles.length === 1 ? '' : 's'}]`
      : t.status === 'unverified' && t.reason ? ` (${t.reason})` : '')
  ).join('\n')
}
