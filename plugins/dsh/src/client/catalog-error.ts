import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zh } from './locales/catalog.js';

function text(key: string, t?: Translate, params?: Record<string, unknown>): string {
  if (t) return t(key, params);
  const template = zh[key] ?? key;
  return params ? template.replace(/\{(\w+)\}/g, (_match: string, name: string) => String(params[name] ?? '')) : template;
}

/** Only known error codes become user-visible text; upstream messages stay private. */
export function catalogErrorMessage(error: { code: string; details?: unknown }, t?: Translate): string {
  if (error.code === 'skillhub/context-stale') return text('skillhub.catalog.errorContextStale', t);
  if (error.code === 'skillhub/source-not-configured') return text('skillhub.catalog.errorSourceNotConfigured', t);
  if (error.code === 'skillhub/account-storage-error') {
    const reason = error.details && typeof error.details === 'object' && 'reason' in error.details ? error.details.reason : undefined;
    if (reason === 'CLEAR_FAILED') return text('skillhub.catalog.errorAccountClearFailed', t);
    if (reason === 'RESTORE_FAILED') return text('skillhub.catalog.errorAccountRestoreFailed', t);
    return text('skillhub.catalog.errorAccountStorage', t);
  }
  if (error.code === 'skillhub/favorites-error') {
    const reason = error.details && typeof error.details === 'object' && 'reason' in error.details ? error.details.reason : undefined;
    if (reason === 'INVALID_STORE') return text('skillhub.catalog.errorFavoritesInvalidStore', t);
    if (reason === 'LIMIT_REACHED') return text('skillhub.catalog.errorFavoritesLimitReached', t);
    if (reason === 'INVALID_INPUT') return text('skillhub.catalog.errorFavoritesInvalidInput', t);
    return text('skillhub.catalog.errorFavoritesUnavailable', t);
  }
  if (error.code !== 'skillhub/registry-error') return text('skillhub.catalog.errorRequestFailed', t);
  const reason = error.details && typeof error.details === 'object' && 'reason' in error.details
    ? error.details.reason : undefined;
  switch (reason) {
    case 'AUTH_REQUIRED': return text('skillhub.catalog.errorAuthRequired', t);
    case 'ACCESS_DENIED': return text('skillhub.catalog.errorAccessDenied', t);
    case 'TARGET_CHANGED': return text('skillhub.catalog.errorTargetChanged', t);
    case 'WRITE_UNKNOWN': return text('skillhub.catalog.errorWriteUnknown', t);
    case 'INVALID_INPUT': return text('skillhub.catalog.errorInvalidInput', t);
    case 'INVALID_SOURCE': return text('skillhub.catalog.errorInvalidSource', t);
    case 'ANONYMOUS_DENIED': return text('skillhub.catalog.errorAnonymousDenied', t);
    case 'NOT_FOUND': return text('skillhub.catalog.errorNotFound', t);
    case 'RATE_LIMITED': {
      const seconds = error.details && typeof error.details === 'object' && 'retryAfterSeconds' in error.details
        ? error.details.retryAfterSeconds : undefined;
      return typeof seconds === 'number' && Number.isSafeInteger(seconds) && seconds > 0
        ? text('skillhub.catalog.errorRateLimitedWait', t, { seconds })
        : text('skillhub.catalog.errorRateLimited', t);
    }
    case 'REGISTRY_UNAVAILABLE': return text('skillhub.catalog.errorRegistryUnavailable', t);
    case 'NETWORK_ERROR': return text('skillhub.catalog.errorNetwork', t);
    case 'CANCELLED': return text('skillhub.catalog.errorCancelled', t);
    case 'INVALID_RESPONSE': return text('skillhub.catalog.errorInvalidResponse', t);
    case 'RESPONSE_TOO_LARGE': return text('skillhub.catalog.errorResponseTooLarge', t);
    default: return text('skillhub.catalog.errorRegistryDefault', t);
  }
}

/** Preserve the authentication signal so every Registry reader clears account state. */
export function catalogError(error: { code: string; details?: unknown }, t?: Translate): Error {
  const result = new Error(catalogErrorMessage(error, t));
  if (error.code === 'skillhub/account-storage-error') result.name = 'AccountStorageError';
  const details = error.details;
  if (error.code === 'skillhub/registry-error' && details && typeof details === 'object'
    && 'reason' in details) {
    if (details.reason === 'AUTH_REQUIRED') result.name = 'AccountExpired';
    if (details.reason === 'TARGET_CHANGED') result.name = 'UploadTargetChanged';
  }
  return result;
}
