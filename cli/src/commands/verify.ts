import { ConfigStore } from '../stores/config-store'
import { InventoryStore } from '../stores/inventory-store'
import { resolveRegistry } from '../services/registry-service'
import {
  inspectInstalledTarget,
  type LocalFileStatus,
  type LocalInstallStatus
} from '../services/local-inspection'
import { matchesTargetFilters } from '../services/upgrade-service'
import { EXIT } from '../shared/constants'

export interface VerifyCommandOptions {
  agent?: string[] | undefined
  dir?: string | undefined
  registry?: string | undefined
  json?: boolean | undefined
}

export type VerifyStatus = 'matched' | 'drifted' | 'missing' | 'unverified'

export interface VerifyFile {
  path: string
  status: LocalFileStatus
}

export interface VerifyItem {
  coordinate: string
  registry: string
  namespace: string
  slug: string
  version: string
  agent: string
  installDir: string
  installedAt: string
  status: VerifyStatus
  files: VerifyFile[]
  reason?: string
}

export interface VerifyReport {
  ok: boolean
  registry: string
  summary: {
    checked: number
    matched: number
    drifted: number
    missing: number
    unverified: number
  }
  items: VerifyItem[]
}

export async function buildVerifyReport(options: VerifyCommandOptions): Promise<VerifyReport> {
  const configStore = new ConfigStore()
  const registry = resolveRegistry(options, process.env, await configStore.read())
  const inventory = await new InventoryStore().read()
  const items: VerifyItem[] = []

  for (const item of inventory.items) {
    if (item.registry !== registry) continue
    for (const target of item.targets) {
      if (!matchesTargetFilters(target, options.agent, options.dir)) continue

      const inspection = await inspectInstalledTarget(item, target)
      items.push({
        coordinate: `@${item.namespace}/${item.slug}`,
        registry: item.registry,
        namespace: item.namespace,
        slug: item.slug,
        version: target.version,
        agent: target.agent,
        installDir: target.installDir,
        installedAt: target.installedAt,
        status: toVerifyStatus(inspection.status),
        files: inspection.files,
        ...(inspection.reason ? { reason: inspection.reason } : {})
      })
    }
  }

  const summary = {
    checked: items.length,
    matched: items.filter(item => item.status === 'matched').length,
    drifted: items.filter(item => item.status === 'drifted').length,
    missing: items.filter(item => item.status === 'missing').length,
    unverified: items.filter(item => item.status === 'unverified').length
  }
  return {
    ok: summary.drifted === 0 && summary.missing === 0 && summary.unverified === 0,
    registry,
    summary,
    items
  }
}

export function renderVerifyReport(report: VerifyReport, json: boolean): string {
  if (json) return JSON.stringify(report)
  if (report.items.length === 0) return 'No skills installed.'

  return [
    `Verification: ${report.summary.matched} matched, ${report.summary.drifted} drifted, ` +
      `${report.summary.missing} missing, ${report.summary.unverified} unverified, ${report.summary.checked} checked`,
    ...report.items.map(item => {
      const changed = item.files.filter(file => file.status !== 'matched')
      const details = item.status === 'drifted' && changed.length > 0
        ? ` [${changed.map(file => `${file.path} (${file.status})`).join(', ')}]`
        : item.reason
          ? ` (${item.reason})`
          : ''
      return `${item.status.padEnd(10)} ${item.coordinate}@${item.version}  ${item.agent}  ${item.installDir}${details}`
    })
  ].join('\n')
}

export async function verifyCommand(options: VerifyCommandOptions): Promise<{ output: string; exitCode: number }> {
  const report = await buildVerifyReport(options)
  return {
    output: renderVerifyReport(report, Boolean(options.json)),
    exitCode: report.ok ? 0 : EXIT.generic
  }
}

function toVerifyStatus(status: LocalInstallStatus): VerifyStatus {
  switch (status) {
    case 'ok':
      return 'matched'
    case 'modified':
      return 'drifted'
    case 'missing':
      return 'missing'
    case 'unverified':
      return 'unverified'
  }
}
