import { useSyncExternalStore } from 'react';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { zhT } from './strings.js';

/**
 * Module-scoped translator seat for the SkillHub DSH plugin.
 *
 * The host injects `ctx.locale`; `bind('skillhub')` returns a stable function
 * that reads the active locale at call time. Components re-render through
 * `useSyncExternalStore` whenever the host emits `locale/change`, then call
 * `t(key)` again to pick up the new language.
 */
let translator: Translate | null = null;
let revision = 0;
const listeners = new Set<() => void>();

export function initTranslator(t: Translate, subscribeLocale: (cb: () => void) => () => void): void {
  translator = t;
  subscribeLocale(() => {
    revision += 1;
    for (const listener of listeners) listener();
  });
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

function getSnapshot(): number {
  return revision;
}

export function useT(): Translate {
  useSyncExternalStore(subscribe, getSnapshot, getSnapshot);
  return translator ?? zhT;
}
