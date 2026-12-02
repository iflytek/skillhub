import { Button, Card, Input, SelectField, Skeleton } from './ui.js';
import { useT } from './use-t.js';

export function CardSkeletons({ message }: { message?: string }) {
  const t = useT();
  const text = message ?? t('skillhub.install.loadingSkills');
  return <div><p role="status" className="astron-sh-loading-status">{text}</p>
    <div className="astron-sh-card-grid" aria-busy="true" aria-label={t('skillhub.install.loadingSkillsCatalog')}>
      {Array.from({ length: 12 }, (_, index) => <Card className="astron-sh-skeleton-card" aria-hidden="true" key={index}>
        <div className="astron-sh-skeleton-identity"><Skeleton className="astron-sh-skeleton-avatar" /><div><Skeleton className="astron-sh-skeleton-title" /><Skeleton className="astron-sh-skeleton-coordinate" /></div></div>
        <div className="astron-sh-skeleton-copy"><Skeleton /><Skeleton className="astron-sh-skeleton-short" /></div>
        <div className="astron-sh-skeleton-bottom"><Skeleton /><Skeleton /></div>
      </Card>)}
    </div></div>;
}

export function CatalogSkeleton({ tab, draft }: { tab: 'browse' | 'installed'; draft: string }) {
  const t = useT();
  return <div aria-busy="true" aria-label={tab === 'browse' ? t('skillhub.install.loadingDiscoverSkills') : t('skillhub.install.loadingMySkills')}>
    <div className="astron-sh-workbench-heading"><div><h1>{tab === 'browse' ? t('skillhub.install.discoverSkills') : t('skillhub.install.mySkills')}</h1><p>{t('skillhub.install.readingSourceAndInstallState')}</p></div></div>
    <div className="astron-sh-search-form"><div className="astron-sh-search-field"><Input disabled aria-label={t('skillhub.install.searchSkills')} placeholder={t('skillhub.install.searchSkillsPlaceholder')} value={draft} /></div><label><SelectField label={t('skillhub.install.sortSkills')} value="newest" disabled onValueChange={() => {}} options={[{ value: 'newest', label: t('skillhub.install.newest') }]} /></label></div>
    <div className="astron-sh-catalog-filter-row"><Button disabled size="sm">{t('skillhub.install.all')}</Button><Button disabled size="sm" variant="ghost">{t('skillhub.install.favoritesOnly')}</Button></div>
    <div className="astron-sh-result-bar"><span>{t('skillhub.install.skillCatalog')}</span></div>
    <CardSkeletons message={t('skillhub.install.readingSource')} />
  </div>;
}

export function DetailSkeleton({ message }: { message?: string }) {
  const t = useT();
  const text = message ?? t('skillhub.install.readingSkillDetails');
  return <div><p role="status" className="astron-sh-loading-status">{text}</p>
    <div className="astron-sh-detail-layout" aria-busy="true" aria-label={t('skillhub.install.loadingSkillDetails')}>
      <Card className="astron-sh-detail-main astron-sh-skeleton-document" aria-hidden="true"><div className="astron-sh-skeleton-tabs"><Skeleton /><Skeleton /><Skeleton /><Skeleton /></div>
        <div className="astron-sh-skeleton-document-copy"><Skeleton className="astron-sh-skeleton-title" />{Array.from({ length: 7 }, (_, index) => <Skeleton key={index} className={index % 3 === 2 ? 'astron-sh-skeleton-short' : undefined} />)}</div>
      </Card><aside className="astron-sh-detail-aside" aria-hidden="true"><Card className="astron-sh-skeleton-install"><Skeleton className="astron-sh-skeleton-title" /><Skeleton /><Skeleton className="astron-sh-skeleton-input" /><Skeleton className="astron-sh-skeleton-input" /></Card></aside>
    </div></div>;
}
