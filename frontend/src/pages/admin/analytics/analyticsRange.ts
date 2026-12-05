import type { DateRange } from '../../../api/adminApi';
import { isIsoDate } from '../../../lib/cinemaTime';
import { formatDayLabel } from '../../../lib/format';
import { addDays } from '../../../lib/zonedTime';

/** booking's `AnalyticsService.MAX_DAYS`: the longest period one request may ask for. */
export const MAX_DAYS = 366;

export const PRESETS = [
  { days: 7, label: 'Last 7 days' },
  { days: 30, label: 'Last 30 days' },
] as const;

/** The last `days` days, today (IST) included. */
export function lastDays(days: number, today: string): DateRange {
  return { from: addDays(today, -(days - 1)), to: today };
}

export function daysIn(range: DateRange): number {
  return (
    Math.round((Date.parse(`${range.to}T00:00:00Z`) - Date.parse(`${range.from}T00:00:00Z`)) / 86_400_000) + 1
  );
}

/** The same rules the API applies (400 otherwise); null when the range is fine. */
export function rangeProblem(range: DateRange): string | null {
  if (!isIsoDate(range.from) || !isIsoDate(range.to)) return 'Enter both dates.';
  if (range.from > range.to) return '“From” must not be after “To”.';
  if (daysIn(range) > MAX_DAYS) return `The period may be at most ${MAX_DAYS} days.`;
  return null;
}

/** `?from=&to=` from the URL when valid, else the last 7 days. */
export function rangeFrom(params: URLSearchParams, today: string): DateRange {
  const range = { from: params.get('from') ?? '', to: params.get('to') ?? '' };
  return rangeProblem(range) === null ? range : lastDays(7, today);
}

/** `Sun 29 Nov – Sat 5 Dec`, or one day. */
export function rangeLabel(range: DateRange): string {
  return range.from === range.to
    ? formatDayLabel(range.from)
    : `${formatDayLabel(range.from)} – ${formatDayLabel(range.to)}`;
}

const compactInr = new Intl.NumberFormat('en-IN', {
  style: 'currency',
  currency: 'INR',
  notation: 'compact',
  maximumFractionDigits: 1,
});

/** Axis ticks: `₹1.5L`, `₹12T`, `₹0` (Indian compact notation). */
export function formatCompactPrice(amount: number): string {
  return compactInr.format(amount);
}
