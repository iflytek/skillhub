import { useTranslation } from 'react-i18next'
import { cn } from '@/shared/lib/utils'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

const ALL = '__all__'

// Height, border, radius, background and focus ring are set by the shared
// `.github-sync-surface` rules in github-sync-colors.css (matching the sibling
// Input), so this only adds the sync-specific shell and content alignment.
export const SYNC_SELECT_TRIGGER_CLASS_NAME =
  'sync-select [&>span]:line-clamp-1'

export const SYNC_SELECT_CONTENT_CLASS_NAME =
  'w-[var(--radix-select-trigger-width)] min-w-0 max-w-[var(--radix-select-trigger-width)]'

/**
 * Radix-backed filter select for the github-sync toolbar. Radix rejects an
 * empty-string value, so the "All" option is represented by the `__all__`
 * sentinel and mapped back to `undefined` on change.
 */
export function GithubSyncFilterSelect({
  label,
  value,
  options,
  onChange,
  analyticsId,
  id,
  triggerClassName,
  labelKeyPrefix = 'repositoryFilter',
}: {
  label: string
  value?: string
  options: readonly string[]
  onChange: (value?: string) => void
  analyticsId?: string
  id: string
  triggerClassName?: string
  labelKeyPrefix?: 'repositoryFilter' | 'codes'
}) {
  const { t } = useTranslation()
  const selectValue = value ?? ALL
  return (
    <div className="text-sm">
      <label htmlFor={id} className="block">{label}</label>
      <Select value={selectValue} onValueChange={(next) => onChange(next === ALL ? undefined : next)}>
        <SelectTrigger id={id} data-analytics-id={analyticsId} className={cn('mt-1', SYNC_SELECT_TRIGGER_CLASS_NAME, triggerClassName ?? 'w-full')}>
          <SelectValue />
        </SelectTrigger>
        <SelectContent className={SYNC_SELECT_CONTENT_CLASS_NAME} align="start">
          <SelectItem value={ALL}>{t('githubSync.all')}</SelectItem>
          {options.map((option) => (
            <SelectItem key={option} value={option}>
              {t(`githubSync.${labelKeyPrefix}.${option}`, { defaultValue: option })}
            </SelectItem>
          ))}
        </SelectContent>
      </Select>
    </div>
  )
}
