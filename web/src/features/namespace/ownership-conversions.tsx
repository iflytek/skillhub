import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { Loader2 } from 'lucide-react'
import { namespaceApi } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'

const CONVERSION_LIMIT = 20

/**
 * Unfinished removal conversions (REQ-DEP-09).
 *
 * <p>While an item is pending, the responsibility it recorded stays restricted. Showing the
 * progress lets an operator tell "conversion has not run yet" from "nobody ever held this Skill".
 */
export function OwnershipConversions({ slug }: { slug: string }) {
  const { t } = useTranslation()
  const { user } = useAuth()

  const listing = useQuery({
    queryKey: ['namespace-ownership-conversions', slug, user?.userId],
    enabled: !!user,
    staleTime: 0,
    retry: false,
    queryFn: () => namespaceApi.conversionProgress(slug, CONVERSION_LIMIT),
  })

  if (listing.isLoading) {
    return (
      <div className="flex items-center gap-2 text-sm text-muted-foreground">
        <Loader2 className="h-4 w-4 animate-spin" aria-hidden />
        {t('members.conversionsLoading')}
      </div>
    )
  }

  const conversions = listing.data ?? []
  if (conversions.length === 0) {
    return <p className="text-sm text-muted-foreground">{t('members.conversionsEmpty')}</p>
  }

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('members.conversionsHint')}</p>
      <ul className="divide-y rounded-md border">
        {conversions.map((conversion) => (
          <li key={conversion.conversionId} className="space-y-1 p-3">
            <p className="text-sm font-medium">
              {t('members.conversionsSummary', {
                removed: conversion.removedUserId,
                pending: conversion.pendingItems,
                total: conversion.items.length,
              })}
            </p>
            <p className="text-xs text-muted-foreground">
              {conversion.status} · {conversion.createdAt}
              {conversion.reason ? ` · ${conversion.reason}` : ''}
            </p>
          </li>
        ))}
      </ul>
    </div>
  )
}
