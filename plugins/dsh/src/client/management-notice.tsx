import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { Button } from './ui.js';
import { Icon } from './skill-card.js';
import { OperationSurfaceStyles } from './operation-styles.js';
import { useT } from './use-t.js';

interface Notice { title: string; content: ReactNode; success?: boolean }
const NoticeContext = createContext<((notice: Notice | undefined) => void) | undefined>(undefined);
export const useManagementNotice = () => useContext(NoticeContext);
/** One scoped slot replaces repeated checks; leaving the skill disposes its timer and notice. */
export function ManagementNoticeBoundary({ children, container }: { children: ReactNode; container: HTMLElement | null }) {
  const t = useT();
  const [notice, setNotice] = useState<Notice>();
  useEffect(() => {
    if (!notice?.success) return;
    const timer = setTimeout(() => setNotice(undefined), 5000);
    return () => clearTimeout(timer);
  }, [notice]);
  return <NoticeContext.Provider value={setNotice}><OperationSurfaceStyles />{children}{notice && createPortal(
    <aside className="skillhub-controls astron-sh-management-notice" aria-label={t('skillhub.mgmt.installCheckNotice')}>
      <div role={notice.success ? 'status' : 'alert'}><strong>{notice.title}</strong>{notice.content}</div>
      <Button size="icon" variant="ghost" aria-label={t('skillhub.mgmt.closeInstallCheckNotice')} onClick={() => setNotice(undefined)}><Icon name="close" /></Button>
    </aside>, container?.closest('dialog') ?? document.body)}</NoticeContext.Provider>;
}
