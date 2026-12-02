import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { Loader2 } from 'lucide-react'
import { namespaceApi } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'
import { Button } from '@/shared/ui/button'
import { toast } from '@/shared/lib/toast'

const DEPARTED_PAGE_SIZE = 10

/**
 * Historical Skills whose owner already left the namespace (REQ-DEP-05).
 *
 * <p>Upgrading never converts anything, so this list is how an operator sees the records that still
 * point at a departed user and converts one explicitly. The server audits every action with the
 * real operator and the reason given here.
 */
export function DepartedSkillRemediation({ slug }: { slug: string }) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const queryClient = useQueryClient()
  const [page, setPage] = useState(0)
  const [converting, setConverting] = useState<number | null>(null)

  const departed = useQuery({
    queryKey: ['namespace-departed-skills', slug, user?.userId, page, DEPARTED_PAGE_SIZE],
    enabled: !!user,
    staleTime: 0,
    retry: false,
    queryFn: () => namespaceApi.departedSkills(slug, page, DEPARTED_PAGE_SIZE),
  })

  const convert = useMutation({
    mutationFn: (skillId: number) => namespaceApi.convertDepartedSkill(slug, skillId, 'owner left the namespace'),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['namespace-departed-skills', slug] })
      await queryClient.invalidateQueries({ queryKey: ['namespace-skills', slug] })
      toast.success(t('members.remediationSuccessTitle'), t('members.remediationSuccessDescription'))
    },
    onError: (error: unknown) => {
      toast.error(t('members.remediationErrorTitle'), error instanceof Error ? error.message : '')
    },
  })

  const handleConvert = async (skillId: number) => {
    setConverting(skillId)
    try {
      await convert.mutateAsync(skillId)
    } finally {
      setConverting(null)
    }
  }

  const items = departed.data?.items ?? []
  const totalPages = Math.max(1, Math.ceil((departed.data?.total ?? 0) / DEPARTED_PAGE_SIZE))

  if (departed.isLoading) {
    return (
      <div className="flex items-center gap-2 text-sm text-muted-foreground">
        <Loader2 className="h-4 w-4 animate-spin" aria-hidden />
        {t('members.remediationLoading')}
      </div>
    )
  }

  if (items.length === 0) {
    return <p className="text-sm text-muted-foreground">{t('members.remediationEmpty')}</p>
  }

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('members.remediationHint')}</p>
      <ul className="divide-y rounded-md border">
        {items.map((skill) => (
          <li key={skill.skillId} className="flex flex-wrap items-center justify-between gap-3 p-3">
            <div className="min-w-0">
              <p className="truncate font-medium">{skill.displayName || skill.slug}</p>
              <p className="truncate text-xs text-muted-foreground">
                @{skill.namespaceSlug}/{skill.slug} · {skill.ownerId ?? t('members.remediationNoOwner')}
              </p>
            </div>
            <Button
              variant="outline"
              size="sm"
              disabled={converting === skill.skillId}
              onClick={() => handleConvert(skill.skillId)}
            >
              {converting === skill.skillId ? <Loader2 className="h-4 w-4 animate-spin" aria-hidden /> : null}
              {t('members.remediationConvert')}
            </Button>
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
