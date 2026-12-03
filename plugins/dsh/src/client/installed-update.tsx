import { useQuery } from '@tanstack/react-query';
import type { InstalledServices } from './installed-skills.js';
import { useT } from './use-t.js';

/** Disabled queries run only after an explicit click; rows and details share the result. */
export function useInstalledUpdate(services: InstalledServices, sourceRevision: string, itemKey?: string) {
  const t = useT();
  return useQuery({ queryKey: ['skillhub-update-check', services.sessionId, sourceRevision, itemKey],
    enabled: false, retry: false,
    queryFn: async ({ signal }) => {
      if (!itemKey) throw new Error(t('skillhub.install.selectInstallRecordFirst'));
      const response = await services.checkUpdate(sourceRevision, itemKey, signal);
      if (!response.ok) throw new Error(t('skillhub.install.updateCheckIncomplete'));
      return response.value;
    } });
}
