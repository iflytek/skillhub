import { useTranslation } from 'react-i18next'
import { useAuth } from '@/features/auth/use-auth'
import { HandoverRequestsList } from '@/features/skill/handover-requests-list'
import { DashboardPageHeader } from '@/shared/components/dashboard-page-header'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'

/**
 * Received and started handover requests.
 *
 * The whole page is unreachable while the deployment keeps handover off, matching the server that
 * hides every handover endpoint in that state.
 */
export function HandoverRequestsPage() {
  const { t } = useTranslation()
  const { user } = useAuth()
  const enabled = user?.skillHandoverEnabled === true

  if (!enabled) {
    return (
      <div className="space-y-4 animate-fade-up">
        <DashboardPageHeader title={t('handover.requestsTitle')} subtitle={t('handover.disabledSubtitle')} />
      </div>
    )
  }

  return (
    <div className="space-y-4 animate-fade-up">
      <DashboardPageHeader title={t('handover.requestsTitle')} subtitle={t('handover.requestsSubtitle')} />
      <Tabs defaultValue="received">
        <TabsList aria-label={t('handover.requestsTitle')}>
          <TabsTrigger data-analytics-id="handover.tab.received" value="received">{t('handover.receivedTab')}</TabsTrigger>
          <TabsTrigger data-analytics-id="handover.tab.sent" value="sent">{t('handover.sentTab')}</TabsTrigger>
        </TabsList>
        <TabsContent value="received"><HandoverRequestsList direction="received" /></TabsContent>
        <TabsContent value="sent"><HandoverRequestsList direction="sent" /></TabsContent>
      </Tabs>
    </div>
  )
}
