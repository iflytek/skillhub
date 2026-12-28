import { assertDirectTargetOwnership } from './inventory-ownership'
import { isAbsolute, relative, resolve, sep } from 'node:path'
import { realpathSync } from 'node:fs'
import { lstat } from 'node:fs/promises'
import { canonicalizeExistingPath, pathExists } from '../platform/paths'
import { SkillHubClient, type ResolveResponse } from '../clients/skillhub-client'
import { InventoryStore, type InventoryItem, type InventoryTarget } from '../stores/inventory-store'
import { CliError } from '../shared/errors'
import { EXIT } from '../shared/constants'
import { hasExplicitNamespace, parseSkillName, resolveSkillName } from '../shared/skill-name-parser'
import { diffSkillFiles, snapshotSkillDirectory } from './skill-fingerprint'
import { snapshotInstalledSkillDirectory } from './installed-skill-snapshot'
import { installSkill } from './install-service'
import { readInstalledSkillMetadata, sameInstalledSkillSource } from './installed-skill-metadata'
import { compareSkillVersions, type SkillVersionOrder } from './skill-version-order'
import { assertOwnedRegularTree } from '../integrations/recovery-files'

export const MAX_UPGRADE_SELECTION = 50

export interface UpgradeSelectionOptions {
  coordinates: string[]
  namespace?: string | undefined
  registry?: string | undefined
  agents?: string[] | undefined
  dir?: string | undefined
  force: boolean
  home?: string
  tokenForRegistry: (registry: string) => Promise<string | undefined>
  /** Internal source adapter; a repository invocation supplies its already pinned releases. */
  resolveVersion?: (item: InventoryItem) => Promise<ResolveResponse>
  /** Source-specific ordering; ordinary upgrades retain the SemVer comparator. */
  compareVersions?: (item: InventoryItem, resolved: ResolveResponse) => Promise<SkillVersionOrder>
}

export type UpgradePlanAction = 'upgrade' | 'unchanged' | 'blocked'

export interface UpgradePlanItem {
  coordinate: string
  registry: string
  currentVersion: string
  remoteVersion?: string
  action: UpgradePlanAction
  reason?: string
  changedFiles: string[]
  targets: Array<{ agent: string; dir: string }>
  resolved?: ResolveResponse
  inventoryItem: InventoryItem
  selectedTargets: InventoryTarget[]
  expectedTargetFiles: Record<string, Record<string, string>>
  allowTargetDrift: boolean
}

export interface UpgradePlan {
  items: UpgradePlanItem[]
  blocked: number
  upgrades: number
  unchanged: number
}

export type UpgradeExecutionAction = 'upgraded' | 'unchanged' | 'failed' | 'not-attempted'

export interface UpgradeExecutionResult {
  items: Array<{
    coordinate: string
    action: UpgradeExecutionAction
    reason?: string
    warnings?: string[]
    exitCode?: number
  }>
  upgraded: number
  unchanged: number
  failed: number
  notAttempted: number
}

type UpgradeExecutionOptions = Pick<UpgradeSelectionOptions, 'home' | 'tokenForRegistry'> & {
  installSkillFn?: typeof installSkill
}

export async function planSkillUpgrades(options: UpgradeSelectionOptions): Promise<UpgradePlan> {
  if (options.coordinates.length === 0) {
    throw new CliError('provide at least one installed skill coordinate', EXIT.usage)
  }
  if (options.coordinates.length > MAX_UPGRADE_SELECTION) {
    throw new CliError(`upgrade accepts at most ${MAX_UPGRADE_SELECTION} coordinates`, EXIT.usage)
  }

  const store = new InventoryStore(options.home)
  const inventory = await store.read()
  const selected = selectInventoryItems(inventory.items, options)
  const items: UpgradePlanItem[] = []

  // Each row has one actual release baseline, even when a coordinate has split versions.
  for (const selection of selected.flatMap(group => group.targets.map(target => ({ item: { ...group.item, targets: [target] }, targets: [target] })))) {
    const coordinate = `@${selection.item.namespace}/${selection.item.slug}`
    const base = {
      coordinate,
      registry: selection.item.registry,
      currentVersion: selection.targets[0]!.version,
      changedFiles: [] as string[],
      targets: selection.targets.map(target => ({ agent: target.agent, dir: target.installDir })),
      inventoryItem: selection.item,
      selectedTargets: selection.targets,
      expectedTargetFiles: {} as Record<string, Record<string, string>>,
      allowTargetDrift: options.force
    }

    let resolved: ResolveResponse
    try {
      await assertDirectTargetOwnership(inventory, selection.targets.map(target => target.installDir))
      const token = await options.tokenForRegistry(selection.item.registry)
      resolved = options.resolveVersion ? await options.resolveVersion(selection.item)
        : await new SkillHubClient(selection.item.registry, token).resolve(selection.item.namespace, selection.item.slug)
    } catch (error) {
      items.push({
        ...base,
        action: 'blocked',
        reason: error instanceof Error ? error.message : 'remote version unavailable'
      })
      continue
    }

    if (resolved.namespace !== selection.item.namespace || resolved.slug !== selection.item.slug) {
      items.push({
        ...base,
        remoteVersion: resolved.version,
        action: 'blocked',
        reason: 'registry resolved a different skill identity'
      })
      continue
    }

    let inspection: Awaited<ReturnType<typeof inspectTargets>>
    try {
      inspection = await inspectTargets(selection.item, selection.targets)
    } catch {
      items.push({
        ...base,
        remoteVersion: resolved.version,
        action: 'blocked',
        reason: 'installed target could not be safely verified; local files were kept'
      })
      continue
    }
    const hardConflict = inspection.hardConflicts[0]
    if (hardConflict) {
      items.push({
        ...base,
        remoteVersion: resolved.version,
        action: 'blocked',
        reason: hardConflict,
        changedFiles: inspection.changedFiles,
        expectedTargetFiles: inspection.currentFiles,
        resolved
      })
      continue
    }
    if (inspection.changedFiles.length > 0 && !options.force) {
      items.push({
        ...base,
        remoteVersion: resolved.version,
        action: 'blocked',
        reason: 'local changes detected; pass --force to replace same-source files',
        changedFiles: inspection.changedFiles,
        expectedTargetFiles: inspection.currentFiles,
        resolved
      })
      continue
    }
    if (inspection.baselineMissing && !options.force) {
      items.push({
        ...base,
        remoteVersion: resolved.version,
        action: 'blocked',
        reason: 'installed metadata has no file baseline; pass --force to migrate this same-source installation',
        expectedTargetFiles: inspection.currentFiles,
        resolved
      })
      continue
    }

    const versionOrder = options.compareVersions ? await options.compareVersions(selection.item, resolved)
      : compareSkillVersions(selection.targets[0]!.version, resolved.version)
    if (versionOrder === 'remote-older') {
      items.push({
        ...base,
        remoteVersion: resolved.version,
        action: 'blocked',
        reason: 'remote version is older than the installed version; local files were kept',
        changedFiles: inspection.changedFiles,
        expectedTargetFiles: inspection.currentFiles,
        resolved
      })
      continue
    }
    if (versionOrder === 'unknown') {
      items.push({
        ...base,
        remoteVersion: resolved.version,
        action: 'blocked',
        reason: 'cannot determine version order; use explicit install after verifying the release',
        changedFiles: inspection.changedFiles,
        expectedTargetFiles: inspection.currentFiles,
        resolved
      })
      continue
    }

    const unchanged = versionOrder === 'same' &&
      selection.targets[0]!.fingerprint === resolved.fingerprint &&
      inspection.metadataCurrent
    if (versionOrder === 'same' && !unchanged) {
      items.push({
        ...base,
        remoteVersion: resolved.version,
        action: 'blocked',
        reason: 'remote content changed without a newer version; use explicit install after verifying the release',
        changedFiles: inspection.changedFiles,
        expectedTargetFiles: inspection.currentFiles,
        resolved
      })
      continue
    }
    items.push({
      ...base,
      remoteVersion: resolved.version,
      action: unchanged ? 'unchanged' : 'upgrade',
      changedFiles: inspection.changedFiles,
      expectedTargetFiles: inspection.currentFiles,
      resolved
    })
  }

  return {
    items,
    blocked: items.filter(item => item.action === 'blocked').length,
    upgrades: items.filter(item => item.action === 'upgrade').length,
    unchanged: items.filter(item => item.action === 'unchanged').length
  }
}

export async function executeSkillUpgradePlan(
  plan: UpgradePlan,
  options: UpgradeExecutionOptions
): Promise<UpgradeExecutionResult> {
  if (plan.blocked > 0) {
    throw new CliError('upgrade plan contains blocked skills', EXIT.validation)
  }

  const items: UpgradeExecutionResult['items'] = []
  let stopped = false
  for (const item of plan.items) {
    if (item.action === 'unchanged') {
      items.push({ coordinate: item.coordinate, action: 'unchanged' })
      continue
    }
    if (item.action !== 'upgrade' || !item.resolved) continue
    if (stopped) {
      items.push({ coordinate: item.coordinate, action: 'not-attempted' })
      continue
    }

    try {
      const token = await options.tokenForRegistry(item.registry)
      const installed = await (options.installSkillFn ?? installSkill)({
        registry: item.registry,
        token,
        namespace: item.inventoryItem.namespace,
        slug: item.inventoryItem.slug,
        resolved: item.resolved,
        targets: item.selectedTargets.map(target => ({
          agent: target.agent,
          rootDir: target.rootDir,
          scope: 'project',
          source: 'explicit'
        })),
        force: true,
        home: options.home,
        expectedTargetFiles: item.expectedTargetFiles,
        allowTargetDrift: item.allowTargetDrift,
        requireExistingTargets: true,
        expectedInventoryItem: item.inventoryItem
      })
      items.push({
        coordinate: item.coordinate,
        action: 'upgraded',
        ...(installed.warnings?.length ? { warnings: installed.warnings } : {})
      })
    } catch (error) {
      items.push({
        coordinate: item.coordinate,
        action: 'failed',
        reason: error instanceof Error ? error.message : 'unexpected upgrade failure',
        ...(error instanceof CliError ? { exitCode: error.exitCode } : {})
      })
      stopped = true
    }
  }

  return {
    items,
    upgraded: items.filter(item => item.action === 'upgraded').length,
    unchanged: items.filter(item => item.action === 'unchanged').length,
    failed: items.filter(item => item.action === 'failed').length,
    notAttempted: items.filter(item => item.action === 'not-attempted').length
  }
}

function selectInventoryItems(
  items: InventoryItem[],
  options: Pick<UpgradeSelectionOptions, 'coordinates' | 'namespace' | 'registry' | 'agents' | 'dir'>
): Array<{ item: InventoryItem; targets: InventoryTarget[] }> {
  const selected = new Map<string, { item: InventoryItem; targets: InventoryTarget[] }>()

  for (const coordinate of options.coordinates) {
    const explicitNamespace = hasExplicitNamespace(coordinate)
    const parsed = explicitNamespace
      ? resolveSkillName(coordinate, options.namespace)
      : parseSkillName(coordinate)
    const namespace = explicitNamespace ? parsed.namespace : options.namespace

    const matches = items.flatMap(item => {
      if (item.slug !== parsed.slug) return []
      if (namespace && item.namespace !== namespace) return []
      if (options.registry && normalizeRegistry(item.registry) !== normalizeRegistry(options.registry)) return []
      const targets = item.targets.filter(target => matchesTargetFilters(target, options.agents, options.dir))
      return targets.length > 0 ? [{ item, targets }] : []
    })

    if (matches.length === 0) {
      throw new CliError(`skill "${coordinate}" is not installed`, EXIT.usage, {
        next: `use skillhub install ${coordinate}`
      })
    }
    if (matches.length > 1) {
      throw new CliError(`installed skill "${coordinate}" is ambiguous`, EXIT.usage, {
        matches: matches.map(match => `${match.item.registry} @${match.item.namespace}/${match.item.slug}`),
        next: 'use a full coordinate and --registry to select one installation source'
      })
    }

    const match = matches[0]!
    const key = `${normalizeRegistry(match.item.registry)}\u0000${match.item.namespace}\u0000${match.item.slug}`
    selected.set(key, match)
  }

  if (selected.size > MAX_UPGRADE_SELECTION) {
    throw new CliError(`upgrade resolves to at most ${MAX_UPGRADE_SELECTION} skills`, EXIT.usage)
  }
  return [...selected.values()]
}

/** Read-only local-change inspection; also used by `outdated` to report the same state. */
export async function inspectTargets(item: InventoryItem, targets: InventoryTarget[]): Promise<{
  hardConflicts: string[]
  changedFiles: string[]
  baselineMissing: boolean
  metadataCurrent: boolean
  currentFiles: Record<string, Record<string, string>>
  baselineFiles: Record<string, Record<string, string>>
}> {
  const hardConflicts: string[] = []
  const changedFiles = new Set<string>()
  let baselineMissing = false
  let metadataCurrent = true
  const currentFiles: Record<string, Record<string, string>> = {}
  const baselineFiles: Record<string, Record<string, string>> = {}

  for (const target of targets) {
    if (!isAbsolute(target.rootDir) || !isAbsolute(target.installDir)) {
      hardConflicts.push(`legacy relative target path is unsafe to upgrade: ${target.installDir}`)
      continue
    }
    const rootDir = await canonicalizeExistingPath(target.rootDir)
    let targetStat
    try {
      targetStat = await lstat(target.installDir)
    } catch {
      hardConflicts.push(`installed target is missing: ${target.installDir}`)
      continue
    }
    if (targetStat.isSymbolicLink()) {
      hardConflicts.push(`installed target is a symbolic link: ${target.installDir}`)
      continue
    }
    const installDir = await canonicalizeExistingPath(target.installDir)
    const relativeInstallDir = relative(rootDir, installDir)
    if (isAbsolute(relativeInstallDir) || relativeInstallDir === '..' || relativeInstallDir.startsWith(`..${sep}`)) {
      hardConflicts.push(`installed target escapes its root: ${target.installDir}`)
      continue
    }
    if (!(await pathExists(installDir))) {
      hardConflicts.push(`installed target is missing: ${target.installDir}`)
      continue
    }
    try {
      await assertOwnedRegularTree(installDir)
    } catch (error) {
      hardConflicts.push(`installed target is unsafe: ${error instanceof Error ? error.message : 'invalid file tree'}`)
      continue
    }
    const result = await readInstalledSkillMetadata(installDir)
    if (result.status !== 'valid') {
      hardConflicts.push(`metadata-invalid at ${target.installDir}: ${result.status === 'missing' ? 'missing' : result.reason}`)
      continue
    }
    if (!sameInstalledSkillSource(result.metadata, item)) {
      hardConflicts.push(`source-conflict at ${target.installDir}`)
      continue
    }
    if (!result.metadata.files) {
      baselineMissing = true
    } else {
      baselineFiles[target.installDir] = result.metadata.files
      const snapshot = target.installationState === 'disabled'
        ? await snapshotInstalledSkillDirectory(item, target)
        : await snapshotSkillDirectory(installDir)
      currentFiles[target.installDir] = snapshot.files
      if (target.fingerprint !== undefined && snapshot.fingerprint !== target.fingerprint) {
        metadataCurrent = false
      }
      for (const path of diffSkillFiles(result.metadata.files, snapshot.files)) {
        changedFiles.add(`${target.installDir}:${path}`)
      }
    }
    if (result.metadata.version !== target.version || result.metadata.fingerprint !== target.fingerprint) {
      metadataCurrent = false
    }
  }

  return {
    hardConflicts,
    changedFiles: [...changedFiles].sort(),
    baselineMissing,
    metadataCurrent,
    currentFiles,
    baselineFiles
  }
}

export function matchesTargetFilters(target: InventoryTarget, agents?: string[], dir?: string): boolean {
  if (agents?.length && !agents.includes(target.agent)) return false
  if (!dir) return true
  // Windows can expose the same directory as a short (8.3) and a long path, and drive-letter
  // case may differ. Compare canonical paths, then compare case-insensitively on Windows.
  const filterPath = canonicalComparablePath(dir)
  return isSameOrWithin(filterPath, canonicalComparablePath(target.installDir))
    || isSameOrWithin(filterPath, canonicalComparablePath(target.rootDir))
}

function canonicalComparablePath(value: string): string {
  let canonical = resolve(value)
  try {
    canonical = realpathSync.native(canonical)
  } catch {
    // Keep the resolved path for installations that no longer exist.
  }
  return process.platform === 'win32' ? canonical.toLowerCase() : canonical
}

function isSameOrWithin(parent: string, candidate: string): boolean {
  const rel = relative(parent, candidate)
  return rel === '' || (!rel.startsWith('..') && !rel.startsWith('/') && !rel.startsWith('\\'))
}

function normalizeRegistry(registry: string): string {
  return registry.replace(/\/+$/, '')
}
