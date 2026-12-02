import { forwardRef, type RefObject } from 'react';
import ReactMarkdown from 'react-markdown';
import rehypeSanitize from 'rehype-sanitize';
import type { TypertRemoteNamespaceMap } from '@deepseek-ai/dsh-typert-protocol';
import type { SkillDetail, SkillHubConfig } from '../host/types.js';
import { DetailTabs, type DetailTabsHandle } from './detail-tabs.js';
import { stripMarkdownFrontmatter } from './markdown-content.js';
import { MarkdownStyles } from './markdown-styles.js';
import { useT } from './use-t.js';
import '../../lib/typert.remote-client.js';

export type DetailContentHandle = DetailTabsHandle;
type DetailContentProps = {
  localPackage?: boolean; managementTarget?: RefObject<HTMLElement>; detail: SkillDetail; modes: SkillHubConfig['detailTabs'];
  remote: TypertRemoteNamespaceMap['skillhub']; retry: () => void; onSelectVersion?(version: string): void; versionActionLabel?: string; cacheIdentity?: string; onContextStale?(): void;
};
export const DetailContent = forwardRef<DetailContentHandle, DetailContentProps>(function DetailContent({ detail, modes, remote, retry, onSelectVersion, versionActionLabel, cacheIdentity, onContextStale, localPackage = false, managementTarget }, ref) {
  const t = useT();
  return <>
    <MarkdownStyles />
    <DetailTabs ref={ref} managementTarget={managementTarget} localPackage={localPackage} key={cacheIdentity ?? `${detail.namespace}/${detail.slug}/${detail.version}`} cacheIdentity={cacheIdentity} onContextStale={onContextStale} detail={detail} modes={modes} remote={remote} onSelectVersion={onSelectVersion} versionActionLabel={versionActionLabel}>
    {detail.documentation.state === 'error' ? <div role="alert"><p>{t('skillhub.catalog.docsUnavailable')}</p><button onClick={retry}>{t('skillhub.catalog.retry')}</button></div>
      : <div className="astron-sh-markdown"><ReactMarkdown rehypePlugins={[rehypeSanitize]} skipHtml components={{
        img: ({ alt }) => <span>{alt ? t('skillhub.catalog.imageAlt', { alt }) : t('skillhub.catalog.image')}</span>,
        a: ({ href, children }) => href && /^https?:\/\//i.test(href) ? <a href={href} target="_blank" rel="noopener noreferrer">{children}</a> : <span>{children}</span>,
      }}>{stripMarkdownFrontmatter(detail.documentation.content)}</ReactMarkdown></div>}
  </DetailTabs></>;
});
