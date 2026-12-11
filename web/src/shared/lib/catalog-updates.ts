import type { QueryClient } from '@tanstack/react-query'

const channel = 'skillhub.catalog.published'

export function announcePublication() {
  try {
    // Send only an invalidation signal. Each tab fetches with its own session.
    window.localStorage.setItem(channel, `${Date.now()}-${Math.random()}`)
  } catch {
    // A private window can still refresh on focus or when the user returns.
  }
}

export function listenForPublications(client: QueryClient) {
  const onStorage = (event: StorageEvent) => {
    if (event.key !== channel) return
    void client.invalidateQueries({
      queryKey: ['skills', 'search'],
      predicate: ({ queryKey }) => {
        const params = queryKey[queryKey.length - 1]
        return typeof params === 'object' && params !== null && 'sort' in params && params.sort === 'newest'
      },
      refetchType: document.visibilityState === 'visible' ? 'active' : 'none',
    })
  }
  window.addEventListener('storage', onStorage)
  return () => window.removeEventListener('storage', onStorage)
}
