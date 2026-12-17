/**
 * Bootstraps runtime configuration before the React bundle mounts.
 *
 * Deployments inject `/runtime-config.js` at startup, and this file guarantees the app sees either
 * that config or a safe fallback object before importing the main entry.
 */
import './legacy-polyfills'
import { initializeTheme } from './shared/lib/theme'
import { afterAppMount, installAnalyticsLoader } from './features/analytics/loader'
import { currentPageType } from './app/analytics-page-type'
import type { AnalyticsAPI } from './features/analytics/types'

declare global {
  interface Window { skillhubAnalytics?: AnalyticsAPI }
}

initializeTheme()

async function loadRuntimeConfig() {
  await new Promise<void>((resolve, reject) => {
    const script = document.createElement('script')
    script.src = new URL('../runtime-config.js', import.meta.url).toString()
    script.async = false
    script.onload = () => resolve()
    script.onerror = () => reject(new Error('Failed to load runtime config'))
    document.head.appendChild(script)
  })
}

function ensureRuntimeConfigFallback() {
  if (!window.__SKILLHUB_RUNTIME_CONFIG__) {
    window.__SKILLHUB_RUNTIME_CONFIG__ = {
      apiBaseUrl: '',
      appBaseUrl: '',
      authDirectEnabled: 'false',
      authDirectProvider: '',
      authSessionBootstrapEnabled: 'false',
      authSessionBootstrapProvider: '',
      authSessionBootstrapAuto: 'false',
      authEnterpriseOidcEnabled: 'false',
      authEnterpriseLdapEnabled: '',
      authEnterpriseCasEnabled: '',
      authEnterpriseSamlEnabled: '',
      authEnterpriseGatewayEnabled: '',
    }
  }
}

void (async () => {
  try {
    await loadRuntimeConfig()
  } catch (error) {
    console.error(error)
    ensureRuntimeConfigFallback()
  }

  await import('./main')
  const { router } = await import('./app/router')
  const root = document.getElementById('root')
  if (root) afterAppMount(root, () => {
    window.skillhubAnalytics = installAnalyticsLoader(() => window.__SKILLHUB_RUNTIME_CONFIG__?.analytics, undefined, { currentPageType: () => currentPageType(router) })
  })
})()
