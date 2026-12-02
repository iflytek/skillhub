import { useT } from './use-t.js';

/** Discovery is an observation at query time, not a permanent installation or execution guarantee. */
export function DiscoveryStatus({ confirmed, checkedAt, refreshing, refresh }: {
  confirmed: boolean; checkedAt: number; refreshing: boolean; refresh(): void;
}) {
  const t = useT();
  return <div className="astron-sh-discovery-status" aria-label={t('skillhub.catalog.discoveryVerification')}>
    <p>{refreshing ? t('skillhub.catalog.discoveryVerifying')
      : confirmed ? t('skillhub.catalog.discoveryConfirmed') : t('skillhub.catalog.discoveryUnconfirmed')}</p>
    {checkedAt > 0 && <p>{t('skillhub.catalog.lastVerified')}<time dateTime={new Date(checkedAt).toISOString()}>{new Date(checkedAt).toLocaleString()}</time></p>}
    <button disabled={refreshing} onClick={refresh}>{t('skillhub.catalog.refreshDiscoveryStatus')}</button>
  </div>;
}
