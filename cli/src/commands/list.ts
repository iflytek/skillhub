import { ConfigStore } from '../stores/config-store'
import { InventoryStore } from '../stores/inventory-store'
import { resolveRegistry } from '../services/registry-service'
import { inspectInstalledTarget } from '../services/local-inspection'
import { matchesTargetFilters } from '../services/upgrade-service'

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

      const inspection = await inspectInstalledTarget(item, target)
      const status = inspection.status
      const changedFiles = inspection.changedFiles
      const reason = inspection.reason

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
