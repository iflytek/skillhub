export const TOKEN_PRESETS = {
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
  ],
} satisfies Record<string, string[]>

export type TokenPreset = keyof typeof TOKEN_PRESETS | 'custom'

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

export function getTokenPreset(scopes?: readonly string[]): TokenPreset | undefined {
  if (!scopes) return undefined
  const actual = new Set(scopes)
  for (const preset of Object.keys(TOKEN_PRESETS) as (keyof typeof TOKEN_PRESETS)[]) {
    const expected = TOKEN_PRESETS[preset]
    if (actual.size === expected.length && expected.every(scope => actual.has(scope))) return preset
  }
  return 'custom'
}
