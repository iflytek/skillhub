import { SkillHubClient } from '../clients/skillhub-client'
import { ConfigStore } from '../stores/config-store'
import { CredentialsStore } from '../stores/credentials-store'
import { resolveRegistry, resolveToken } from '../services/registry-service'
import { DISCOVERY_CAPABILITY } from '../services/capability-service'
import { CliError } from '../shared/errors'
import { EXIT } from '../shared/constants'

export interface SearchCommandOptions {
  registry?: string
  token?: string
  limit?: number
  json?: boolean
}

async function registryClient(options: SearchCommandOptions): Promise<SkillHubClient> {
  const configStore = new ConfigStore()
  const credentialsStore = new CredentialsStore()
  const registry = resolveRegistry(options, process.env, await configStore.read())
  const token = resolveToken(options, process.env, await credentialsStore.getToken(registry))
  return new SkillHubClient(registry, token)
}

export async function searchCommand(query: string, options: SearchCommandOptions): Promise<string> {
  const client = await registryClient(options)
  const result = await client.search(query ?? '', options.limit ?? 20)
  if (options.json) {
    return JSON.stringify({ ok: true, items: result.items, total: result.total })
  }
  if (result.items.length === 0) return 'No skills found.'
  return result.items
    .map(item => `${item.namespace}/${item.slug}  ${item.latestVersion ?? '-'}  ${item.summary ?? ''}`)
    .join('\n')
}

export interface DiscoveryCommandOptions extends SearchCommandOptions {
  namespace?: string
  topK?: number
  cursor?: string
  locale?: string
  source?: string
}

export async function discoverCommand(task: string, options: DiscoveryCommandOptions): Promise<string> {
  const client = await registryClient(options)
  const { limit, topK, cursor, namespace, locale, source } = options
  let result: Awaited<ReturnType<typeof client.discover>>
  try {
    result = await client.discover(task, { limit, topK, cursor, namespace, locale, source })
  } catch (error) {
    // Registries before the capability advertisement (v0.2.31) still serve this route, so try
    // first and translate only a missing endpoint. The current SaaS deployment answers 405.
    if (error instanceof CliError && [404, 405, 501].includes(error.httpStatus ?? 0)) {
      throw new CliError('registry does not support task discovery', EXIT.validation, {
        registry: client.registry,
        capability: DISCOVERY_CAPABILITY,
        next: 'upgrade the SkillHub server or pass --registry to a server with task discovery enabled'
      })
    }
    throw error
  }
  const { items, nextCursor } = result
  if (options.json) return JSON.stringify({ ok: true, items, nextCursor })
  const lines = items.map(item => `${item.rank}. ${item.namespace}/${item.slug}@${item.latestVersion}  ${item.summary ?? ''}\n   ${item.fitReason}`)
  if (!items.length) lines.push(nextCursor ? 'No matches on this page.' : 'No skills found.')
  if (nextCursor) lines.push(`Continue with the same search options and --cursor ${nextCursor}`)
  return lines.join('\n')
}
