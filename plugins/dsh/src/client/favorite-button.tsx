import type { FavoriteSkill } from '../host/types.js';
import { Icon } from './skill-card.js';
import { Button } from './ui.js';
import { useT } from './use-t.js';

export function FavoriteButton({ item, pressed, disabled, busy, onToggle, showLabel = false }: {
  item: FavoriteSkill; pressed: boolean; disabled: boolean; busy: boolean; onToggle(): void; showLabel?: boolean;
}) {
  const t = useT();
  const label = `${pressed ? t('skillhub.account.unfavorite') : t('skillhub.account.favorite')} ${item.displayName || item.slug} @${item.namespace}/${item.slug}`;
  return <Button variant={showLabel ? 'outline' : 'ghost'} size={showLabel ? 'sm' : 'icon'} className={`astron-sh-favorite-button${showLabel ? ' astron-sh-favorite-labeled' : ' astron-sh-icon-button'}`}
    aria-label={label} aria-pressed={pressed} aria-busy={busy || undefined} aria-disabled={busy || undefined} title={pressed ? t('skillhub.account.unfavoriteLocal') : t('skillhub.account.favoriteLocal')} disabled={disabled}
    onClick={event => { event.stopPropagation(); if (!disabled && !busy) onToggle(); }}><Icon name="heart" />{showLabel && (pressed ? t('skillhub.account.favorited') : t('skillhub.account.favorite'))}</Button>;
}
