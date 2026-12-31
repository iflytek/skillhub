export const TOKEN_PRESETS = {
  readonly: ['skill:read'],
  candidate: ['skill:read', 'skill:submit'],
  private: ['skill:read', 'skill:submit', 'skill:publish-private'],
  full: [
    'skill:read',
    'skill:submit',
    'skill:publish-private',
    // The legacy alias grants Suite write compatibility and is expanded by the server.
    'skill:publish',
    'skill:manage',
    'namespace:read',
    'namespace:manage',
    'skill:delete',
    'token:manage',
    'notification:read',
    'notification:manage',
    'review:read',
    'review:decide',
  ],
} satisfies Record<string, string[]>

const TOKEN_PRESET_EFFECTIVE_CAPABILITIES = {
  default: [
    'skill:read',
    'skill:submit',
    'skill:publish-private',
    'skill:manage',
    'skill:delete',
    'namespace:read',
    'namespace:manage',
    'suite:legacy-write',
  ],
  readonly: ['skill:read'],
  candidate: ['skill:read', 'skill:submit'],
  private: ['skill:read', 'skill:submit', 'skill:publish-private'],
  full: [
    'skill:read',
    'skill:submit',
    'skill:publish-private',
    'skill:manage',
    'namespace:read',
    'namespace:manage',
    'skill:delete',
    'token:manage',
    'notification:read',
    'notification:manage',
    'review:read',
    'review:decide',
    'suite:legacy-write',
  ],
} satisfies Record<string, string[]>

export type TokenPreset = keyof typeof TOKEN_PRESET_EFFECTIVE_CAPABILITIES | 'custom'

export const TOKEN_CAPABILITIES = [
  { scope: 'skill:read', label: 'read' },
  { scope: 'skill:submit', label: 'submit' },
  { scope: 'skill:publish-private', label: 'publishPrivate' },
  { scope: 'skill:manage', label: 'manage' },
  { scope: 'namespace:read', label: 'namespaceRead' },
  { scope: 'namespace:manage', label: 'namespaceManage' },
  { scope: 'skill:delete', label: 'delete' },
  { scope: 'token:manage', label: 'tokenManage' },
  { scope: 'notification:read', label: 'notificationRead' },
  { scope: 'notification:manage', label: 'notificationManage' },
  { scope: 'review:read', label: 'reviewRead' },
  { scope: 'review:decide', label: 'reviewDecide' },
] as const

const VISIBLE_TOKEN_CAPABILITY_SCOPES = new Set<string>(
  TOKEN_CAPABILITIES.map(({ scope }) => scope),
)

export function getVisibleTokenCapabilityCount(scopes: readonly string[]): number {
  return scopes.filter((scope) => VISIBLE_TOKEN_CAPABILITY_SCOPES.has(scope)).length
}

export function getTokenPreset(
  scopes?: readonly string[],
  scopeProfile?: string,
): TokenPreset | undefined {
  if (
    scopeProfile &&
    Object.prototype.hasOwnProperty.call(
      TOKEN_PRESET_EFFECTIVE_CAPABILITIES,
      scopeProfile,
    )
  ) {
    return scopeProfile as TokenPreset
  }
  if (!scopes) return undefined
  const actual = new Set(scopes)
  for (const preset of Object.keys(TOKEN_PRESET_EFFECTIVE_CAPABILITIES) as (keyof typeof TOKEN_PRESET_EFFECTIVE_CAPABILITIES)[]) {
    const expected = TOKEN_PRESET_EFFECTIVE_CAPABILITIES[preset]
    if (actual.size === expected.length && expected.every(scope => actual.has(scope))) return preset
  }
  return 'custom'
}
