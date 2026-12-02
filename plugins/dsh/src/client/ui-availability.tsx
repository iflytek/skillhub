import { useSyncExternalStore } from 'react';
import { useT } from './use-t.js';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';

type Entry = 'main' | 'sidebar' | 'conversation' | 'configuration';
/** Client entry availability is independent of the Host's write authorization. */
export class UiAvailability {
  private value: Readonly<Record<Entry, boolean>> = { main: false, sidebar: false, conversation: false, configuration: false };
  private readonly listeners = new Set<() => void>();
  readonly getSnapshot = () => this.value;
  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  enable(entry: Entry): () => void {
    this.update(entry, true);
    let active = true;
    return () => { if (active) { active = false; this.update(entry, false); } };
  }
  private update(entry: Entry, available: boolean) {
    if (this.value[entry] === available) return;
    this.value = { ...this.value, [entry]: available };
    for (const listener of this.listeners) listener();
  }
}

export function unavailableEntries(value: ReturnType<UiAvailability['getSnapshot']>, t: Translate = zhT): string[] {
  const messages: string[] = [];
  const catalog = value.main && value.sidebar;
  if (!catalog) messages.push(value.conversation ? t('skillhub.ui.catalogUnavailableKeepConversation') : t('skillhub.ui.catalogUnavailable'));
  if (!value.conversation) messages.push(catalog ? t('skillhub.ui.conversationUnavailableUseCatalog') : t('skillhub.ui.conversationUnavailable'));
  if (!value.configuration) messages.push(t('skillhub.ui.configurationUnavailable'));
  return messages;
}

export function UiAvailabilityNotice({ availability }: { availability: UiAvailability }) {
  const t = useT();
  const value = useSyncExternalStore(availability.subscribe, availability.getSnapshot);
  const messages = unavailableEntries(value, t);
  if (!messages.length) return null;
  return <aside role="status" aria-label={t('skillhub.ui.partiallyAvailable')} style={{ padding: 12, border: '1px solid #8885', borderRadius: 8, marginBlock: 12 }}>
    <strong>{t('skillhub.ui.partiallyUnavailable')}</strong>
    {messages.map(message => <p key={message} style={{ marginBlock: 6 }}>{message}</p>)}
  </aside>;
}
