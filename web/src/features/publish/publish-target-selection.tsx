import { useTranslation } from 'react-i18next'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import type { SkillSelectionCandidate } from './publish-error-utils'

const VISIBILITY_LABELS: Record<string, string> = {
  PUBLIC: 'publish.visibilityOptions.public',
  NAMESPACE_ONLY: 'publish.visibilityOptions.namespaceOnly',
  PRIVATE: 'publish.visibilityOptions.private',
}

interface PublishTargetSelectionProps {
  candidates: SkillSelectionCandidate[] | null
  reference: string
  onSelect: (skillId: number) => void
  onCancel: () => void
}

/**
 * Asks which existing Skill an upload updates when the server cannot tell (REQ-ADDR-05).
 * It lists only the candidates the server returned and never picks one itself.
 */
export function PublishTargetSelection({ candidates, reference, onSelect, onCancel }: PublishTargetSelectionProps) {
  const { t } = useTranslation()
  return (
    <Dialog open={candidates !== null} onOpenChange={open => { if (!open) onCancel() }}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{t('publish.selectTarget.title')}</DialogTitle>
          <DialogDescription>{t('publish.selectTarget.description', { skill: reference })}</DialogDescription>
        </DialogHeader>
        <ul className="space-y-2">
          {(candidates ?? []).map(candidate => (
            <li key={candidate.skillId}>
              <Button type="button" variant="outline" className="h-auto w-full justify-between gap-3 py-3 text-left"
                data-candidate-skill-id={candidate.skillId} onClick={() => onSelect(candidate.skillId)}>
                <span className="min-w-0 truncate font-medium">{candidate.displayName || reference}</span>
                <span className="shrink-0 text-xs text-muted-foreground">
                  {[candidate.visibility && VISIBILITY_LABELS[candidate.visibility] ? t(VISIBILITY_LABELS[candidate.visibility]) : null,
                    t('publish.selectTarget.recordId', { id: candidate.skillId })].filter(Boolean).join(' · ')}
                </span>
              </Button>
            </li>
          ))}
        </ul>
        <DialogFooter>
          <Button type="button" variant="ghost" onClick={onCancel}>{t('dialog.cancel')}</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
