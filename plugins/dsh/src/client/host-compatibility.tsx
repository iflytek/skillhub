import { useQuery } from '@tanstack/react-query';
import type { RemoteResult } from '@deepseek-ai/dsh-typert-protocol';
import type { HostCompatibility } from '../host/types.js';
import { useT } from './use-t.js';

export interface CompatibilityServices {
  compatibility(): Promise<RemoteResult<HostCompatibility>>;
}

/** One Host query is shared by page and conversation controls within the plugin client. */
export function useWritableHost(services: CompatibilityServices) {
  const query = useQuery({ queryKey: ['skillhub-compatibility'], retry: false,
    queryFn: async () => {
      const response = await services.compatibility();
      if (!response.ok) throw new Error('Host compatibility could not be read');
      return response.value;
    } });
  return { ...query, canWrite: !query.isError && query.data?.dependencyBaseline === 'matched'
    && query.data.localWritesAllowed === true };
}

export function HostWriteStatus({ state }: { state: ReturnType<typeof useWritableHost> }) {
  const t = useT();
  if (state.canWrite) return null;
  if (state.isPending) return <p role="status">{t('skillhub.ui.checkingWriteCompatibility')}</p>;
  return <div role="alert">
    <p>{state.isError ? t('skillhub.ui.writeCompatibilityUnknown')
      : t('skillhub.ui.writeCompatibilityFailed')}</p>
    <button disabled={state.isFetching} onClick={() => { void state.refetch(); }}>{t('skillhub.ui.recheckWriteCompatibility')}</button>
  </div>;
}
