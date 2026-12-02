import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';

export function skillInitial(name?: string | null, slug?: string | null): string {
  return Array.from(name?.trim() || slug?.trim() || '?')[0]!.toUpperCase();
}
export function skillTone(identity: string): number {
  let hash = 0;
  for (const char of identity) hash = (Math.imul(hash, 31) + (char.codePointAt(0) ?? 0)) >>> 0;
  return hash % 6;
}
export function formatCount(value: number): string {
  if (value >= 10000) {
    try { return new Intl.NumberFormat(undefined, { notation: 'compact', maximumFractionDigits: 1 }).format(value); }
    catch { /* Fall back to the grouped default below. */ }
  }
  return value.toLocaleString();
}
export function validCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}
export function validRating(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value) && value > 0 && value <= 5;
}

export function readableDate(value?: string | null, includeTime = false, t?: Translate): string {
  if (!value) return t?.('skillhub.ui.unknownDate') ?? 'Unknown date';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? (t?.('skillhub.ui.unknownDate') ?? 'Unknown date') : new Intl.DateTimeFormat(undefined, {
    year: 'numeric', month: 'long', day: 'numeric',
    ...(includeTime ? { hour: '2-digit', minute: '2-digit' } as const : {}),
  }).format(date);
}
