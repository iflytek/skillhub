import { stat } from 'node:fs/promises'
import type { InventoryItem, InventoryTarget } from '../stores/inventory-store'
import { inspectTargets } from './upgrade-service'

export type LocalInstallStatus = 'ok' | 'missing' | 'modified' | 'unverified'
export type LocalFileStatus = 'matched' | 'drifted' | 'missing'

export interface LocalFileInspection {
  path: string
  status: LocalFileStatus
}

export interface LocalInstallInspection {
  status: LocalInstallStatus
  changedFiles?: string[]
  files: LocalFileInspection[]
  reason?: string
}

/** Read-only local inspection shared by `list` and `verify`. */
export async function inspectInstalledTarget(
  item: InventoryItem,
  target: InventoryTarget
): Promise<LocalInstallInspection> {
  try {
    await stat(target.installDir)
  } catch {
    return { status: 'missing', files: [] }
  }

  try {
    const inspection = await inspectTargets(item, [target])
    const hardConflict = inspection.hardConflicts[0]
    if (hardConflict) {
      return { status: 'unverified', files: [], reason: hardConflict }
    }
    if (inspection.baselineMissing) {
      return { status: 'unverified', files: [], reason: 'installed metadata has no file baseline' }
    }

    const files = diffFileInspections(
      inspection.baselineFiles[target.installDir],
      inspection.currentFiles[target.installDir]
    )
    if (inspection.changedFiles.length > 0) {
      return { status: 'modified', changedFiles: inspection.changedFiles, files }
    }
    if (!inspection.metadataCurrent) {
      return {
        status: 'unverified',
        files,
        reason: 'installed metadata does not match the inventory record'
      }
    }
    return { status: 'ok', files }
  } catch {
    return { status: 'unverified', files: [], reason: 'local files could not be inspected' }
  }
}

function diffFileInspections(
  baseline: Record<string, string> | undefined,
  current: Record<string, string> | undefined
): LocalFileInspection[] {
  if (!baseline || !current) return []
  return [...new Set([...Object.keys(baseline), ...Object.keys(current)])]
    .sort((left, right) => left.localeCompare(right))
    .map(path => {
      if (current[path] === undefined) return { path, status: 'missing' }
      if (baseline[path] === current[path]) return { path, status: 'matched' }
      return { path, status: 'drifted' }
    })
}
