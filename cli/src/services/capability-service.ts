import type { SkillHubClient } from '../clients/skillhub-client'
import { CliError } from '../shared/errors'
import { EXIT } from '../shared/constants'

export const DISCOVERY_CAPABILITY = 'skill-discovery-v1'
export const EXACT_ADDRESSING_CAPABILITY = 'skill-exact-addressing-v1'

/**
 * Rejects a command the target registry does not advertise. Older registries (including the
 * current SaaS deployment) return no capabilities, so the command fails with an actionable
 * message instead of a server-specific 404 or a silent fallback.
 */
export async function assertRegistryCapability(
  client: SkillHubClient,
  capability: string,
  message: string,
  next: string
): Promise<void> {
  const metadata = await client.serverMetadata()
  if (!metadata.capabilities?.includes(capability)) {
    throw new CliError(message, EXIT.validation, { capability, next, registry: client.registry })
  }
}
