const dnsLabel = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/

export function normalizeEnterpriseDomain(raw: string): string | undefined {
  const input = raw.trim()
  // URL handles IDNA. Reject URL syntax and whitespace before it can discard or decode them.
  if (!input || /[\s\p{Cc}/\\@:?#%[\]]/u.test(input)) return undefined
  try {
    const host = new URL(`https://${input}`).hostname.replace(/\.$/, '')
    const labels = host.split('.')
    if (host.length > 253 || labels.length < 2 || !labels.every((label) => dnsLabel.test(label))) return undefined
    if (/^(?:\d+|0x[\da-f]*)$/i.test(labels[labels.length - 1])) return undefined
    return host
  } catch {
    return undefined
  }
}
