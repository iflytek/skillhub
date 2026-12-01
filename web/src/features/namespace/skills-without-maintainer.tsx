import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { Loader2 } from 'lucide-react'
import { namespaceApi } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'
import { Button } from '@/shared/ui/button'

const WITHOUT_MAINTAINER_PAGE_SIZE = 10

/**
 * Namespace-owned Skills nobody maintains (REQ-DEP-06).
 *
 * <p>Read-only on purpose: giving one of these a maintainer is a handover, which the responsible
 * path already handles. This screen exists so an operator can see that the namespace still owes
 * someone responsibility for these Skills.
 */
export function SkillsWithoutMaintainer({ slug }: { slug: string }) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const [page, setPage] = useState(0)

  const listing = useQuery({
    queryKey: ['namespace-skills-without-maintainer', slug, user?.userId, page, WITHOUT_MAINTAINER_PAGE_SIZE],
    enabled: !!user,
    staleTime: 0,
    retry: false,
    queryFn: () => namespaceApi.skillsWithoutMaintainer(slug, page, WITHOUT_MAINTAINER_PAGE_SIZE),
  })

  if (listing.isLoading) {
    return (
      <div className="flex items-center gap-2 text-sm text-muted-foreground">
        <Loader2 className="h-4 w-4 animate-spin" aria-hidden />
        {t('members.noMaintainerLoading')}
      </div>
    )
  }

  const items = listing.data?.items ?? []
  const totalPages = Math.max(1, Math.ceil((listing.data?.total ?? 0) / WITHOUT_MAINTAINER_PAGE_SIZE))

  if (items.length === 0) {
    return <p className="text-sm text-muted-foreground">{t('members.noMaintainerEmpty')}</p>
  }

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('members.noMaintainerHint')}</p>
      <ul className="divide-y rounded-md border">
        {items.map((skill) => (
          <li key={skill.skillId} className="p-3">
            <p className="truncate font-medium">{skill.displayName || skill.slug}</p>
            <p className="truncate text-xs text-muted-foreground">
              @{skill.namespaceSlug}/{skill.slug} · {skill.visibility}
            </p>
          </li>
        ))}
      </ul>
      {totalPages > 1 ? (
        <div className="flex justify-end gap-2">
          <Button variant="outline" size="sm" disabled={page === 0} onClick={() => setPage(page - 1)}>
            {t('common.previous')}
          </Button>
          <Button variant="outline" size="sm" disabled={page + 1 >= totalPages} onClick={() => setPage(page + 1)}>
            {t('common.next')}
          </Button>
        </div>
      ) : null}
    </div>
  )
}
