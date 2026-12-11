import { NativeControlStyles } from './native-control-styles.js';
import type { ToolCallViewProps } from '@deepseek-ai/dsh-client-ui-tool/client';
import { useState } from 'react';
import { ConversationDetail } from './conversation-detail.js';
import type { SearchViewServices } from './conversation-detail.js';
import { Icon, SkillAvatar } from './skill-card.js';
import { Button, Card } from './ui.js';
import { readableDate } from './skill-presentation.js';
import { ConversationStyles } from './conversation-styles.js';
import { parseSearchResult } from './search-result.js';
import { InstallationStatus } from './installation-status.js';
import { useT } from './use-t.js';

/** Only the original call's validated metadata is rendered; opening a transcript makes no requests. */
export function SearchToolView(props: ToolCallViewProps & { services: SearchViewServices }) {
  return <div className="skillhub-controls" style={{ minWidth: 0, overflowWrap: 'anywhere', font: 'inherit' }}>
    <NativeControlStyles /><ConversationStyles />
    <SearchToolViewContent {...props} />
  </div>;
}

function SearchToolViewContent(props: ToolCallViewProps & { services: SearchViewServices }) {
  const t = useT();
  const [selection, setSelection] = useState<string | null>(null);
  const [opening, setOpening] = useState(false);
  const [navigationError, setNavigationError] = useState('');
  if (props.phase === 'preparing') return <p role="status">{t('skillhub.ui.preparingSearch')}</p>;
  if (props.phase === 'start') return <p role="status">{t('skillhub.ui.searching')}</p>;
  if (props.block.isError) return <section aria-label={t('skillhub.ui.searchFailed')}>
    <p role="alert">{t('skillhub.ui.searchIncomplete')}</p>
    {props.inspect && <Button variant="ghost" size="sm" onClick={props.inspect}>{t('skillhub.ui.viewCallDetails')}</Button>}
  </section>;
  const result = parseSearchResult(props.block.meta);
  if (!result) return <section aria-label={t('skillhub.ui.searchRecord')}>
    <p>{t('skillhub.ui.searchRecordUnrecognized')}</p>
    {props.inspect && <Button variant="ghost" size="sm" onClick={props.inspect}>{t('skillhub.ui.viewCallDetails')}</Button>}
  </section>;
  return <section aria-label={t('skillhub.ui.searchResults')} className="astron-sh-conversation-result">
    {selection && <ConversationDetail reference={selection} callId={props.callId} originalSource={result.sourceLabel} services={props.services} close={() => setSelection(null)} browseVersions={() => {
      setOpening(true); setNavigationError('');
      void props.services.openCatalog(result).then(() => setSelection(null))
        .catch(() => setNavigationError(t('skillhub.ui.cannotOpenMarketplace')))
        .finally(() => setOpening(false));
    }} />}
    <header className="astron-sh-conversation-heading"><span className="astron-sh-conversation-mark"><Icon name="search" /></span><h3>{result.query || t('skillhub.ui.recentSkills')}</h3><span>SkillHub</span></header>
    <p className="astron-sh-conversation-caption">{result.kind === 'skillhub-discovery' ? t('skillhub.ui.discoveryCount', { returned: result.returned }) : t('skillhub.ui.matchCount', { total: result.total, returned: result.returned })}</p>
    {result.items.some(item => item.installation) && <p className="astron-sh-conversation-caption">{t('skillhub.ui.installStatusSnapshot')}<time dateTime={result.createdAt}>{readableDate(result.createdAt, true)}</time></p>}
    {result.items.length === 0 ? <p>{result.nextCursor ? t('skillhub.ui.discoveryNoMore') : t('skillhub.ui.noMatchingSkills')}</p> : <div className="astron-sh-conversation-list">
      {result.items.map(item => <Card key={item.selectionRef} className="astron-sh-conversation-skill">
        <div className="astron-sh-conversation-identity"><SkillAvatar slug={item.slug} namespace={item.namespace} /><div><h4>{item.slug}</h4><p title={`@${item.namespace}/${item.slug}`}>@{item.namespace}/{item.slug}<span> · v{item.latestVersion}</span></p></div></div>
        <div className="astron-sh-conversation-summary"><p id={`skillhub-candidate-${item.selectionRef}`} title={item.summary}>{item.summary || t('skillhub.ui.noSummary')}</p>
          {item.fitReason && <p>{item.fitReason}</p>}
          <InstallationStatus installation={item.installation} snapshot /></div>
        <Button variant="outline" className="astron-sh-conversation-detail-action" aria-label={t('skillhub.ui.viewSkillDetail')} aria-describedby={`skillhub-candidate-${item.selectionRef}`} onClick={() => setSelection(item.selectionRef)}>{t('skillhub.ui.viewDetails')}<Icon name="arrow" /></Button>
      </Card>)}
    </div>}
    {result.nextCursor && <p className="astron-sh-conversation-caption">{t('skillhub.ui.discoveryContinueHint')}</p>}
    <div className="astron-sh-conversation-actions"><Button variant="outline" disabled={opening} onClick={() => {
      setOpening(true); setNavigationError('');
      void props.services.openCatalog(result)
        .catch(() => setNavigationError(t('skillhub.ui.cannotOpenMarketplace')))
        .finally(() => setOpening(false));
    }}>{opening ? t('skillhub.ui.openingMarketplace') : t('skillhub.ui.openMarketplace')}</Button>
    {props.inspect && <Button variant="ghost" size="sm" onClick={props.inspect}>{t('skillhub.ui.viewCallDetails')}</Button>}
    </div>
    {navigationError && <p role="alert">{navigationError}</p>}
    <details className="astron-sh-conversation-provenance"><summary>{t('skillhub.ui.searchLog')}</summary><p>{result.sourceLabel}</p><p>{t('skillhub.ui.searchedAt')} <time dateTime={result.createdAt}>{readableDate(result.createdAt, true)}</time> · {t('skillhub.ui.searchOnlyNotice')}</p></details>
  </section>;
}
